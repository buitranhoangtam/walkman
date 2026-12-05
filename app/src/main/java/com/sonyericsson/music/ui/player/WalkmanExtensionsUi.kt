package com.sonyericsson.music.ui.player

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.data.MusicInfoResult
import com.sonyericsson.music.data.WalkmanExtensionsRepository
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackMetadataOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object WalkmanExtensionsUi {

    fun showExtensionsMenu(
        context: Context,
        track: Track,
        onIdentifyWithTrackId: (() -> Unit)? = null,
        onMetadataUpdated: (() -> Unit)? = null,
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_walkman_extensions, null)
        val headerArt = view.findViewById<ImageView>(R.id.ext_header_art)
        val headerTitle = view.findViewById<TextView>(R.id.ext_header_title)
        val headerSub = view.findViewById<TextView>(R.id.ext_header_subtitle)

        headerArt.clipToOutline = true
        headerArt.load(track.artworkUri) {
            placeholder(R.drawable.ic_walkman_launcher)
            error(R.drawable.ic_walkman_launcher)
        }
        headerTitle.text = track.title
        val cleanArtist = track.artist.takeUnless { WalkmanExtensionsRepository.isPlaceholderArtist(it) }
        headerSub.text = cleanArtist ?: "Cloud / Local Track"

        val dialog = AlertDialog.Builder(context)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val trackIdRow = view.findViewById<View>(R.id.ext_item_trackid)
        if (onIdentifyWithTrackId != null) {
            trackIdRow.visibility = View.VISIBLE
            trackIdRow.setOnClickListener {
                dialog.dismiss()
                onIdentifyWithTrackId()
            }
        } else {
            trackIdRow.visibility = View.GONE
        }

        view.findViewById<View>(R.id.ext_item_lyrics).setOnClickListener {
            dialog.dismiss()
            showLyricsDialog(context, track)
        }
        view.findViewById<View>(R.id.ext_item_wikipedia).setOnClickListener {
            dialog.dismiss()
            showWikipediaDialog(context, track)
        }
        view.findViewById<View>(R.id.ext_item_youtube).setOnClickListener {
            dialog.dismiss()
            openYouTubeSearch(context, track)
        }
        view.findViewById<View>(R.id.ext_item_download_info).setOnClickListener {
            dialog.dismiss()
            showDownloadMusicInfoDialog(context, track, onMetadataUpdated)
        }
        view.findViewById<View>(R.id.ext_close_btn).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    fun applyExternalTrackIdResult(
        context: Context,
        track: Track,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String?,
        onMetadataUpdated: (() -> Unit)? = null,
    ) {
        val cleanTitle = title.trim().ifEmpty { track.title }
        val cleanArtist = artist.trim().ifEmpty { track.artist }
        val cleanAlbum = album.trim().ifEmpty { track.album }
        val app = context.applicationContext as WalkmanApp
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            val localArtPath = WalkmanExtensionsRepository.downloadArtworkToInternal(
                context = app,
                trackId = track.id,
                imageUrl = artworkUrl,
            )
            val override = TrackMetadataOverride(
                trackId = track.id,
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                artworkFilePath = localArtPath,
            )
            app.preferences.saveTrackOverride(override)
            val updatedTrack = app.preferences.applyTrackOverride(track)
            app.playbackController.updateTrackMetadata(updatedTrack)
            onMetadataUpdated?.invoke()
            Toast.makeText(
                context,
                "TrackID™ updated: $cleanTitle — $cleanArtist",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun showLyricsDialog(context: Context, track: Track) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dialog = AlertDialog.Builder(context)
            .setTitle("${track.title} — Lyrics")
            .setMessage("Searching for lyrics…")
            .setPositiveButton("Search on Google") { _, _ ->
                openGoogleLyricsSearch(context, track)
            }
            .setNegativeButton(android.R.string.ok, null)
            .create()

        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()

        scope.launch {
            val result = WalkmanExtensionsRepository.fetchLyrics(
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationMs = track.durationMs,
            )
            if (!dialog.isShowing) return@launch
            if (result == null) {
                dialog.setMessage("No lyrics found for \"${track.title}\" by ${track.artist}.\n\nTap \"Search on Google\" to search the web.")
            } else {
                val cleanText = result.plainLyrics ?: result.syncedLyrics
                    ?.replace(Regex("\\[\\d{2}:\\d{2}(?:\\.\\d{2,3})?]\\s*"), "")
                    .orEmpty()
                dialog.setMessage("$cleanText\n\n— Source: ${result.sourceName}")
            }
        }
    }

    fun showWikipediaDialog(context: Context, track: Track) {
        val artist = track.artist.trim()
        if (WalkmanExtensionsRepository.isPlaceholderArtist(artist)) {
            Toast.makeText(context, "No artist name available for this track", Toast.LENGTH_SHORT).show()
            return
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var resolvedUrl = "https://en.m.wikipedia.org/wiki/${Uri.encode(artist.replace(' ', '_'))}"

        val dialog = AlertDialog.Builder(context)
            .setTitle("$artist — Wikipedia")
            .setMessage("Loading artist info from Wikipedia…")
            .setPositiveButton("Open Wikipedia") { _, _ ->
                openBrowserUrl(context, resolvedUrl)
            }
            .setNegativeButton(android.R.string.ok, null)
            .create()

        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()

        scope.launch {
            val summary = WalkmanExtensionsRepository.fetchArtistSummary(artist)
            if (!dialog.isShowing) return@launch
            if (summary == null) {
                dialog.setMessage("No Wikipedia summary found for \"$artist\".\n\nTap \"Open Wikipedia\" to view on Wikipedia.")
            } else {
                resolvedUrl = summary.pageUrl
                val subtitle = summary.description?.let { "$it\n\n" }.orEmpty()
                dialog.setTitle("${summary.title} — Wikipedia")
                dialog.setMessage("$subtitle${summary.extract}")
            }
        }
    }

    fun openYouTubeSearch(context: Context, track: Track) {
        val query = buildQuery(track.artist, track.title)
        val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(ytIntent)
        } catch (_: ActivityNotFoundException) {
            openBrowserUrl(context, "https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        }
    }

    fun showDownloadMusicInfoDialog(
        context: Context,
        track: Track,
        onMetadataUpdated: (() -> Unit)? = null,
    ) {
        val app = context.applicationContext as WalkmanApp
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_download_music_info, null)

        val titleEdit = view.findViewById<EditText>(R.id.info_search_title)
        val artistEdit = view.findViewById<EditText>(R.id.info_search_artist)
        val searchBtn = view.findViewById<Button>(R.id.info_search_btn)
        val progress = view.findViewById<ProgressBar>(R.id.info_search_progress)
        val emptyText = view.findViewById<TextView>(R.id.info_search_empty)
        val recycler = view.findViewById<RecyclerView>(R.id.info_search_results)

        titleEdit.setText(track.title)
        artistEdit.setText(
            if (WalkmanExtensionsRepository.isPlaceholderArtist(track.artist)) "" else track.artist
        )

        var dialog: AlertDialog? = null
        var activeJob: Job? = null

        val adapter = MusicInfoAdapter { chosen ->
            activeJob?.cancel()
            progress.visibility = View.VISIBLE
            recycler.visibility = View.GONE
            emptyText.visibility = View.GONE

            activeJob = scope.launch {
                val localArtPath = WalkmanExtensionsRepository.downloadArtworkToInternal(
                    context = app,
                    trackId = track.id,
                    imageUrl = chosen.artworkUrl,
                )
                val override = TrackMetadataOverride(
                    trackId = track.id,
                    title = chosen.title,
                    artist = chosen.artist,
                    album = chosen.album,
                    year = chosen.year,
                    genre = chosen.genre,
                    artworkFilePath = localArtPath,
                )
                app.preferences.saveTrackOverride(override)
                val updatedTrack = app.preferences.applyTrackOverride(track)
                app.playbackController.updateTrackMetadata(updatedTrack)
                onMetadataUpdated?.invoke()
                Toast.makeText(
                    context,
                    "Updated info: ${chosen.title} — ${chosen.artist}",
                    Toast.LENGTH_SHORT
                ).show()
                dialog?.dismiss()
            }
        }

        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = adapter

        fun performSearch() {
            val qTitle = titleEdit.text?.toString().orEmpty().trim()
            val qArtist = artistEdit.text?.toString().orEmpty().trim()
            if (qTitle.isEmpty() && qArtist.isEmpty()) {
                Toast.makeText(context, "Enter a track title or artist", Toast.LENGTH_SHORT).show()
                return
            }
            activeJob?.cancel()
            progress.visibility = View.VISIBLE
            emptyText.visibility = View.GONE
            recycler.visibility = View.GONE

            activeJob = scope.launch {
                val results = WalkmanExtensionsRepository.searchMusicInfo(qTitle, qArtist)
                progress.visibility = View.GONE
                if (results.isEmpty()) {
                    emptyText.visibility = View.VISIBLE
                    recycler.visibility = View.GONE
                } else {
                    emptyText.visibility = View.GONE
                    recycler.visibility = View.VISIBLE
                    adapter.submitList(results)
                }
            }
        }

        searchBtn.setOnClickListener { performSearch() }
        artistEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else {
                false
            }
        }

        dialog = AlertDialog.Builder(context)
            .setTitle("Download music info")
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()

        performSearch()
    }

    private fun openGoogleLyricsSearch(context: Context, track: Track) {
        val query = "${buildQuery(track.artist, track.title)} lyrics"
        val webSearchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(webSearchIntent)
        } catch (_: ActivityNotFoundException) {
            openBrowserUrl(context, "https://www.google.com/search?q=${Uri.encode(query)}")
        }
    }

    private fun openBrowserUrl(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildQuery(artist: String, title: String): String {
        val cleanArtist = artist.trim()
            .takeUnless { WalkmanExtensionsRepository.isPlaceholderArtist(it) }
            .orEmpty()
        return listOf(cleanArtist, title.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private class MusicInfoAdapter(
        private val onClick: (MusicInfoResult) -> Unit,
    ) : RecyclerView.Adapter<MusicInfoAdapter.ViewHolder>() {

        private var items: List<MusicInfoResult> = emptyList()

        fun submitList(newItems: List<MusicInfoResult>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_music_info_result, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val art = itemView.findViewById<ImageView>(R.id.info_result_art)
            private val title = itemView.findViewById<TextView>(R.id.info_result_title)
            private val artist = itemView.findViewById<TextView>(R.id.info_result_artist)
            private val meta = itemView.findViewById<TextView>(R.id.info_result_meta)

            fun bind(item: MusicInfoResult) {
                title.text = item.title
                artist.text = item.artist
                meta.text = listOfNotNull(
                    item.album,
                    item.year,
                    item.genre,
                    item.sourceName,
                ).joinToString(" · ")
                art.load(item.artworkUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_walkman_launcher)
                    error(R.drawable.ic_walkman_launcher)
                }
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
