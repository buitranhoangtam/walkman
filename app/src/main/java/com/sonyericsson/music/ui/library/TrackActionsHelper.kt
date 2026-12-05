package com.sonyericsson.music.ui.library

import android.content.Context
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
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
            "Phát tiếp theo",
            "Thêm vào hàng đợi",
            "Thêm vào danh sách phát",
            if (isFav) "Bỏ khỏi Yêu thích" else "Thêm vào Yêu thích",
            "Thông tin bài hát",
        )

        AlertDialog.Builder(context)
            .setTitle(track.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        app.playbackController.playNext(track)
                        Toast.makeText(context, "Sẽ phát tiếp theo: ${track.title}", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        app.playbackController.addToQueue(track)
                        Toast.makeText(context, "Đã thêm vào hàng đợi", Toast.LENGTH_SHORT).show()
                    }
                    2 -> showAddToPlaylistDialog(context, track, onLibraryMutated)
                    3 -> {
                        val added = prefs.toggleFavorite(track.id)
                        Toast.makeText(
                            context,
                            if (added) "Đã thêm vào Yêu thích" else "Đã bỏ khỏi Yêu thích",
                            Toast.LENGTH_SHORT
                        ).show()
                        onLibraryMutated()
                    }
                    4 -> showTrackInfoDialog(context, track)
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
            hint = "Tên danh sách phát"
            setPadding(48, 28, 48, 28)
        }
        AlertDialog.Builder(context)
            .setTitle("Tạo danh sách phát mới")
            .setView(input)
            .setPositiveButton("Tạo") { _, _ ->
                val name = input.text?.toString().orEmpty().trim()
                if (name.isNotEmpty()) {
                    val pl = app.preferences.createPlaylist(name)
                    if (initialTrack != null) {
                        app.preferences.addTrackToPlaylist(pl.id, initialTrack.id)
                    }
                    Toast.makeText(context, "Đã tạo \"$name\"", Toast.LENGTH_SHORT).show()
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
        val names = playlists.map { it.name }.toTypedArray() + "+ Tạo danh sách phát mới"

        AlertDialog.Builder(context)
            .setTitle("Thêm vào danh sách phát")
            .setItems(names) { _, which ->
                if (which == playlists.size) {
                    showCreatePlaylistDialog(context, track, onLibraryMutated)
                } else {
                    val chosen = playlists[which]
                    app.preferences.addTrackToPlaylist(chosen.id, track.id)
                    Toast.makeText(context, "Đã thêm vào \"${chosen.name}\"", Toast.LENGTH_SHORT).show()
                    onLibraryMutated()
                }
            }
            .show()
    }

    private fun showTrackInfoDialog(context: Context, track: Track) {
        val sec = (track.durationMs / 1000L).coerceAtLeast(0L)
        val duration = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
        val source = if (track.source == TrackSource.GOOGLE_DRIVE) "Google Drive" else "Bộ nhớ máy"
        val message = buildString {
            appendLine("Tên bài: ${track.title}")
            appendLine("Nghệ sĩ: ${track.artist}")
            appendLine("Album: ${track.album}")
            appendLine("Thời lượng: $duration")
            appendLine("Thư mục: ${track.folderPath}")
            append("Nguồn: $source")
        }
        AlertDialog.Builder(context)
            .setTitle("Thông tin bài hát")
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
