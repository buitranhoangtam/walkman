package com.sonyericsson.music.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.sonyericsson.music.model.Album
import com.sonyericsson.music.model.Artist
import com.sonyericsson.music.model.FolderBucket
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MediaStoreRepository(private val context: Context) {

    suspend fun loadTracks(): List<Track> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<Track>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DATE_ADDED,
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 1000"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        val walkmanPrefs = WalkmanPreferences(context)
        val overrides = walkmanPrefs.trackOverrides

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown Track"
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                        ?: "Unknown Artist"
                    val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                    val albumId = cursor.getLong(albumIdCol)
                    val durationMs = cursor.getLong(durationCol)
                    val rawPath = cursor.getString(dataCol).orEmpty()
                    val parentFile = if (rawPath.isNotBlank()) File(rawPath).parentFile else null
                    val folderPath = parentFile?.absolutePath ?: "/Music"
                    val folderName = parentFile?.name?.takeIf { it.isNotBlank() } ?: "Music"

                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val artworkUri = ContentUris.withAppendedId(ALBUM_ART_URI, albumId)

                    val rawTrack = Track(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        albumId = albumId,
                        durationMs = durationMs,
                        contentUri = contentUri,
                        artworkUri = artworkUri,
                        folderPath = folderPath,
                        folderName = folderName,
                        trackNumber = cursor.getInt(trackCol),
                        dateAddedSec = cursor.getLong(addedCol),
                        source = TrackSource.LOCAL,
                        originalTitle = title,
                    )
                    tracks.add(walkmanPrefs.applyTrackOverride(rawTrack, overrides))
                }
            }
        }
        tracks
    }

    fun groupAlbums(tracks: List<Track>): List<Album> =
        tracks.groupBy { it.albumId }
            .map { (albumId, items) ->
                val first = items.first()
                Album(
                    id = albumId,
                    title = first.album,
                    artist = first.artist,
                    artworkUri = first.artworkUri,
                    trackCount = items.size,
                )
            }
            .sortedBy { it.title.lowercase() }

    fun groupArtists(tracks: List<Track>): List<Artist> =
        tracks.groupBy { it.artist }
            .map { (artistName, items) ->
                Artist(
                    name = artistName,
                    albumCount = items.map { it.albumId }.distinct().size,
                    trackCount = items.size,
                    artworkUri = items.firstOrNull()?.artworkUri,
                )
            }
            .sortedBy { it.name.lowercase() }

    fun groupFolders(tracks: List<Track>): List<FolderBucket> =
        tracks.groupBy { it.folderPath }
            .map { (path, items) ->
                FolderBucket(
                    path = path,
                    name = items.first().folderName,
                    trackCount = items.size,
                    tracks = items.sortedBy { it.title.lowercase() },
                )
            }
            .sortedBy { it.name.lowercase() }

    companion object {
        private val ALBUM_ART_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
