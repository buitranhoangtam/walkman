package com.sonyericsson.music.ui.chrome

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import coil.load
import coil.transform.CircleCropTransformation
import com.sonyericsson.music.R
import com.sonyericsson.music.databinding.ViewWalkmanFloatingChromeBinding
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.RepeatMode
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper
import com.sonyericsson.ui.XperiaChrome

enum class ChromeMode {
    MINI_PLAYER,
    NOW_PLAYING,
    SEARCH,
}

class WalkmanFloatingChromeController(
    private val binding: ViewWalkmanFloatingChromeBinding,
    private val backdropSource: View,
    private val onHamburgerOrBackClick: () -> Unit,
    private val onMiniPlayerClick: () -> Unit,
    private val onPlayPauseClick: () -> Unit,
    private val onNextClick: () -> Unit,
    private val onPrevClick: () -> Unit,
    private val onShuffleClick: () -> Unit,
    private val onRepeatClick: () -> Unit,
    private val onSearchQueryChanged: (String) -> Unit,
    private val onSearchStateChanged: (Boolean) -> Unit,
) {
    var currentMode: ChromeMode = ChromeMode.MINI_PLAYER
        private set

    val isSearchExpanded: Boolean
        get() = currentMode == ChromeMode.SEARCH

    var isBackMode: Boolean = false
        private set

    private var lastIsPlaying: Boolean? = null
    @ColorInt
    private var nowPlayingAccentColor: Int? = null
    private var unifiedCardMode: Boolean = false
    private val animHandler = Handler(Looper.getMainLooper())
    private var morphRunnable: Runnable? = null

    private val playPauseFrames = intArrayOf(
        R.drawable.play_pause_00001, R.drawable.play_pause_00002, R.drawable.play_pause_00003,
        R.drawable.play_pause_00004, R.drawable.play_pause_00005, R.drawable.play_pause_00006,
        R.drawable.play_pause_00007, R.drawable.play_pause_00008, R.drawable.play_pause_00009,
        R.drawable.play_pause_00010, R.drawable.play_pause_00011, R.drawable.play_pause_00012,
        R.drawable.play_pause_00013, R.drawable.play_pause_00014, R.drawable.play_pause_00015,
        R.drawable.play_pause_00016, R.drawable.play_pause_00017, R.drawable.play_pause_00018,
        R.drawable.play_pause_00019,
    )

    private val miniPlayPauseFrames = intArrayOf(
        R.drawable.mini_play_pause_00001, R.drawable.mini_play_pause_00002, R.drawable.mini_play_pause_00003,
        R.drawable.mini_play_pause_00004, R.drawable.mini_play_pause_00005, R.drawable.mini_play_pause_00006,
        R.drawable.mini_play_pause_00007, R.drawable.mini_play_pause_00008, R.drawable.mini_play_pause_00009,
        R.drawable.mini_play_pause_00010, R.drawable.mini_play_pause_00011, R.drawable.mini_play_pause_00012,
        R.drawable.mini_play_pause_00013, R.drawable.mini_play_pause_00014, R.drawable.mini_play_pause_00015,
        R.drawable.mini_play_pause_00016, R.drawable.mini_play_pause_00017, R.drawable.mini_play_pause_00018,
        R.drawable.mini_play_pause_00019,
    )

    init {
        setupGlassChrome()
        setupListeners()
    }

    private fun setupGlassChrome() {
        XperiaChrome.initializeHamburger(binding.leftCircleGlass)
        XperiaChrome.initializeGlass(binding.centerPillGlass, binding.rightCircleGlass)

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

        binding.leftCircleShadow.alpha = 1f
        binding.centerPillShadow.alpha = 1f
        binding.rightCircleShadow.alpha = 1f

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
        binding.leftCircleGlass.setOnClickListener { onHamburgerOrBackClick() }
        binding.miniPlayerContent.setOnClickListener { onMiniPlayerClick() }
        binding.miniPlayerPlayPause.setOnClickListener { onPlayPauseClick() }
        binding.rightCircleGlass.setOnClickListener { setMode(ChromeMode.SEARCH) }
        binding.searchPillClose.setOnClickListener { setMode(ChromeMode.MINI_PLAYER) }

        // 5-button Player Pill listeners
        binding.pillPlayerShuffle.setOnClickListener { onShuffleClick() }
        binding.pillPlayerPrev.setOnClickListener { onPrevClick() }
        binding.pillPlayerPlayPause.setOnClickListener { onPlayPauseClick() }
        binding.pillPlayerNext.setOnClickListener { onNextClick() }
        binding.pillPlayerRepeat.setOnClickListener { onRepeatClick() }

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
        setMode(if (expanded) ChromeMode.SEARCH else ChromeMode.MINI_PLAYER)
    }

    fun updateDragToMiniProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0.01f) {
            binding.playerPillContent.alpha = 1f
            binding.miniPlayerContent.alpha = 1f
            if (currentMode != ChromeMode.NOW_PLAYING) {
                setMode(ChromeMode.NOW_PLAYING)
            }
            return
        }
        if (p < 0.38f) {
            if (currentMode != ChromeMode.NOW_PLAYING) {
                setMode(ChromeMode.NOW_PLAYING)
            }
            binding.playerPillContent.alpha = (1f - p / 0.38f).coerceIn(0f, 1f)
        } else {
            if (currentMode != ChromeMode.MINI_PLAYER) {
                setMode(ChromeMode.MINI_PLAYER)
            }
            binding.playerPillContent.alpha = 1f
            binding.miniPlayerContent.alpha = ((p - 0.38f) / 0.62f).coerceIn(0.25f, 1f)
        }
    }

    fun setNowPlayingAccentColor(@ColorInt dominantColor: Int?) {
        nowPlayingAccentColor = dominantColor
        if (currentMode == ChromeMode.NOW_PLAYING) {
            applyNowPlayingGlassStyle()
        }
    }

    fun setUnifiedCardMode(unified: Boolean) {
        if (unifiedCardMode == unified) return
        unifiedCardMode = unified
        if (currentMode == ChromeMode.NOW_PLAYING) {
            applyNowPlayingGlassStyle()
        }
    }

    private fun applyNowPlayingGlassStyle() {
        val baseTint = nowPlayingAccentColor ?: Color.rgb(37, 39, 43)
        if (unifiedCardMode) {
            binding.centerPillGlass.alpha = 0f
            binding.centerPillShadow.alpha = 0f
            return
        }
        binding.centerPillGlass.alpha = 1f
        // Giảm bóng đặc phía dưới để kính giữ được sắc màu ảnh bìa và đồng bộ với Info Card
        binding.leftCircleShadow.alpha = 0.08f
        binding.centerPillShadow.alpha = 0.08f

        val adaptiveTint = ColorUtils.setAlphaComponent(baseTint, 108)
        binding.leftCircleGlass.apply {
            enableAdaptiveTint = true
            glassTint = adaptiveTint
            blurAmount = 0.28f
            enableChromaticDispersion = true
        }
        binding.centerPillGlass.apply {
            enableAdaptiveTint = true
            glassTint = adaptiveTint
            blurAmount = 0.28f
            enableChromaticDispersion = true
        }
    }

    fun setMode(mode: ChromeMode) {
        // Luôn khôi phục alpha để tránh kẹt mờ khi drag-to-miniplayer chưa hoàn tất
        binding.playerPillContent.alpha = 1f
        binding.miniPlayerContent.alpha = 1f
        if (currentMode == mode) return
        val wasSearch = currentMode == ChromeMode.SEARCH
        currentMode = mode

        val transition = AutoTransition().apply { duration = 220L }
        TransitionManager.beginDelayedTransition(binding.floatingChromeRow as ViewGroup, transition)

        val pillParams = binding.centerPillContainer.layoutParams
        pillParams.height = binding.root.resources.getDimensionPixelSize(
            if (mode == ChromeMode.SEARCH) R.dimen.walkman_pill_search_height else R.dimen.walkman_pill_height
        )
        binding.centerPillContainer.layoutParams = pillParams

        binding.leftCircleContainer.visibility = if (mode == ChromeMode.MINI_PLAYER) View.VISIBLE else View.GONE
        binding.rightCircleContainer.visibility = if (mode == ChromeMode.MINI_PLAYER) View.VISIBLE else View.GONE

        binding.miniPlayerContent.visibility = if (mode == ChromeMode.MINI_PLAYER) View.VISIBLE else View.GONE
        binding.playerPillContent.visibility = if (mode == ChromeMode.NOW_PLAYING) View.VISIBLE else View.GONE
        binding.searchPillContent.visibility = if (mode == ChromeMode.SEARCH) View.VISIBLE else View.GONE

        if (mode == ChromeMode.NOW_PLAYING) {
            applyNowPlayingGlassStyle()
        } else {
            binding.centerPillGlass.alpha = 1f
            binding.centerPillShadow.alpha = 1f
            applyDarkXperiaGlassStyle()
        }

        val imm = binding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (mode == ChromeMode.SEARCH) {
            binding.searchPillInput.requestFocus()
            imm.showSoftInput(binding.searchPillInput, InputMethodManager.SHOW_IMPLICIT)
        } else if (wasSearch) {
            binding.searchPillInput.setText("")
            binding.searchPillInput.clearFocus()
            imm.hideSoftInputFromWindow(binding.searchPillInput.windowToken, 0)
        }
        onSearchStateChanged(mode == ChromeMode.SEARCH)
    }

    fun bindPlaybackState(state: PlaybackState) {
        val track = state.currentTrack
        animatePillPlayPauseMorph(state.isPlaying)

        binding.pillPlayerShuffle.setImageResource(
            if (state.shuffleEnabled) R.drawable.music_playview_shuffle_on_selector
            else R.drawable.music_playview_shuffle_off_selector
        )
        binding.pillPlayerShuffle.clearColorFilter()
        binding.pillPlayerShuffle.alpha = if (state.shuffleEnabled) 1f else 0.78f

        binding.pillPlayerRepeat.setImageResource(
            when (state.repeatMode) {
                RepeatMode.ALL -> R.drawable.music_playview_repeat_all_selector
                RepeatMode.ONE -> R.drawable.music_playview_repeat_one_selector
                RepeatMode.OFF -> R.drawable.music_playview_repeat_off_selector
            }
        )
        binding.pillPlayerRepeat.clearColorFilter()
        binding.pillPlayerRepeat.alpha = if (state.repeatMode == RepeatMode.OFF) 0.78f else 1f

        if (track == null) {
            binding.miniPlayerTitle.setText(R.string.no_track_playing)
            binding.miniPlayerSubtitle.setText(R.string.tap_to_play)
            binding.miniPlayerArt.setImageResource(R.drawable.miniplayer_default_album_art)
            binding.miniPlayerProgress.progress = 0f
            return
        }

        binding.miniPlayerTitle.text = track.title
        val sourceLabel = if (track.source == TrackSource.GOOGLE_DRIVE) "Google Drive" else track.album
        binding.miniPlayerSubtitle.text = "${track.artist} • $sourceLabel"
        binding.miniPlayerProgress.progress = state.progressFraction

        val sizePx = (40 * binding.root.resources.displayMetrics.density).toInt().coerceAtLeast(192)
        val gawArt = SquareGawArtworkHelper.generateSquareArtwork(track.title, sizePx)
        val fallback = android.graphics.drawable.BitmapDrawable(binding.root.resources, gawArt)
        if (track.artworkUri != null) {
            binding.miniPlayerArt.load(track.artworkUri) {
                placeholder(fallback)
                error(fallback)
                transformations(CircleCropTransformation())
            }
        } else {
            binding.miniPlayerArt.setImageDrawable(fallback)
        }
    }

    private fun animatePillPlayPauseMorph(isPlaying: Boolean) {
        val prev = lastIsPlaying
        lastIsPlaying = isPlaying
        if (prev == null) {
            binding.pillPlayerPlayPause.setImageResource(
                if (isPlaying) playPauseFrames.last() else playPauseFrames.first()
            )
            binding.miniPlayerPlayPause.setImageResource(
                if (isPlaying) miniPlayPauseFrames.last() else miniPlayPauseFrames.first()
            )
            return
        }
        if (prev == isPlaying) return

        morphRunnable?.let { animHandler.removeCallbacks(it) }
        val indices = if (isPlaying) playPauseFrames.indices else playPauseFrames.indices.reversed()
        val iterator = indices.iterator()
        val runnable = object : Runnable {
            override fun run() {
                if (!iterator.hasNext()) return
                val i = iterator.next()
                binding.pillPlayerPlayPause.setImageResource(playPauseFrames[i])
                binding.miniPlayerPlayPause.setImageResource(miniPlayPauseFrames[i])
                if (iterator.hasNext()) {
                    animHandler.postDelayed(this, 12L)
                }
            }
        }
        morphRunnable = runnable
        animHandler.post(runnable)
    }
}
