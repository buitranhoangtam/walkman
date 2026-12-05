package com.sonyericsson.music.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.sonyericsson.music.model.Playlist
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackMetadataOverride
import com.sonyericsson.music.model.WalkmanSyncPayload
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class WalkmanPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    var clearAudioEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLEAR_AUDIO, false)
        set(value) = prefs.edit().putBoolean(KEY_CLEAR_AUDIO, value).apply()

    var eqPresetIndex: Int
        get() = prefs.getInt(KEY_EQ_PRESET, 0)
        set(value) = prefs.edit().putInt(KEY_EQ_PRESET, value).apply()

    var eqBandLevels: List<Int>
        get() {
            val raw = prefs.getString(KEY_EQ_BANDS, null) ?: return emptyList()
            return raw.split(",").mapNotNull { it.trim().toIntOrNull() }
        }
        set(value) = prefs.edit().putString(KEY_EQ_BANDS, value.joinToString(",")).apply()

    var bassBoostStrength: Int
        get() = prefs.getInt(KEY_BASS_BOOST, 0)
        set(value) = prefs.edit().putInt(KEY_BASS_BOOST, value.coerceIn(0, 1000)).apply()

    var virtualizerStrength: Int
        get() = prefs.getInt(KEY_VIRTUALIZER, 0)
        set(value) = prefs.edit().putInt(KEY_VIRTUALIZER, value.coerceIn(0, 1000)).apply()

    var shakeControlEnabled: Boolean
        get() = prefs.getBoolean(KEY_SHAKE_CONTROL, false)
        set(value) = prefs.edit().putBoolean(KEY_SHAKE_CONTROL, value).apply()

    var pauseOnUnplug: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_ON_UNPLUG, true)
        set(value) = prefs.edit().putBoolean(KEY_PAUSE_ON_UNPLUG, value).apply()

    var showCloudInLibrary: Boolean
        get() = prefs.getBoolean(KEY_SHOW_CLOUD, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_CLOUD, value).apply()

    var visualizerMode: Int
        get() = prefs.getInt(KEY_VISUALIZER_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_VISUALIZER_MODE, value).apply()

    var artworkStyle: String
        get() = prefs.getString(KEY_ARTWORK_STYLE, ARTWORK_STYLE_NEW) ?: ARTWORK_STYLE_NEW
        set(value) = prefs.edit().putString(KEY_ARTWORK_STYLE, value).apply()

    var nowPlayingCardStyle: String
        get() = prefs.getString(KEY_NOW_PLAYING_CARD, CARD_STYLE_SEPARATE) ?: CARD_STYLE_SEPARATE
        set(value) = prefs.edit().putString(KEY_NOW_PLAYING_CARD, value).apply()

    var playlists: List<Playlist>
        get() {
            val raw = prefs.getString(KEY_PLAYLISTS_JSON, null) ?: return defaultPlaylists()
            return runCatching { json.decodeFromString<List<Playlist>>(raw) }
                .getOrElse { defaultPlaylists() }
        }
        set(value) {
            prefs.edit().putString(KEY_PLAYLISTS_JSON, json.encodeToString(value)).apply()
        }

    var favoriteTrackIds: Set<Long>
        get() {
            val raw = prefs.getString(KEY_FAVORITES, null) ?: return emptySet()
            return raw.split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
        }
        set(value) {
            prefs.edit().putString(KEY_FAVORITES, value.joinToString(",")).apply()
        }

    fun toggleFavorite(trackId: Long): Boolean {
        val current = favoriteTrackIds.toMutableSet()
        val added = if (current.contains(trackId)) {
            current.remove(trackId)
            false
        } else {
            current.add(trackId)
            true
        }
        favoriteTrackIds = current
        return added
    }

    var recentlyPlayedIds: List<Long>
        get() {
            val raw = prefs.getString(KEY_RECENTLY_PLAYED, null) ?: return emptyList()
            return raw.split(",").mapNotNull { it.trim().toLongOrNull() }
        }
        set(value) {
            prefs.edit().putString(KEY_RECENTLY_PLAYED, value.take(30).joinToString(",")).apply()
        }

    fun recordRecentlyPlayed(trackId: Long) {
        val updated = listOf(trackId) + recentlyPlayedIds.filter { it != trackId }
        recentlyPlayedIds = updated.take(30)
    }

    fun createPlaylist(name: String): Playlist {
        val trimmed = name.trim().ifEmpty { "New playlist" }
        val created = Playlist(
            id = "pl_${System.currentTimeMillis()}",
            name = trimmed,
            trackIds = emptyList(),
        )
        playlists = playlists + created
        return created
    }

    fun addTrackToPlaylist(playlistId: String, trackId: Long) {
        if (playlistId == "favorites") {
            favoriteTrackIds = favoriteTrackIds + trackId
            return
        }
        playlists = playlists.map { pl ->
            if (pl.id == playlistId && trackId !in pl.trackIds) {
                pl.copy(trackIds = pl.trackIds + trackId, updatedAt = System.currentTimeMillis())
            } else {
                pl
            }
        }
    }

    fun deletePlaylist(playlistId: String) {
        if (playlistId == "favorites" || playlistId == "recently_added") return
        playlists = playlists.filterNot { it.id == playlistId }
    }

    var trackOverrides: Map<Long, TrackMetadataOverride>
        get() {
            val raw = prefs.getString(KEY_TRACK_OVERRIDES_JSON, null) ?: return emptyMap()
            return runCatching { json.decodeFromString<List<TrackMetadataOverride>>(raw) }
                .getOrElse { emptyList() }
                .associateBy { it.trackId }
        }
        set(value) {
            prefs.edit().putString(KEY_TRACK_OVERRIDES_JSON, json.encodeToString(value.values.toList())).apply()
        }

    fun getTrackOverride(trackId: Long): TrackMetadataOverride? = trackOverrides[trackId]

    fun saveTrackOverride(override: TrackMetadataOverride) {
        val current = trackOverrides.toMutableMap()
        current[override.trackId] = override
        trackOverrides = current
    }

    fun applyTrackOverride(track: Track, overrides: Map<Long, TrackMetadataOverride> = trackOverrides): Track {
        val ov = overrides[track.id] ?: return track
        val artUri = ov.artworkFilePath
            ?.takeIf { it.isNotBlank() && File(it).exists() }
            ?.let { Uri.fromFile(File(it)) }
            ?: track.artworkUri
        return track.copy(
            title = ov.title.ifBlank { track.title },
            artist = ov.artist.ifBlank { track.artist },
            album = ov.album.ifBlank { track.album },
            artworkUri = artUri,
            originalTitle = track.originalTitle.ifBlank { track.title },
        )
    }

    fun exportSyncPayload(): WalkmanSyncPayload = WalkmanSyncPayload(
        updatedAt = System.currentTimeMillis(),
        playlists = playlists,
        favoriteTrackIds = favoriteTrackIds.toList(),
        clearAudioEnabled = clearAudioEnabled,
        eqPresetIndex = eqPresetIndex,
        eqBandLevels = eqBandLevels,
        bassBoostStrength = bassBoostStrength,
        virtualizerStrength = virtualizerStrength,
        shakeControlEnabled = shakeControlEnabled,
        pauseOnUnplug = pauseOnUnplug,
        showCloudInLibrary = showCloudInLibrary,
    )

    fun applySyncPayload(remote: WalkmanSyncPayload) {
        val mergedPlaylists = (playlists + remote.playlists)
            .groupBy { it.id }
            .mapNotNull { (_, items) -> items.maxByOrNull { it.updatedAt } }
        playlists = mergedPlaylists
        favoriteTrackIds = favoriteTrackIds + remote.favoriteTrackIds
        clearAudioEnabled = remote.clearAudioEnabled
        eqPresetIndex = remote.eqPresetIndex
        if (remote.eqBandLevels.isNotEmpty()) {
            eqBandLevels = remote.eqBandLevels
        }
        bassBoostStrength = remote.bassBoostStrength
        virtualizerStrength = remote.virtualizerStrength
        shakeControlEnabled = remote.shakeControlEnabled
        pauseOnUnplug = remote.pauseOnUnplug
        showCloudInLibrary = remote.showCloudInLibrary
    }

    private fun defaultPlaylists(): List<Playlist> = listOf(
        Playlist(id = "favorites", name = "Favorites", trackIds = emptyList()),
        Playlist(id = "recently_added", name = "Recently Added", trackIds = emptyList()),
    )

    companion object {
        const val PREFS_NAME = "walkman_reborn_prefs"
        const val KEY_CLEAR_AUDIO = "pref_key_clear_audio"
        const val KEY_EQ_PRESET = "pref_key_eq_preset"
        const val KEY_EQ_BANDS = "pref_key_eq_bands"
        const val KEY_BASS_BOOST = "pref_key_bass_boost"
        const val KEY_VIRTUALIZER = "pref_key_virtualizer"
        const val KEY_SHAKE_CONTROL = "pref_key_walkman_shake_control_setting"
        const val KEY_PAUSE_ON_UNPLUG = "pref_key_pause_on_unplug"
        const val KEY_SHOW_CLOUD = "pref_key_show_cloud"
        const val KEY_PLAYLISTS_JSON = "pref_key_playlists_json"
        const val KEY_FAVORITES = "pref_key_favorites"
        const val KEY_RECENTLY_PLAYED = "pref_key_recently_played"
        const val KEY_TRACK_OVERRIDES_JSON = "pref_key_track_overrides_json"
        const val KEY_VISUALIZER_MODE = "pref_key_visualizer_mode"
        const val KEY_ARTWORK_STYLE = "pref_key_artwork_style"
        const val ARTWORK_STYLE_CLASSIC = "classic"
        const val ARTWORK_STYLE_NEW = "new"
        const val ARTWORK_STYLE_ROUNDED_CARD = "rounded_card"
        const val KEY_NOW_PLAYING_CARD = "pref_key_now_playing_card"
        const val CARD_STYLE_NONE = "none"
        const val CARD_STYLE_SEPARATE = "card_pill"
        const val CARD_STYLE_UNIFIED = "unified"
    }
}
