package com.sonyericsson.music.ui.chrome

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import coil.load
import coil.transform.CircleCropTransformation
import com.sonyericsson.music.R
import com.sonyericsson.music.databinding.ViewWalkmanFloatingChromeBinding
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.ui.XperiaChrome

class WalkmanFloatingChromeController(
    private val binding: ViewWalkmanFloatingChromeBinding,
    private val backdropSource: View,
    private val onHamburgerOrBackClick: () -> Unit,
    private val onMiniPlayerClick: () -> Unit,
    private val onPlayPauseClick: () -> Unit,
    private val onSearchQueryChanged: (String) -> Unit,
    private val onSearchStateChanged: (Boolean) -> Unit,
) {
    var isSearchExpanded: Boolean = false
        private set

    var isBackMode: Boolean = false
        private set

    init {
        setupGlassChrome()
        setupListeners()
    }

    private fun setupGlassChrome() {
        XperiaChrome.initializeHamburger(binding.leftCircleGlass)
        XperiaChrome.initializeGlass(binding.centerPillGlass, binding.rightCircleGlass)

        // Bo tròn đồng tâm cho ảnh bìa bên trong Mini-player Pill
        binding.miniPlayerArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        binding.miniPlayerArt.clipToOutline = true

        applyDarkXperiaGlassStyle()
    }

    private fun applyDarkXperiaGlassStyle() {
        val surface = ContextCompat.getColor(binding.root.context, R.color.walkman_bg_canvas)
        val pillTint = Color.rgb(37, 39, 43)
        val tealTint = ContextCompat.getColor(binding.root.context, R.color.walkman_accent_teal_pill)

        XperiaChrome.styleFloatingHamburger(
            source = backdropSource,
            hamburger = binding.leftCircleGlass,
            hamburgerShadow = binding.leftCircleShadow,
            surface = surface,
        )

        val pillRadius = binding.root.resources.getDimension(com.sonyericsson.ui.R.dimen.xperia_ui_pill_radius)
        binding.centerPillShadow.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillRadius
            setColor(pillTint)
        }
        binding.centerPillGlass.apply {
            if (this.backdropSource !== this@WalkmanFloatingChromeController.backdropSource) {
                this.backdropSource = this@WalkmanFloatingChromeController.backdropSource
            }
            enableAdaptiveTint = false
            glassTint = ColorUtils.setAlphaComponent(pillTint, 184)
            blurAmount = 0.30f
            enableChromaticDispersion = true
        }

        val circleRadius = binding.root.resources.getDimension(com.sonyericsson.ui.R.dimen.xperia_ui_hamburger_radius)
        binding.rightCircleShadow.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = circleRadius
            setColor(tealTint)
        }
        binding.rightCircleGlass.apply {
            if (this.backdropSource !== this@WalkmanFloatingChromeController.backdropSource) {
                this.backdropSource = this@WalkmanFloatingChromeController.backdropSource
            }
            enableAdaptiveTint = false
            glassTint = ColorUtils.setAlphaComponent(tealTint, 196)
            blurAmount = 0.30f
            enableChromaticDispersion = true
        }
    }

    private fun setupListeners() {
        binding.leftCircleGlass.setOnClickListener {
            onHamburgerOrBackClick()
        }
        binding.miniPlayerContent.setOnClickListener {
            onMiniPlayerClick()
        }
        binding.miniPlayerPlayPause.setOnClickListener {
            onPlayPauseClick()
        }
        binding.rightCircleGlass.setOnClickListener {
            setSearchExpanded(true)
        }
        binding.searchPillClose.setOnClickListener {
            setSearchExpanded(false)
        }
        binding.searchPillInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                onSearchQueryChanged(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    fun setBackMode(backMode: Boolean) {
        if (isBackMode == backMode) return
        isBackMode = backMode
        binding.leftCircleIcon.setImageResource(
            if (backMode) R.drawable.ic_back else com.sonyericsson.ui.R.drawable.ic_xperia_hamburger
        )
    }

    fun setSearchExpanded(expanded: Boolean) {
        if (isSearchExpanded == expanded) return
        isSearchExpanded = expanded

        val transition = AutoTransition().apply { duration = 220L }
        TransitionManager.beginDelayedTransition(binding.floatingChromeRow as ViewGroup, transition)

        val pillParams = binding.centerPillContainer.layoutParams
        pillParams.height = binding.root.resources.getDimensionPixelSize(
            if (expanded) R.dimen.walkman_pill_search_height else R.dimen.walkman_pill_height
        )
        binding.centerPillContainer.layoutParams = pillParams

        binding.leftCircleContainer.visibility = if (expanded) View.GONE else View.VISIBLE
        binding.rightCircleContainer.visibility = if (expanded) View.GONE else View.VISIBLE
        binding.miniPlayerContent.visibility = if (expanded) View.GONE else View.VISIBLE
        binding.searchPillContent.visibility = if (expanded) View.VISIBLE else View.GONE

        val imm = binding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (expanded) {
            binding.searchPillInput.requestFocus()
            imm.showSoftInput(binding.searchPillInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            binding.searchPillInput.setText("")
            binding.searchPillInput.clearFocus()
            imm.hideSoftInputFromWindow(binding.searchPillInput.windowToken, 0)
        }
        onSearchStateChanged(expanded)
    }

    fun bindPlaybackState(state: PlaybackState) {
        val track = state.currentTrack
        if (track == null) {
            binding.miniPlayerTitle.setText(R.string.no_track_playing)
            binding.miniPlayerSubtitle.setText(R.string.tap_to_play)
            binding.miniPlayerArt.setImageResource(R.drawable.miniplayer_default_album_art)
            binding.miniPlayerProgress.progress = 0f
            binding.miniPlayerPlayPause.setImageResource(R.drawable.ic_play)
            return
        }

        binding.miniPlayerTitle.text = track.title
        val sourceLabel = if (track.source == TrackSource.GOOGLE_DRIVE) "Google Drive" else track.album
        binding.miniPlayerSubtitle.text = "${track.artist} • $sourceLabel"
        binding.miniPlayerProgress.progress = state.progressFraction
        binding.miniPlayerPlayPause.setImageResource(
            if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        binding.miniPlayerArt.load(track.artworkUri) {
            placeholder(R.drawable.miniplayer_default_album_art)
            error(R.drawable.miniplayer_default_album_art)
            transformations(CircleCropTransformation())
        }
    }
}
