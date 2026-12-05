package com.sonyericsson.music.data

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.alexmercerind.audire.native.ShazamSignature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

data class TrackIdMatch(
    val title: String,
    val artist: String,
    val album: String,
    val artworkUrl: String?,
)

enum class TrackIdFailure {
    MICROPHONE,
    QUIET_AUDIO,
    NO_MATCH,
    NETWORK,
    ERROR,
}

/**
 * Embedded TrackID recognition engine running directly inside Walkman so identification
 * never needs to switch out to an external app.
 */
object WalkmanTrackIdEngine {

    interface Listener {
        fun onListening()
        fun onDecibelLevel(dB: Float)
        fun onSearching()
        fun onMatch(match: TrackIdMatch)
        fun onFailure(failure: TrackIdFailure)
    }

    private const val SAMPLE_RATE = 16000
    private const val RECORD_DURATION_MS = 6500L
    private const val EXTRA_QUIET_MS = 1500L
    private const val MAX_SAMPLES = SAMPLE_RATE * 9
    private const val SILENCE_AVG_RMS = 60.0
    private const val SILENCE_MAX_RMS = 140.0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recordJob: Job? = null
    private var recognitionJob: Job? = null
    @Volatile
    private var attempt = 0

    @SuppressLint("MissingPermission")
    fun start(listener: Listener) {
        cancel()
        val currentAttempt = ++attempt
        val buffer = ArrayList<Short>(MAX_SAMPLES)
        var sumRms = 0.0
        var rmsCount = 0
        var maxRms = 0.0

        listener.onListening()

        recordJob = scope.launch(Dispatchers.IO) {
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelConfig, audioFormat)
            if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
                withContext(Dispatchers.Main.immediate) {
                    if (attempt == currentAttempt) listener.onFailure(TrackIdFailure.MICROPHONE)
                }
                return@launch
            }

