package com.sonyericsson.music.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer

data class MusicInfoResult(
    val title: String,
    val artist: String,
    val album: String,
    val year: String?,
    val genre: String?,
    val artworkUrl: String?,
    val sourceName: String,
)

data class LyricsResult(
    val title: String,
    val artist: String,
    val plainLyrics: String?,
    val syncedLyrics: String?,
    val sourceName: String,
)

data class WikiSummaryResult(
    val title: String,
    val description: String?,
    val extract: String,
    val pageUrl: String,
)

object WalkmanExtensionsRepository {

    private const val TIMEOUT_MS = 10_000
    private const val USER_AGENT = "WalkmanReborn/1.0 (com.sonyericsson.walkman)"

    fun isPlaceholderArtist(artist: String?): Boolean {
        val v = artist?.trim().orEmpty()
        return v.isEmpty() ||
            v.equals("Unknown Artist", true) ||
            v.equals("Google Drive", true) ||
            v.equals("<unknown>", true)
    }

    fun isPlaceholderAlbum(album: String?): Boolean {
        val v = album?.trim().orEmpty()
        return v.isEmpty() ||
            v.equals("Unknown Album", true) ||
            v.equals("Google Drive", true) ||
            v.equals("Nearby Playing", true)
    }

    suspend fun searchMusicInfo(titleQuery: String, artistQuery: String): List<MusicInfoResult> =
        withContext(Dispatchers.IO) {
            val rawTitle = titleQuery.trim().takeUnless { it.equals("Unknown Track", true) }.orEmpty()
            val cleanArtist = artistQuery.trim().takeUnless { isPlaceholderArtist(it) }.orEmpty()
            if (rawTitle.isBlank() && cleanArtist.isBlank()) return@withContext emptyList()

            val candidates = buildSearchCandidates(rawTitle, cleanArtist)
            for (query in candidates) {
                val itunes = searchItunes(query)
                val deezer = searchDeezer(query)
                val merged = (itunes + deezer)
                    .distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}|${it.album.lowercase()}" }
                val relevant = filterAndRankResults(merged, query)
                if (relevant.isNotEmpty()) return@withContext relevant
            }

