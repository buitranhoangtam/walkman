package com.sonyericsson.music.data

import android.net.Uri
import android.util.Log
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.Locale
import kotlin.math.abs

/**
 * Searches YouTube (audio/music) and resolves audio-only stream URLs via NewPipeExtractor.
 */
object WalkmanYouTubeRepository {

    private const val TAG = "WalkmanYouTubeRepo"
    private const val STREAM_CACHE_TTL_MS = 3 * 60 * 1000L
    private const val STREAM_CACHE_MAX = 30

    @Volatile
    private var initialized = false

    private data class CachedAudioUrl(val url: String, val cachedAtMs: Long)

    private val audioUrlCache =
        object : LinkedHashMap<String, CachedAudioUrl>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAudioUrl>?): Boolean =
                size > STREAM_CACHE_MAX
        }

    fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkHttpYouTubeDownloader)
                val country = Locale.getDefault().country.ifBlank { "VN" }
                NewPipe.setPreferredContentCountry(ContentCountry(country))
                initialized = true
            }
        }
    }

    suspend fun searchMusic(query: String, limit: Int = 15): List<Track> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        ensureInitialized()

        val service = ServiceList.YouTube
        val videoTracks = runCatching {
            val handler = service.searchQHFactory.fromQuery(
                trimmed,
                listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
                ""
            )
            val info = SearchInfo.getInfo(service, handler)
            mapSearchItems(info.relatedItems, limit)
        }.onFailure {
            Log.w(TAG, "YouTube video search failed: ${it.message}")
        }.getOrDefault(emptyList())

        if (videoTracks.size >= 5) return@withContext videoTracks

        // Fallback to YouTube Music songs when general search returns few results
        val musicTracks = runCatching {
            val handler = service.searchQHFactory.fromQuery(
                trimmed,
                listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
                ""
            )
            val info = SearchInfo.getInfo(service, handler)
            mapSearchItems(info.relatedItems, limit)
        }.onFailure {
            Log.w(TAG, "YouTube Music search fallback failed: ${it.message}")
        }.getOrDefault(emptyList())

        val seenUrls = HashSet<String>()
        val merged = ArrayList<Track>(limit)
        for (track in videoTracks + musicTracks) {
            if (seenUrls.add(track.contentUri.toString())) {
                merged.add(track)
                if (merged.size >= limit) break
            }
        }
        merged
    }

    fun resolveAudioUrlBlocking(youtubeUrl: String): String? {
        val now = System.currentTimeMillis()
        synchronized(audioUrlCache) {
            val cached = audioUrlCache[youtubeUrl]
            if (cached != null && now - cached.cachedAtMs < STREAM_CACHE_TTL_MS) {
                return cached.url
            }
        }

        ensureInitialized()
        return runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, youtubeUrl)
            val best = pickBestAudioStream(info.audioStreams)
            val streamUrl = best?.content?.takeIf { it.isNotBlank() }
            if (streamUrl != null) {
                synchronized(audioUrlCache) {
                    audioUrlCache[youtubeUrl] = CachedAudioUrl(streamUrl, System.currentTimeMillis())
                }
            }
            streamUrl
        }.onFailure {
            Log.e(TAG, "Failed to resolve audio stream for $youtubeUrl", it)
        }.getOrNull()
    }

    fun isYouTubeUri(uri: Uri?): Boolean {
        val host = uri?.host?.lowercase(Locale.ROOT) ?: return false
        return host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host == "music.youtube.com"
    }

    private fun pickBestAudioStream(streams: List<AudioStream>): AudioStream? {
        val usable = streams.filter { it.isUrl && !it.content.isNullOrBlank() }
        if (usable.isEmpty()) return null

        // Prefer M4A (AAC) for broad ExoPlayer seek/codec compatibility, then highest bitrate
        return usable.maxWithOrNull(
            compareBy<AudioStream> { it.format == MediaFormat.M4A }
                .thenBy { it.averageBitrate }
        )
    }

    private fun mapSearchItems(items: List<*>, limit: Int): List<Track> {
        val tracks = ArrayList<Track>(limit)
        for (raw in items) {
            val item = raw as? StreamInfoItem ?: continue
            if (item.streamType == StreamType.LIVE_STREAM || item.streamType == StreamType.AUDIO_LIVE_STREAM) {
                continue
            }
            val url = item.url?.takeIf { it.isNotBlank() } ?: continue
            val title = item.name?.takeIf { it.isNotBlank() } ?: continue
            val artist = item.uploaderName?.takeIf { it.isNotBlank() } ?: "YouTube"
            val durationMs = item.duration.coerceAtLeast(0L) * 1000L
            val thumbUrl = item.thumbnails.maxByOrNull { it.height }?.url?.takeIf { it.isNotBlank() }
            val stableId = -abs(url.hashCode().toLong()) - 1_000_000L

            tracks.add(
                Track(
                    id = stableId,
                    title = title,
                    artist = artist,
                    album = "YouTube",
                    albumId = -2L,
                    durationMs = durationMs,
                    contentUri = Uri.parse(url),
                    artworkUri = thumbUrl?.let(Uri::parse),
                    folderPath = "",
                    folderName = "YouTube",
                    source = TrackSource.YOUTUBE,
                )
            )
            if (tracks.size >= limit) break
        }
        return tracks
    }
}
