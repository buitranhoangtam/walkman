package com.sonyericsson.music.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.sync.SonyAuthManager
import com.sonyericsson.sync.SonyDriveApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

@Serializable
data class TimescapeListenEvent(
    val id: String,
    val uri: String,
    val playbackUri: String? = null,
    val title: String,
    val artist: String,
    val album: String = "",
    val mimeType: String? = null,
    val source: String, // "local" | "gdrive"
    val startedAtMs: Long,
    val durationListenedMs: Long,
    val dateKey: String, // "yyyy-MM-dd"
)

data class TimescapeAddedItem(
    val track: Track,
    val addedAtMs: Long,
    val dateKey: String,
)

object TimescapeRepository {
    private const val TAG = "TimescapeRepository"
    private const val LOCAL_FILE_NAME = "walkman_timescape_sync.json"
    private const val CLOUD_FILE_NAME = "xperia_walkman_timescape.json"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val _eventsFlow = MutableStateFlow<List<TimescapeListenEvent>>(emptyList())
    val eventsFlow: StateFlow<List<TimescapeListenEvent>> = _eventsFlow.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var lastCloudSyncMs = 0L

    fun formatDateKey(timeMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMs))

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, LOCAL_FILE_NAME)
            if (file.exists()) {
                runCatching {
                    val text = file.readText()
                    if (text.isNotBlank()) {
                        _eventsFlow.value = json.decodeFromString<List<TimescapeListenEvent>>(text)
                            .sortedByDescending { it.startedAtMs }
                    }
                }.onFailure {
                    Log.w(TAG, "Failed reading timescape cache", it)
                }
            }
            initialized = true
        }
    }

    fun recordListenSession(
        context: Context,
        track: Track,
        startedAtMs: Long,
        durationListenedMs: Long,
    ) {
        if (durationListenedMs < 3000L) return
        ensureInitialized(context)

        val isCloud = track.source == TrackSource.GOOGLE_DRIVE
        val source = if (isCloud) "gdrive" else "local"
        val playbackUri = track.contentUri.toString()
        val uri = if (isCloud && !track.driveFileId.isNullOrBlank()) {
            "gdrive://${track.driveFileId}"
        } else {
            playbackUri
        }
        val dateKey = formatDateKey(startedAtMs)
        val id = "${uri}_${startedAtMs}"

        val newEvent = TimescapeListenEvent(
            id = id,
            uri = uri,
            playbackUri = playbackUri,
            title = track.title,
            artist = track.artist,
            album = track.album,
            mimeType = null,
            source = source,
            startedAtMs = startedAtMs,
            durationListenedMs = durationListenedMs,
            dateKey = dateKey,
        )

        synchronized(this) {
            val current = _eventsFlow.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.id == id }
            if (existingIdx >= 0) {
                val old = current[existingIdx]
                current[existingIdx] = newEvent.copy(
                    durationListenedMs = maxOf(old.durationListenedMs, durationListenedMs)
                )
            } else {
                current.add(0, newEvent)
            }
            val sorted = current.sortedByDescending { it.startedAtMs }
            _eventsFlow.value = sorted
            saveLocalLocked(context.applicationContext, sorted)
        }

        val now = System.currentTimeMillis()
        if (SonyAuthManager.getInstance(context).isSignedIn && now - lastCloudSyncMs > 15_000L) {
            lastCloudSyncMs = now
            ioScope.launch {
                syncWithGoogleDrive(context.applicationContext)
            }
        }
    }

    private fun saveLocalLocked(context: Context, list: List<TimescapeListenEvent>) {
        runCatching {
            val file = File(context.filesDir, LOCAL_FILE_NAME)
            file.writeText(json.encodeToString(list))
        }.onFailure {
            Log.w(TAG, "Failed writing local timescape JSON", it)
        }
    }

    suspend fun syncWithGoogleDrive(context: Context): Boolean = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        if (!SonyAuthManager.getInstance(appCtx).isSignedIn) return@withContext false

        val cloudRaw = suspendCancellableCoroutine<String?> { cont ->
            SonyDriveApiClient.getInstance().downloadJsonFile(
                appCtx,
                CLOUD_FILE_NAME,
                object : SonyDriveApiClient.DriveCallback<String> {
                    override fun onSuccess(result: String?) {
                        if (cont.isActive) cont.resume(result)
                    }

                    override fun onError(error: String) {
                        Log.w(TAG, "Timescape download skipped/error: $error")
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        }

        val cloudEvents: List<TimescapeListenEvent> = if (!cloudRaw.isNullOrBlank()) {
            runCatching {
                json.decodeFromString<List<TimescapeListenEvent>>(cloudRaw)
            }.getOrElse { emptyList() }
        } else {
            emptyList()
        }

        val merged = synchronized(this@TimescapeRepository) {
            val map = LinkedHashMap<String, TimescapeListenEvent>()
            for (ev in cloudEvents) {
                map[ev.id] = ev
            }
            for (ev in _eventsFlow.value) {
                val prev = map[ev.id]
                map[ev.id] = if (prev != null) {
                    ev.copy(durationListenedMs = maxOf(ev.durationListenedMs, prev.durationListenedMs))
                } else {
                    ev
                }
            }
            val result = map.values.sortedByDescending { it.startedAtMs }
            _eventsFlow.value = result
            saveLocalLocked(appCtx, result)
            result
        }

        val payload = json.encodeToString(merged)
        suspendCancellableCoroutine { cont ->
            SonyDriveApiClient.getInstance().uploadJsonFile(
                appCtx,
                CLOUD_FILE_NAME,
                payload,
                object : SonyDriveApiClient.DriveCallback<Boolean> {
                    override fun onSuccess(result: Boolean?) {
                        if (cont.isActive) cont.resume(result == true)
                    }

                    override fun onError(error: String) {
                        Log.w(TAG, "Timescape upload failed: $error")
                        if (cont.isActive) cont.resume(false)
                    }
                },
            )
        }
    }

    suspend fun loadAddedSongsByDate(context: Context): Map<String, List<TimescapeAddedItem>> =
        withContext(Dispatchers.IO) {
            val grouped = LinkedHashMap<String, MutableList<TimescapeAddedItem>>()
            runCatching {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.ALBUM_ID,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_ADDED,
                )
                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
                val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    sortOrder,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val dateAddedSec = cursor.getLong(dateCol)
                        if (dateAddedSec <= 0L) continue
                        val addedMs = dateAddedSec * 1000L
                        val dateKey = formatDateKey(addedMs)
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id,
                        )
                        val albumId = cursor.getLong(albumIdCol)
                        val artworkUri = ContentUris.withAppendedId(
                            Uri.parse("content://media/external/audio/albumart"),
                            albumId,
                        )
                        val track = Track(
                            id = id,
                            title = cursor.getString(titleCol).orEmpty().ifBlank { "Unknown" },
                            artist = cursor.getString(artistCol).orEmpty().ifBlank { "Unknown Artist" },
                            album = cursor.getString(albumCol).orEmpty().ifBlank { "Unknown Album" },
                            albumId = albumId,
                            durationMs = cursor.getLong(durCol),
                            contentUri = contentUri,
                            artworkUri = artworkUri,
                            folderPath = "",
                            folderName = "",
                            source = TrackSource.LOCAL,
                        )
                        grouped.getOrPut(dateKey) { mutableListOf() }
                            .add(TimescapeAddedItem(track, addedMs, dateKey))
                    }
                }
            }.onFailure {
                Log.w(TAG, "Failed querying MediaStore added dates", it)
            }

            grouped.mapValues { (_, list) -> list.sortedByDescending { it.addedAtMs } }
        }

    fun toPlayableTrack(event: TimescapeListenEvent): Track {
        val isCloud = event.source == "gdrive" || event.uri.startsWith("gdrive://")
        val driveFileId = if (isCloud) {
            when {
                event.uri.startsWith("gdrive://") ->
                    event.uri.removePrefix("gdrive://").substringBefore('?').trim()
                event.playbackUri?.contains("/files/") == true ->
                    event.playbackUri.substringAfter("/files/").substringBefore('?').trim()
                else -> null
            }?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val uriStr = when {
            !event.playbackUri.isNullOrBlank() && !event.playbackUri.startsWith("gdrive://") ->
                event.playbackUri
            driveFileId != null ->
                "https://www.googleapis.com/drive/v3/files/$driveFileId?alt=media"
            else -> event.uri
        }
        val parsedUri = Uri.parse(uriStr)
        val idFromUri = parsedUri.lastPathSegment?.toLongOrNull() ?: event.startedAtMs
        return Track(
            id = if (isCloud) -kotlin.math.abs(event.startedAtMs) else idFromUri,
            title = event.title,
            artist = event.artist.ifBlank { if (isCloud) "Google Drive" else "Unknown Artist" },
            album = event.album.ifBlank { if (isCloud) "Cloud Library" else "Unknown Album" },
            albumId = -1L,
            durationMs = 0L,
            contentUri = parsedUri,
            artworkUri = null,
            folderPath = "",
            folderName = "",
            source = if (isCloud) TrackSource.GOOGLE_DRIVE else TrackSource.LOCAL,
            driveFileId = driveFileId,
        )
    }
}
