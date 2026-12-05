package com.sonyericsson.music.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bộ trích xuất năng lượng âm thanh & nhịp bass theo thời gian thực trực tiếp từ PCM của ExoPlayer.
 * Không cần quyền RECORD_AUDIO và không cấp phát bộ nhớ trên luồng audio.
 */
@OptIn(UnstableApi::class)
object WalkmanAudioTap : TeeAudioProcessor.AudioBufferSink {
    @Volatile
    var energy: Float = 0f
        private set

    @Volatile
    var bassEnergy: Float = 0f
        private set

    @Volatile
    var beatSequence: Long = 0L
        private set

    @Volatile
    var lastBeatStrength: Float = 0f
        private set

    private var sampleRateHz: Int = 44100
    private var channelCount: Int = 2
    private var encoding: Int = C.ENCODING_PCM_16BIT

    private var lowPassState: Float = 0f
    private var movingBassAvg: Float = 0.02f
    private var lastBeatTimeMs: Long = 0L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = sampleRateHz.coerceAtLeast(8000)
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
        lowPassState = 0f
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val is16Bit = encoding == C.ENCODING_PCM_16BIT
        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        if (!is16Bit && !isFloat) return

        val remaining = buffer.remaining()
        val bytesPerSample = if (isFloat) 4 else 2
        if (remaining < bytesPerSample * 2) return

        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalSamples = remaining / bytesPerSample
        val step = if (totalSamples > 1024) channelCount * 2 else channelCount

        var sumSq = 0.0
        var bassSumSq = 0.0
        var count = 0

        // Hệ số lọc thông thấp đơn giản (~150Hz) để tách tiếng bass/kick
        val alpha = (2.0f * Math.PI.toFloat() * 150f / sampleRateHz).coerceIn(0.01f, 0.25f)

        var i = 0
        while (i + bytesPerSample <= remaining) {
            val sample = if (isFloat) {
                dup.getFloat(dup.position() + i).coerceIn(-1f, 1f)
            } else {
                dup.getShort(dup.position() + i) / 32768f
            }
            lowPassState += alpha * (sample - lowPassState)
            sumSq += sample * sample
            bassSumSq += lowPassState * lowPassState
            count++
            i += step * bytesPerSample
        }

        if (count == 0) return
        val rms = sqrt((sumSq / count).toFloat()).coerceIn(0f, 1f)
        val bassRms = (sqrt((bassSumSq / count).toFloat()) * 1.8f).coerceIn(0f, 1f)

        energy = energy * 0.55f + rms * 0.45f
        bassEnergy = bassEnergy * 0.50f + bassRms * 0.50f

        movingBassAvg = movingBassAvg * 0.92f + bassRms * 0.08f
        val now = SystemClock.elapsedRealtime()
        if (bassRms > movingBassAvg * 1.32f && bassRms > 0.045f && now - lastBeatTimeMs >= 135L) {
            lastBeatTimeMs = now
            lastBeatStrength = min(1f, (bassRms / (movingBassAvg + 0.02f)) * 0.45f)
            beatSequence++
        }
    }

    fun reset() {
        energy = 0f
        bassEnergy = 0f
        lastBeatStrength = 0f
        lowPassState = 0f
    }
}