            var recorder: AudioRecord? = null
            try {
                val primarySource = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    MediaRecorder.AudioSource.UNPROCESSED
                } else {
                    MediaRecorder.AudioSource.MIC
                }
                recorder = AudioRecord(primarySource, SAMPLE_RATE, channelConfig, audioFormat, minBuf * 4)
                if (recorder.state != AudioRecord.STATE_INITIALIZED && primarySource != MediaRecorder.AudioSource.MIC) {
                    recorder.release()
                    recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, channelConfig, audioFormat, minBuf * 4)
                }
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    withContext(Dispatchers.Main.immediate) {
                        if (attempt == currentAttempt) listener.onFailure(TrackIdFailure.MICROPHONE)
                    }
                    return@launch
                }

                recorder.startRecording()
                val readBuf = ShortArray(1024)
                while (isActive && attempt == currentAttempt && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read < 0) break
                    if (read > 0) {
                        var sum = 0.0
                        synchronized(buffer) {
                            for (i in 0 until read) {
                                val s = readBuf[i]
                                sum += s.toDouble() * s.toDouble()
                                if (buffer.size < MAX_SAMPLES) buffer.add(s)
                            }
                            val rms = sqrt(sum / read)
                            sumRms += rms
                            rmsCount++
                            if (rms > maxRms) maxRms = rms

                            val dB = if (rms > 1.0) {
                                (20.0 * log10(rms / 32767.0) + 90.0).toFloat().coerceIn(0f, 100f)
                            } else {
                                0f
                            }
                            scope.launch {
                                if (attempt == currentAttempt) listener.onDecibelLevel(dB)
                            }
                        }
                    }
                }
            } catch (_: SecurityException) {
                withContext(Dispatchers.Main.immediate) {
                    if (attempt == currentAttempt) listener.onFailure(TrackIdFailure.MICROPHONE)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    if (attempt == currentAttempt) listener.onFailure(TrackIdFailure.MICROPHONE)
                }
            } finally {
                runCatching {
                    if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder?.release() }
            }
        }

        recognitionJob = scope.launch {
            delay(RECORD_DURATION_MS)
            if (attempt != currentAttempt) return@launch

            val quietNow = synchronized(buffer) {
                val avg = if (rmsCount > 0) sumRms / rmsCount else 0.0
                avg < SILENCE_AVG_RMS && maxRms < SILENCE_MAX_RMS
            }
            if (quietNow) delay(EXTRA_QUIET_MS)
            if (attempt != currentAttempt) return@launch

            recordJob?.cancel()
            recordJob = null

            val (samples, isQuietFinal) = synchronized(buffer) {
                val avg = if (rmsCount > 0) sumRms / rmsCount else 0.0
                buffer.toShortArray() to (avg < SILENCE_AVG_RMS && maxRms < SILENCE_MAX_RMS)
            }

            when {
                samples.size < SAMPLE_RATE -> listener.onFailure(TrackIdFailure.MICROPHONE)
                isQuietFinal -> listener.onFailure(TrackIdFailure.QUIET_AUDIO)
                else -> {
                    listener.onSearching()
                    val result = withContext(Dispatchers.IO) { recognize(samples) }
                    if (attempt != currentAttempt) return@launch
                    result.fold(
                        onSuccess = { listener.onMatch(it) },
                        onFailure = { err ->
                            val failure = (err as? TrackIdException)?.reason ?: TrackIdFailure.ERROR
                            listener.onFailure(failure)
                        }
                    )
                }
            }
        }
    }

    fun cancel() {
        attempt++
        recognitionJob?.cancel()
        recognitionJob = null
        recordJob?.cancel()
        recordJob = null
    }

    private fun boostSamples(samples: ShortArray): ShortArray {
        var maxAmp = 0
        for (s in samples) {
            val a = abs(s.toInt())
            if (a > maxAmp) maxAmp = a
        }
        if (maxAmp in 1..14000) {
            val factor = min(2.5f, 18000f / maxAmp)
            return ShortArray(samples.size) { i ->
                (samples[i] * factor).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return samples
    }

    private fun recognize(rawSamples: ShortArray): Result<TrackIdMatch> {
        val samples = boostSamples(rawSamples)
        val signatureUri = try {
            ShazamSignature.create(samples)
        } catch (_: Throwable) {
            return Result.failure(TrackIdException(TrackIdFailure.ERROR))
        }
        if (signatureUri.isBlank()) return Result.failure(TrackIdException(TrackIdFailure.ERROR))

        val regions = listOf(
            Triple("vi-VN", "VN", "Asia/Ho_Chi_Minh"),
            Triple("zh-CN", "CN", "Asia/Shanghai"),
            Triple("en-US", "US", "America/New_York"),
        )
        var lastError: TrackIdFailure = TrackIdFailure.NO_MATCH
        for ((lang, country, tz) in regions) {
            val res = queryRegion(samples, signatureUri, lang, country, tz)
            if (res.isSuccess) return res
            val reason = (res.exceptionOrNull() as? TrackIdException)?.reason
            if (reason == TrackIdFailure.NETWORK) lastError = TrackIdFailure.NETWORK
        }
        return Result.failure(TrackIdException(lastError))
    }

    private fun queryRegion(
        samples: ShortArray,
        signatureUri: String,
        lang: String,
        country: String,
        tz: String,
    ): Result<TrackIdMatch> {
        var conn: HttpURLConnection? = null
        return try {
            val u1 = UUID.randomUUID().toString().uppercase()
            val u2 = UUID.randomUUID().toString().uppercase()
            val url = URL(
                "https://amp.shazam.com/discovery/v5/$lang/$country/android/-/tag/$u1/$u2" +
                    "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 5000
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Shazam/13.15.0 Android/14")
            }

            val payload = JSONObject().apply {
                put("timezone", tz)
                put("signature", JSONObject().apply {
                    put("uri", signatureUri)
                    put("samplems", (samples.size * 1000L / SAMPLE_RATE).toInt())
                })
                put("timestamp", System.currentTimeMillis())
                put("context", JSONObject())
                put("geolocation", JSONObject())
            }
            OutputStreamWriter(conn.outputStream, "UTF-8").use {
                it.write(payload.toString())
                it.flush()
            }

            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return Result.failure(TrackIdException(TrackIdFailure.ERROR))
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val matches = json.optJSONArray("matches")
            if (matches == null || matches.length() == 0) {
                return Result.failure(TrackIdException(TrackIdFailure.NO_MATCH))
            }
            val track = json.optJSONObject("track")
                ?: return Result.failure(TrackIdException(TrackIdFailure.NO_MATCH))
            val title = track.optString("title")
            if (title.isBlank()) return Result.failure(TrackIdException(TrackIdFailure.NO_MATCH))
            val artist = track.optString("subtitle")
            val art = track.optJSONObject("images")?.optString("coverart")?.takeIf { it.isNotBlank() }

            var albumName = title
            val sections = track.optJSONArray("sections")
            if (sections != null) {
                for (i in 0 until sections.length()) {
                    val sec = sections.getJSONObject(i)
                    if (sec.optString("type") == "SONG") {
                        val meta = sec.optJSONArray("metadata") ?: continue
                        for (j in 0 until meta.length()) {
                            val item = meta.getJSONObject(j)
                            if (item.optString("title").equals("Album", ignoreCase = true)) {
                                albumName = item.optString("text", title)
                                break
                            }
                        }
                    }
                }
            }
            Result.success(TrackIdMatch(title = title, artist = artist, album = albumName, artworkUrl = art))
        } catch (_: IOException) {
            Result.failure(TrackIdException(TrackIdFailure.NETWORK))
        } catch (_: JSONException) {
            Result.failure(TrackIdException(TrackIdFailure.ERROR))
        } finally {
            conn?.disconnect()
        }
    }

    private class TrackIdException(val reason: TrackIdFailure) : Exception()
}
