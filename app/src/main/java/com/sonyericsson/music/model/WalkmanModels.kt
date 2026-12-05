package com.sonyericsson.music.model

import android.net.Uri
import kotlinx.serialization.Serializable

enum class TrackSource {
    LOCAL,
    GOOGLE_DRIVE,
    YOUTUBE,
}

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val contentUri: Uri,
    val artworkUri: Uri?,
    val folderPath: String,
    val folderName: String,
    val trackNumber: Int = 0,
    val dateAddedSec: Long = 0L,
    val source: TrackSource = TrackSource.LOCAL,
    val driveFileId: String? = null,
    val originalTitle: String = "",
)

data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val artworkUri: Uri?,
    val trackCount: Int,
)

data class Artist(
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val artworkUri: Uri?,
)

data class FolderBucket(
    val path: String,
    val name: String,
    val trackCount: Int,
    val tracks: List<Track>,
)

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<Long>,
    val updatedAt: Long = System.currentTimeMillis(),
)

enum class LibrarySection(val titleResName: String) {
    HOME("My Library"),
    PLAYLISTS("Playlists"),
    ARTISTS("Artists"),
    ALBUMS("Albums"),
    SONGS("Songs"),
    FOLDERS("Folders"),
    CLOUD("Google Drive"),
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimerRemainingMs: Long = 0L,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

@Serializable
data class TrackMetadataOverride(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val year: String? = null,
    val genre: String? = null,
    val artworkFilePath: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class WalkmanSyncPayload(
    val version: Int = 1,
    val updatedAt: Long = System.currentTimeMillis(),
    val playlists: List<Playlist> = emptyList(),
    val favoriteTrackIds: List<Long> = emptyList(),
    val clearAudioEnabled: Boolean = false,
    val eqPresetIndex: Int = 0,
    val eqBandLevels: List<Int> = emptyList(),
    val bassBoostStrength: Int = 0,
    val virtualizerStrength: Int = 0,
    val shakeControlEnabled: Boolean = false,
    val pauseOnUnplug: Boolean = true,
    val showCloudInLibrary: Boolean = true,
)
