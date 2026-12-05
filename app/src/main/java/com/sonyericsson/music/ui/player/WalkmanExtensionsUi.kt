package com.sonyericsson.music.ui.player

import android.Manifest
import android.app.Activity
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.liquidglass.LiquidGlassView
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.data.MusicInfoResult
import com.sonyericsson.music.data.TrackIdFailure
import com.sonyericsson.music.data.TrackIdMatch
import com.sonyericsson.music.data.WalkmanExtensionsRepository
import com.sonyericsson.music.data.WalkmanTrackIdEngine
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackMetadataOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object WalkmanExtensionsUi {

    private interface OverlayHandle {
        val isShowing: Boolean
        fun dismiss()
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    /**
     * Renders [contentView] inside a rounded LiquidGlassView overlay attached to the host
     * Activity's root container so the content behind the popup is blurred while the outer
     * NowPlaying canvas remains clearly visible.
     */
    private fun showGlassOverlay(
        context: Context,
        contentView: View,
        onDismiss: (() -> Unit)? = null,
    ): OverlayHandle {
        val activity = context.findActivity()
        val rootContainer = activity?.findViewById<FrameLayout>(R.id.root_container)
        val backdropSource = activity?.findViewById<View>(R.id.main_backdrop_source)

        if (rootContainer == null || backdropSource == null) {
            val fallback = AlertDialog.Builder(context)
                .setView(contentView)
                .create()
            fallback.window?.setBackgroundDrawableResource(android.R.color.transparent)
            fallback.setOnDismissListener { onDismiss?.invoke() }
            fallback.show()
            return object : OverlayHandle {
                override val isShowing: Boolean get() = fallback.isShowing
                override fun dismiss() = fallback.dismiss()
            }
        }

        val density = context.resources.displayMetrics.density
        val cornerPx = 22f * density
        val hMargin = (20f * density).toInt()
        val vMargin = (56f * density).toInt()

        val scrim = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.argb(80, 0, 0, 0))
            isClickable = true
            isFocusable = true
            alpha = 0f
        }

        val glassCard = LiquidGlassView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ).apply {
                setMargins(hMargin, vMargin, hMargin, vMargin)
            }
            this.backdropSource = backdropSource
            cornerRadius = cornerPx
            enableAdaptiveTint = false
            glassTint = Color.argb(215, 16, 20, 28)
            blurAmount = 0.65f
            isClickable = true
            isFocusable = true
            foreground = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                this.cornerRadius = cornerPx
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(48, 255, 255, 255))
            }
            scaleX = 0.94f
            scaleY = 0.94f
        }

        glassCard.addView(
            contentView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        scrim.addView(glassCard)
        rootContainer.addView(scrim)

        var active = true
        var backCallback: OnBackPressedCallback? = null

        val handle = object : OverlayHandle {
            override val isShowing: Boolean get() = active

            override fun dismiss() {
                if (!active) return
                active = false
                backCallback?.remove()
                backCallback = null
                glassCard.animate()
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .setDuration(140L)
                    .start()
                scrim.animate()
                    .alpha(0f)
                    .setDuration(140L)
                    .withEndAction {
                        rootContainer.removeView(scrim)
                        onDismiss?.invoke()
                    }
                    .start()
            }
        }

        scrim.setOnClickListener { handle.dismiss() }

        if (activity is ComponentActivity) {
            val cb = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handle.dismiss()
                }
            }
            backCallback = cb
            activity.onBackPressedDispatcher.addCallback(activity, cb)
        }

        scrim.animate().alpha(1f).setDuration(180L).start()
        glassCard.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()

        return handle
    }

    fun showVisualizerSelector(
        context: Context,
        currentMode: Int,
        onSelectMode: (Int) -> Unit,
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_visualizer_picker, null)
        view.findViewById<View>(R.id.vis_check_blur).visibility = if (currentMode == 0) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.vis_check_graffiti).visibility = if (currentMode == 1) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.vis_check_fluid).visibility = if (currentMode == 2) View.VISIBLE else View.GONE

        val overlay = showGlassOverlay(context, view)
        view.findViewById<View>(R.id.vis_opt_blur).setOnClickListener {
            overlay.dismiss()
            onSelectMode(0)
        }
        view.findViewById<View>(R.id.vis_opt_graffiti).setOnClickListener {
            overlay.dismiss()
            onSelectMode(1)
        }
        view.findViewById<View>(R.id.vis_opt_fluid).setOnClickListener {
            overlay.dismiss()
            onSelectMode(2)
        }
        view.findViewById<View>(R.id.vis_close_btn).setOnClickListener {
            overlay.dismiss()
        }
    }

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

        val overlay = showGlassOverlay(context, view)

        val trackIdRow = view.findViewById<View>(R.id.ext_item_trackid)
        if (onIdentifyWithTrackId != null) {
            trackIdRow.visibility = View.VISIBLE
            trackIdRow.setOnClickListener {
                overlay.dismiss()
                onIdentifyWithTrackId()
            }
        } else {
            trackIdRow.visibility = View.GONE
        }

        view.findViewById<View>(R.id.ext_item_lyrics).setOnClickListener {
            overlay.dismiss()
            showLyricsDialog(context, track)
        }
        view.findViewById<View>(R.id.ext_item_wikipedia).setOnClickListener {
            overlay.dismiss()
            showWikipediaDialog(context, track)
        }
        view.findViewById<View>(R.id.ext_item_youtube).setOnClickListener {
            overlay.dismiss()
            openYouTubeSearch(context, track)
        }
        view.findViewById<View>(R.id.ext_item_download_info).setOnClickListener {
            overlay.dismiss()
            showDownloadMusicInfoDialog(context, track, onMetadataUpdated)
        }
        view.findViewById<View>(R.id.ext_close_btn).setOnClickListener {
            overlay.dismiss()
        }
    }

    fun identifyInlineWithTrackId(
        context: Context,
        track: Track,
        onRequestMicPermission: () -> Unit,
        onMetadataUpdated: (() -> Unit)? = null,
    ) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            onRequestMicPermission()
            return
        }

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_trackid_inline, null)
        val listeningGroup = view.findViewById<View>(R.id.trackid_listening_group)
        val soundBars = view.findViewById<TrackIdSoundBarsView>(R.id.trackid_sound_bars)
        val statusText = view.findViewById<TextView>(R.id.trackid_status_text)
        val detailText = view.findViewById<TextView>(R.id.trackid_detail_text)
        val resultGroup = view.findViewById<View>(R.id.trackid_result_group)
        val resultArt = view.findViewById<ImageView>(R.id.trackid_result_art)
        val resultTitle = view.findViewById<TextView>(R.id.trackid_result_title)
        val resultArtist = view.findViewById<TextView>(R.id.trackid_result_artist)
        val resultAlbum = view.findViewById<TextView>(R.id.trackid_result_album)
        val retryBtn = view.findViewById<TextView>(R.id.trackid_retry_btn)
        val cancelBtn = view.findViewById<TextView>(R.id.trackid_cancel_btn)
        val confirmBtn = view.findViewById<TextView>(R.id.trackid_confirm_btn)

        resultArt.clipToOutline = true
        soundBars.startAnimating()

        lateinit var overlay: OverlayHandle

        val engineListener = object : WalkmanTrackIdEngine.Listener {
            override fun onListening() {
                if (!overlay.isShowing) return
                listeningGroup.visibility = View.VISIBLE
                resultGroup.visibility = View.GONE
                soundBars.visibility = View.VISIBLE
                soundBars.setSearchingMode(false)
                soundBars.startAnimating()
                retryBtn.visibility = View.GONE
                confirmBtn.visibility = View.GONE
                statusText.text = "TrackID™ is listening…"
                detailText.text = "Keep music playing on Walkman…"
            }

            override fun onDecibelLevel(dB: Float) {
                if (overlay.isShowing) {
                    soundBars.updateVolume(dB)
                }
            }

            override fun onSearching() {
                if (!overlay.isShowing) return
                soundBars.visibility = View.VISIBLE
                soundBars.setSearchingMode(true)
                statusText.text = "Identifying track…"
                detailText.text = "Matching audio fingerprint"
            }

            override fun onMatch(match: TrackIdMatch) {
                if (!overlay.isShowing) return
                soundBars.stopAnimating()
                listeningGroup.visibility = View.GONE
                resultGroup.visibility = View.VISIBLE
                retryBtn.visibility = View.GONE
                confirmBtn.visibility = View.VISIBLE
                resultTitle.text = match.title
                resultArtist.text = match.artist.ifBlank { "Unknown Artist" }
                resultAlbum.text = match.album.ifBlank { "Single" }
                resultArt.load(match.artworkUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_walkman_launcher)
                    error(R.drawable.ic_walkman_launcher)
                }
                confirmBtn.setOnClickListener {
                    overlay.dismiss()
                    applyExternalTrackIdResult(
                        context = context,
                        track = track,
                        title = match.title,
                        artist = match.artist,
                        album = match.album,
                        artworkUrl = match.artworkUrl,
                        onMetadataUpdated = onMetadataUpdated,
                    )
                }
            }

            override fun onFailure(failure: TrackIdFailure) {
                if (!overlay.isShowing) return
                soundBars.stopAnimating()
                soundBars.visibility = View.GONE
                retryBtn.visibility = View.VISIBLE
                statusText.text = when (failure) {
                    TrackIdFailure.QUIET_AUDIO -> "Music is too quiet"
                    TrackIdFailure.NO_MATCH -> "No match found"
                    TrackIdFailure.NETWORK -> "Connection failed"
                    TrackIdFailure.MICROPHONE -> "Microphone unavailable"
                    TrackIdFailure.ERROR -> "Identification failed"
                }
                detailText.text = "Tap Retry to listen again"
            }
        }

        overlay = showGlassOverlay(context, view) {
            soundBars.stopAnimating()
            WalkmanTrackIdEngine.cancel()
        }

        cancelBtn.setOnClickListener { overlay.dismiss() }
        retryBtn.setOnClickListener {
            soundBars.reset()
            soundBars.visibility = View.VISIBLE
            soundBars.startAnimating()
            retryBtn.visibility = View.GONE
            statusText.text = "TrackID™ is listening…"
            detailText.text = "Keep music playing on Walkman…"
            WalkmanTrackIdEngine.start(engineListener)
        }

        WalkmanTrackIdEngine.start(engineListener)
    }

    fun showTrackIdConfirmationOverlay(
        context: Context,
        track: Track,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String?,
        onMetadataUpdated: (() -> Unit)? = null,
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_trackid_inline, null)
        view.findViewById<View>(R.id.trackid_listening_group).visibility = View.GONE
        view.findViewById<View>(R.id.trackid_result_group).visibility = View.VISIBLE
        val confirmBtn = view.findViewById<TextView>(R.id.trackid_confirm_btn).apply {
            visibility = View.VISIBLE
        }
        val cancelBtn = view.findViewById<TextView>(R.id.trackid_cancel_btn)
        val resultArt = view.findViewById<ImageView>(R.id.trackid_result_art).apply {
            clipToOutline = true
        }
        view.findViewById<TextView>(R.id.trackid_result_title).text = title
        view.findViewById<TextView>(R.id.trackid_result_artist).text = artist.ifBlank { "Unknown Artist" }
        view.findViewById<TextView>(R.id.trackid_result_album).text = album.ifBlank { "Single" }
        resultArt.load(artworkUrl) {
            crossfade(true)
            placeholder(R.drawable.ic_walkman_launcher)
            error(R.drawable.ic_walkman_launcher)
        }

        val overlay = showGlassOverlay(context, view)
        cancelBtn.setOnClickListener { overlay.dismiss() }
        confirmBtn.setOnClickListener {
            overlay.dismiss()
            applyExternalTrackIdResult(
                context = context,
                track = track,
                title = title,
                artist = artist,
                album = album,
                artworkUrl = artworkUrl,
                onMetadataUpdated = onMetadataUpdated,
            )
        }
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
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_xperia_text_overlay, null)
        val badge = view.findViewById<TextView>(R.id.overlay_badge)
        val title = view.findViewById<TextView>(R.id.overlay_title)
        val body = view.findViewById<TextView>(R.id.overlay_body)
        val actionBtn = view.findViewById<TextView>(R.id.overlay_action_btn)
        val closeBtn = view.findViewById<TextView>(R.id.overlay_close_btn)

        badge.text = "LYRICID™"
        title.text = track.title
        body.text = "Searching for lyrics…"
        actionBtn.text = "Search on Google"

        val overlay = showGlassOverlay(context, view) { scope.cancel() }
        actionBtn.setOnClickListener {
            overlay.dismiss()
            openGoogleLyricsSearch(context, track)
        }
        closeBtn.setOnClickListener { overlay.dismiss() }

        scope.launch {
            val result = WalkmanExtensionsRepository.fetchLyrics(
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationMs = track.durationMs,
            )
            if (!overlay.isShowing) return@launch
            if (result == null) {
                body.text = "No lyrics found for \"${track.title}\" by ${track.artist}.\n\nTap \"Search on Google\" to search the web."
            } else {
                val cleanText = result.plainLyrics ?: result.syncedLyrics
                    ?.replace(Regex("\\[\\d{2}:\\d{2}(?:\\.\\d{2,3})?]\\s*"), "")
                    .orEmpty()
                body.text = "$cleanText\n\n— Source: ${result.sourceName}"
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

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_xperia_text_overlay, null)
        val badge = view.findViewById<TextView>(R.id.overlay_badge)
        val title = view.findViewById<TextView>(R.id.overlay_title)
        val body = view.findViewById<TextView>(R.id.overlay_body)
        val actionBtn = view.findViewById<TextView>(R.id.overlay_action_btn)
        val closeBtn = view.findViewById<TextView>(R.id.overlay_close_btn)

        badge.text = "ARTISTBIO™ · WIKIPEDIA"
        title.text = artist
        body.text = "Loading artist info from Wikipedia…"
        actionBtn.text = "Open Wikipedia"

        val overlay = showGlassOverlay(context, view) { scope.cancel() }
        actionBtn.setOnClickListener {
            overlay.dismiss()
            openBrowserUrl(context, resolvedUrl)
        }
        closeBtn.setOnClickListener { overlay.dismiss() }

        scope.launch {
            val summary = WalkmanExtensionsRepository.fetchArtistSummary(artist)
            if (!overlay.isShowing) return@launch
            if (summary == null) {
                body.text = "No Wikipedia summary found for \"$artist\".\n\nTap \"Open Wikipedia\" to view on Wikipedia."
            } else {
                resolvedUrl = summary.pageUrl
                val subtitle = summary.description?.let { "$it\n\n" }.orEmpty()
                title.text = summary.title
                body.text = "$subtitle${summary.extract}"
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
        val cancelBtn = view.findViewById<TextView>(R.id.info_cancel_btn)

        titleEdit.setText(track.title)
        artistEdit.setText(
            if (WalkmanExtensionsRepository.isPlaceholderArtist(track.artist)) "" else track.artist
        )

        var overlay: OverlayHandle? = null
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
                overlay?.dismiss()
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

        overlay = showGlassOverlay(context, view) { scope.cancel() }
        cancelBtn.setOnClickListener { overlay.dismiss() }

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