            val primaryTitle = normalizeTrackFragment(rawTitle.substringBefore('/'))
            val mb = searchMusicBrainz(primaryTitle.ifBlank { rawTitle }, cleanArtist)
            filterAndRankResults(mb, primaryTitle.ifBlank { rawTitle })
        }

    private fun filterAndRankResults(results: List<MusicInfoResult>, query: String): List<MusicInfoResult> {
        val tokens = foldForMatch(query)
            .split(Regex("[^a-z0-9\\u4e00-\\u9fff]+"))
            .filter { it.length >= 2 || (it.length == 1 && it[0].code > 127) }
            .distinct()
        if (tokens.isEmpty()) return results

        val minMatches = if (tokens.size <= 1) 1 else (tokens.size + 1) / 2
        return results
            .mapNotNull { item ->
                val haystack = foldForMatch("${item.title} ${item.artist} ${item.album}")
                val matched = tokens.count { haystack.contains(it) }
                if (matched >= minMatches) item to matched else null
            }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun foldForMatch(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
    }

    private fun buildSearchCandidates(rawTitle: String, cleanArtist: String): List<String> {
        val slashParts = rawTitle.split("/")
            .map { normalizeTrackFragment(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        val fullClean = normalizeTrackFragment(rawTitle)

        return buildList {
            if (cleanArtist.isNotEmpty() && fullClean.isNotEmpty()) {
                add("$cleanArtist $fullClean")
            }
            for (part in slashParts) {
                if (cleanArtist.isNotEmpty()) add("$cleanArtist $part")
            }
            for (part in slashParts) {
                add(part)
            }
            if (fullClean.isNotEmpty()) {
                add(fullClean)
            }
        }.distinct().take(6)
    }

    private fun normalizeTrackFragment(raw: String): String {
        return raw
            .replace(Regex("^\\d+[.\\-_\\s]+"), "")
            .replace(Regex("\\([^)]*\\)|\\[[^\\]]*]|（[^）]*）|【[^】]*】"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun searchDeezer(term: String): List<MusicInfoResult> = runCatching {
        val encoded = encode(term)
        val url = "https://api.deezer.com/search?q=$encoded&limit=10"
        val body = httpGet(url) ?: return emptyList()
        val root = JSONObject(body)
        val arr = root.optJSONArray("data") ?: return emptyList()
        val list = ArrayList<MusicInfoResult>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val trackName = obj.optString("title").trim()
            val artistObj = obj.optJSONObject("artist")
            val artistName = artistObj?.optString("name")?.trim().orEmpty()
            if (trackName.isEmpty() || artistName.isEmpty()) continue
            val albumObj = obj.optJSONObject("album")
            val albumName = albumObj?.optString("title")?.trim()?.takeIf { it.isNotEmpty() } ?: "Unknown Album"
            val artUrl = albumObj?.optString("cover_xl")?.trim()?.takeIf { it.isNotEmpty() }
                ?: albumObj?.optString("cover_big")?.trim()?.takeIf { it.isNotEmpty() }
                ?: albumObj?.optString("cover_medium")?.trim()?.takeIf { it.isNotEmpty() }
            list.add(
                MusicInfoResult(
                    title = trackName,
                    artist = artistName,
                    album = albumName,
                    year = null,
                    genre = null,
                    artworkUrl = artUrl,
                    sourceName = "Deezer",
                )
            )
        }
        list
    }.getOrElse { emptyList() }

    private fun searchItunes(term: String): List<MusicInfoResult> = runCatching {
        val encoded = encode(term)
        val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=12"
        val body = httpGet(url) ?: return emptyList()
        val root = JSONObject(body)
        val arr = root.optJSONArray("results") ?: return emptyList()
        val list = ArrayList<MusicInfoResult>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val trackName = obj.optString("trackName").trim()
            val artistName = obj.optString("artistName").trim()
            if (trackName.isEmpty() || artistName.isEmpty()) continue
            val albumName = obj.optString("collectionName").trim().ifEmpty { "Unknown Album" }
            val releaseDate = obj.optString("releaseDate").takeIf { it.length >= 4 }?.substring(0, 4)
            val genre = obj.optString("primaryGenreName").trim().takeIf { it.isNotEmpty() }
            val art100 = obj.optString("artworkUrl100").trim()
            val artHd = art100.takeIf { it.isNotEmpty() }
                ?.replace("100x100bb", "600x600bb")
                ?.replace("100x100", "600x600")
            list.add(
                MusicInfoResult(
                    title = trackName,
                    artist = artistName,
                    album = albumName,
                    year = releaseDate,
                    genre = genre,
                    artworkUrl = artHd,
                    sourceName = "iTunes",
                )
            )
        }
        list
    }.getOrElse { emptyList() }

    private fun searchMusicBrainz(title: String, artist: String): List<MusicInfoResult> = runCatching {
        val queryParts = buildList {
            if (title.isNotEmpty()) add("recording:${encode("\"$title\"")}")
            if (artist.isNotEmpty() && !artist.equals("Unknown Artist", true)) {
                add("artist:${encode("\"$artist\"")}")
            }
        }
        if (queryParts.isEmpty()) return emptyList()
        val url = "https://musicbrainz.org/ws/2/recording/?query=${queryParts.joinToString("%20AND%20")}&fmt=json&limit=8"
        val body = httpGet(url) ?: return emptyList()
        val root = JSONObject(body)
        val recordings = root.optJSONArray("recordings") ?: return emptyList()
        val list = ArrayList<MusicInfoResult>(recordings.length())
        for (i in 0 until recordings.length()) {
            val rec = recordings.optJSONObject(i) ?: continue
            val recTitle = rec.optString("title").trim()
            if (recTitle.isEmpty()) continue
            val artistCredits = rec.optJSONArray("artist-credit")
            val artistName = artistCredits?.optJSONObject(0)?.optString("name")?.trim()
                ?.takeIf { it.isNotEmpty() } ?: artist.ifEmpty { "Unknown Artist" }
            val releases = rec.optJSONArray("releases")
            val firstRelease = releases?.optJSONObject(0)
            val albumName = firstRelease?.optString("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Unknown Album"
            val releaseId = firstRelease?.optString("id")?.trim()?.takeIf { it.isNotEmpty() }
            val year = firstRelease?.optString("date")?.takeIf { it.length >= 4 }?.substring(0, 4)
            val artUrl = releaseId?.let { "https://coverartarchive.org/release/$it/front-500" }
            list.add(
                MusicInfoResult(
                    title = recTitle,
                    artist = artistName,
                    album = albumName,
                    year = year,
                    genre = null,
                    artworkUrl = artUrl,
                    sourceName = "MusicBrainz",
                )
            )
        }
        list
    }.getOrElse { emptyList() }

    suspend fun downloadArtworkToInternal(
        context: Context,
        trackId: Long,
        imageUrl: String?,
    ): String? = withContext(Dispatchers.IO) {
        if (imageUrl.isNullOrBlank()) return@withContext null
        runCatching {
            val dir = File(context.filesDir, "downloaded_artworks").apply { mkdirs() }
            val target = File(dir, "track_${trackId}.jpg")
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (conn.responseCode !in 200..299) return@withContext null
                conn.inputStream.use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output)
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (target.exists() && target.length() > 0L) target.absolutePath else null
        }.getOrNull()
    }

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim().takeUnless { isPlaceholderArtist(it) }.orEmpty()
        if (cleanTitle.isEmpty()) return@withContext null

        val exact = runCatching {
            val params = buildString {
                append("track_name=").append(encode(cleanTitle))
                if (cleanArtist.isNotEmpty()) append("&artist_name=").append(encode(cleanArtist))
                if (!isPlaceholderAlbum(album)) {
                    append("&album_name=").append(encode(album.trim()))
                }
                if (durationMs > 1000L) append("&duration=").append(durationMs / 1000L)
            }
            val body = httpGet("https://lrclib.net/api/get?$params") ?: return@runCatching null
            parseLrcObject(JSONObject(body))
        }.getOrNull()
        if (exact != null) return@withContext exact

        runCatching {
            val query = listOf(cleanArtist, cleanTitle).filter { it.isNotEmpty() }.joinToString(" ")
            val body = httpGet("https://lrclib.net/api/search?q=${encode(query)}") ?: return@runCatching null
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val parsed = parseLrcObject(arr.optJSONObject(i) ?: continue)
                if (parsed != null) return@runCatching parsed
            }
            null
        }.getOrNull()
    }

    private fun parseLrcObject(obj: JSONObject): LyricsResult? {
        val plain = obj.optString("plainLyrics").trim().takeIf { it.isNotEmpty() }
        val synced = obj.optString("syncedLyrics").trim().takeIf { it.isNotEmpty() }
        if (plain == null && synced == null) return null
        return LyricsResult(
            title = obj.optString("trackName").ifBlank { "Lyrics" },
            artist = obj.optString("artistName"),
            plainLyrics = plain,
            syncedLyrics = synced,
            sourceName = "LRCLIB",
        )
    }

    suspend fun fetchArtistSummary(artist: String): WikiSummaryResult? = withContext(Dispatchers.IO) {
        val cleanArtist = artist.trim()
        if (isPlaceholderArtist(cleanArtist)) return@withContext null
        runCatching {
            val slug = encode(cleanArtist.replace(' ', '_'))
            val body = httpGet("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
                ?: return@withContext null
            val obj = JSONObject(body)
            val extract = obj.optString("extract").trim()
            if (extract.isEmpty()) return@withContext null
            val pageUrl = obj.optJSONObject("content_urls")
                ?.optJSONObject("mobile")
                ?.optString("page")
                ?.takeIf { it.isNotBlank() }
                ?: "https://en.m.wikipedia.org/wiki/$slug"
            WikiSummaryResult(
                title = obj.optString("title").ifBlank { cleanArtist },
                description = obj.optString("description").trim().takeIf { it.isNotEmpty() },
                extract = extract,
                pageUrl = pageUrl,
            )
        }.getOrNull()
    }

    private fun httpGet(urlString: String): String? {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
