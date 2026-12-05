package com.sonyericsson.music.ui.library

import android.content.Context
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.music.ui.player.WalkmanExtensionsUi
import java.util.Locale

object TrackActionsHelper {

    fun showTrackOptions(
        context: Context,
        track: Track,
        onLibraryMutated: () -> Unit,
    ) {
        val app = context.applicationContext as WalkmanApp
        val prefs = app.preferences
        val isFav = track.id in prefs.favoriteTrackIds

        val options = arrayOf(
            "Play next",
            "Add to queue",
            "Add to playlist",
            if (isFav) "Remove from Favorites" else "Add to Favorites",
            "Download music info",
            "More (Lyrics · Wiki · YouTube)",
            "Track info",
        )

        AlertDialog.Builder(context)
            .setTitle(track.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        app.playbackController.playNext(track)
                        Toast.makeText(context, "Playing next: ${track.title}", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        app.playbackController.addToQueue(track)
                        Toast.makeText(context, "Added to play queue", Toast.LENGTH_SHORT).show()
                    }
                    2 -> showAddToPlaylistDialog(context, track, onLibraryMutated)
                    3 -> {
                        val added = prefs.toggleFavorite(track.id)
                        Toast.makeText(
                            context,
                            if (added) "Added to Favorites" else "Removed from Favorites",
                            Toast.LENGTH_SHORT
                        ).show()
                        onLibraryMutated()
                    }
                    4 -> WalkmanExtensionsUi.showDownloadMusicInfoDialog(context, track, onLibraryMutated)
                    5 -> WalkmanExtensionsUi.showExtensionsMenu(context, track, onLibraryMutated)
                    6 -> showTrackInfoDialog(context, track)
                }
            }
            .show()
    }

    fun showCreatePlaylistDialog(
        context: Context,
        initialTrack: Track? = null,
        onCreated: () -> Unit,
    ) {
        val app = context.applicationContext as WalkmanApp
        val input = EditText(context).apply {
            hint = "Playlist name"
            setPadding(48, 28, 48, 28)
        }
        AlertDialog.Builder(context)
            .setTitle("Create new playlist")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text?.toString().orEmpty().trim()
                if (name.isNotEmpty()) {
                    val pl = app.preferences.createPlaylist(name)
                    if (initialTrack != null) {
                        app.preferences.addTrackToPlaylist(pl.id, initialTrack.id)
                    }
                    Toast.makeText(context, "Created \"$name\"", Toast.LENGTH_SHORT).show()
                    onCreated()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddToPlaylistDialog(
        context: Context,
        track: Track,
        onLibraryMutated: () -> Unit,
    ) {
        val app = context.applicationContext as WalkmanApp
        val playlists = app.preferences.playlists.filter { it.id != "recently_added" }
        val names = playlists.map { it.name }.toTypedArray() + "+ Create new playlist"

        AlertDialog.Builder(context)
            .setTitle("Add to playlist")
            .setItems(names) { _, which ->
                if (which == playlists.size) {
                    showCreatePlaylistDialog(context, track, onLibraryMutated)
                } else {
                    val chosen = playlists[which]
                    app.preferences.addTrackToPlaylist(chosen.id, track.id)
                    Toast.makeText(context, "Added to \"${chosen.name}\"", Toast.LENGTH_SHORT).show()
                    onLibraryMutated()
                }
            }
            .show()
    }

    private fun showTrackInfoDialog(context: Context, track: Track) {
        val sec = (track.durationMs / 1000L).coerceAtLeast(0L)
        val duration = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
        val source = if (track.source == TrackSource.GOOGLE_DRIVE) "Google Drive" else "Local storage"
        val message = buildString {
            appendLine("Title: ${track.title}")
            appendLine("Artist: ${track.artist}")
            appendLine("Album: ${track.album}")
            appendLine("Duration: $duration")
            appendLine("Folder: ${track.folderPath}")
            append("Source: $source")
        }
        AlertDialog.Builder(context)
            .setTitle("Track info")
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
