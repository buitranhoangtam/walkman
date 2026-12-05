package com.sonyericsson.music.ui.player

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.FragmentNowPlayingBinding
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.RepeatMode
import com.sonyericsson.music.playback.PlaybackController
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class NowPlayingFragment : Fragment() {
    private var _binding: FragmentNowPlayingBinding? = null
    private val binding get() = _binding!!

    private var isSeeking = false
    private var lastTrackId: Long? = null
    private var lastTrackIndex: Int = -1
    private var lastIsPlaying: Boolean? = null
    private var pendingDirection: Int = 0 // 1 = forward, -1 = back

    private val animHandler = Handler(Looper.getMainLooper())
    private var morphRunnable: Runnable? = null

    var onOpenEqualizer: (() -> Unit)? = null

    private val playPauseFrames = intArrayOf(
        R.drawable.play_pause_00001,
        R.drawable.play_pause_00002,
        R.drawable.play_pause_00003,
        R.drawable.play_pause_00004,
        R.drawable.play_pause_00005,
        R.drawable.play_pause_00006,
        R.drawable.play_pause_00007,
        R.drawable.play_pause_00008,
        R.drawable.play_pause_00009,
        R.drawable.play_pause_00010,
        R.drawable.play_pause_00011,
        R.drawable.play_pause_00012,
        R.drawable.play_pause_00013,
        R.drawable.play_pause_00014,
        R.drawable.play_pause_00015,
        R.drawable.play_pause_00016,
        R.drawable.play_pause_00017,
        R.drawable.play_pause_00018,
        R.drawable.play_pause_00019,
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentNowPlayingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as WalkmanApp
        val controller = app.playbackController

        setupArtworkSwitcher()

        binding.nowPlayingPlayPause.setOnClickListener { controller.togglePlayPause() }
        binding.nowPlayingNext.setOnClickListener {
            pendingDirection = 1
            controller.next()
        }
        binding.nowPlayingPrev.setOnClickListener {
            pendingDirection = -1
            controller.previous()
        }
        binding.nowPlayingShuffle.setOnClickListener { controller.toggleShuffle() }
        binding.nowPlayingRepeat.setOnClickListener { controller.cycleRepeatMode() }
        binding.nowPlayingEqBtn.setOnClickListener { onOpenEqualizer?.invoke() }
        binding.nowPlayingQueueBtn.setOnClickListener {
            PlayQueueBottomSheet().show(childFragmentManager, "play_queue")
        }
        binding.nowPlayingFavoriteBtn.setOnClickListener {
            val trackId = controller.state.value.currentTrack?.id ?: return@setOnClickListener
            val isFav = app.preferences.toggleFavorite(trackId)
            updateFavoriteIcon(isFav)
        }

        setupAlbumFlickGesture(controller)

        binding.nowPlayingSeekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.nowPlayingElapsed.text = formatMs(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeeking = false
                controller.seekTo(seekBar?.progress?.toLong() ?: 0L)
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect(::renderState)
            }
        }
    }

    private fun setupArtworkSwitcher() {
        binding.nowPlayingArtworkSwitcher.setFactory {
            ImageView(requireContext()).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.musicplayer_library_default_album)
            }
        }
    }

    private fun setupAlbumFlickGesture(controller: PlaybackController) {
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                if (abs(dx) > 80f && abs(velocityX) > 220f) {
                    if (dx < 0) {
                        pendingDirection = 1
                        controller.next()
                    } else {
                        pendingDirection = -1
                        controller.previous()
                    }
                    return true
                }
                return false
            }
        })
        binding.nowPlayingFlickContainer.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun animatePlayPauseMorph(isPlaying: Boolean) {
        val prev = lastIsPlaying
        lastIsPlaying = isPlaying
        if (prev == null) {
            binding.nowPlayingPlayPause.setImageResource(
                if (isPlaying) playPauseFrames.last() else playPauseFrames.first()
            )
            return
        }
        if (prev == isPlaying) return

        morphRunnable?.let { animHandler.removeCallbacks(it) }
        val indices = if (isPlaying) playPauseFrames.indices else playPauseFrames.indices.reversed()
        val iterator = indices.iterator()
        val runnable = object : Runnable {
            override fun run() {
                if (_binding == null || !iterator.hasNext()) return
                binding.nowPlayingPlayPause.setImageResource(playPauseFrames[iterator.next()])
                if (iterator.hasNext()) {
                    animHandler.postDelayed(this, 12L)
                }
            }
        }
        morphRunnable = runnable
        animHandler.post(runnable)
    }

    private fun updateFavoriteIcon(isFavorite: Boolean) {
        val cyan = ContextCompat.getColor(requireContext(), R.color.walkman_accent_cyan)
        val muted = ContextCompat.getColor(requireContext(), R.color.walkman_text_secondary)
        binding.nowPlayingFavoriteBtn.setImageResource(
            if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border
        )
        binding.nowPlayingFavoriteBtn.setColorFilter(if (isFavorite) cyan else muted)
    }

    private fun renderState(state: PlaybackState) {
        val app = requireActivity().application as WalkmanApp
        val track = state.currentTrack
        if (track == null) {
            binding.nowPlayingTitle.setText(R.string.no_track_playing)
            binding.nowPlayingArtist.text = ""
            binding.nowPlayingAlbum.text = ""
            (binding.nowPlayingArtworkSwitcher.currentView as? ImageView)
                ?.setImageResource(R.drawable.musicplayer_library_default_album)
            updateFavoriteIcon(false)
            animatePlayPauseMorph(false)
            return
        }

        updateFavoriteIcon(track.id in app.preferences.favoriteTrackIds)
        binding.nowPlayingTitle.text = track.title
        binding.nowPlayingArtist.text = track.artist
        binding.nowPlayingAlbum.text = track.album
        animatePlayPauseMorph(state.isPlaying)

        binding.nowPlayingShuffle.setImageResource(
            if (state.shuffleEnabled) {
                R.drawable.music_playview_shuffle_on_selector
            } else {
                R.drawable.music_playview_shuffle_off_selector
            }
        )

        binding.nowPlayingRepeat.setImageResource(
            when (state.repeatMode) {
                RepeatMode.ALL -> R.drawable.music_playview_repeat_all_selector
                RepeatMode.ONE -> R.drawable.music_playview_repeat_one_selector
                RepeatMode.OFF -> R.drawable.music_playview_repeat_off_selector
            }
        )

        val duration = state.durationMs.toInt().coerceAtLeast(1)
        binding.nowPlayingSeekbar.max = duration
        if (!isSeeking) {
            binding.nowPlayingSeekbar.progress = state.positionMs.toInt().coerceIn(0, duration)
            binding.nowPlayingElapsed.text = formatMs(state.positionMs)
        }
        binding.nowPlayingDuration.text = formatMs(state.durationMs)

        if (state.sleepTimerRemainingMs > 0L) {
            binding.nowPlayingTimerBadge.visibility = View.VISIBLE
            binding.nowPlayingTimerBadge.text = "Sleep: ${formatMs(state.sleepTimerRemainingMs)}"
        } else {
            binding.nowPlayingTimerBadge.visibility = View.GONE
        }

        if (lastTrackId != track.id) {
            val dir = when {
                pendingDirection != 0 -> pendingDirection
                lastTrackIndex >= 0 && state.currentIndex < lastTrackIndex -> -1
                else -> 1
            }
            pendingDirection = 0
            val isFirstLoad = lastTrackId == null
            lastTrackId = track.id
            lastTrackIndex = state.currentIndex

            if (!isFirstLoad) {
                if (dir >= 0) {
                    binding.nowPlayingArtworkSwitcher.inAnimation =
                        AnimationUtils.loadAnimation(requireContext(), R.anim.album_art_forward_in)
                    binding.nowPlayingArtworkSwitcher.outAnimation =
                        AnimationUtils.loadAnimation(requireContext(), R.anim.album_art_forward_out)
                } else {
                    binding.nowPlayingArtworkSwitcher.inAnimation =
                        AnimationUtils.loadAnimation(requireContext(), R.anim.album_art_back_in)
                    binding.nowPlayingArtworkSwitcher.outAnimation =
                        AnimationUtils.loadAnimation(requireContext(), R.anim.album_art_back_out)
                }
            } else {
                binding.nowPlayingArtworkSwitcher.inAnimation = null
                binding.nowPlayingArtworkSwitcher.outAnimation = null
            }

            loadArtworkWithAnimation(track.artworkUri)
        }
    }

    private fun loadArtworkWithAnimation(artworkUri: android.net.Uri?) {
        val ctx = requireContext()
        if (artworkUri == null) {
            binding.nowPlayingArtworkSwitcher.setImageResource(R.drawable.musicplayer_library_default_album)
            val base = ContextCompat.getColor(ctx, R.color.walkman_bg_canvas)
            binding.nowPlayingRoot.setBackgroundColor(base)
            return
        }

        val request = ImageRequest.Builder(ctx)
            .data(artworkUri)
            .allowHardware(false)
            .target(
                onSuccess = { drawable ->
                    if (_binding == null) return@target
                    binding.nowPlayingArtworkSwitcher.setImageDrawable(drawable)
                    val bmp = (drawable as? BitmapDrawable)?.bitmap ?: return@target
                    Palette.from(bmp).generate { palette ->
                        if (_binding == null) return@generate
                        val base = ContextCompat.getColor(ctx, R.color.walkman_bg_canvas)
                        val dominant = palette?.getDarkMutedColor(base)
                            ?: palette?.getDarkVibrantColor(base)
                            ?: base
                        binding.nowPlayingRoot.background = GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(dominant, base),
                        )
                    }
                },
                onError = {
                    if (_binding == null) return@target
                    binding.nowPlayingArtworkSwitcher.setImageResource(R.drawable.musicplayer_library_default_album)
                },
            )
            .build()
        ctx.imageLoader.enqueue(request)
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    override fun onDestroyView() {
        morphRunnable?.let { animHandler.removeCallbacks(it) }
        super.onDestroyView()
        _binding = null
    }
}
