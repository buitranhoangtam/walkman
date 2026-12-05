package com.sonyericsson.music.ui.player

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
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
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.music.playback.PlaybackController
import com.sonyericsson.ui.XperiaAvatarArtworkHelper
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class NowPlayingFragment : Fragment() {
    private var _binding: FragmentNowPlayingBinding? = null
    private val binding get() = _binding!!

    private var isSeeking = false
    private var lastTrackId: Long? = null
    private var lastTrackIndex: Int = -1
    private var pendingDirection: Int = 0 // 1 = forward, -1 = back

    var onOpenEqualizer: (() -> Unit)? = null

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.nowPlayingBlurBg.setRenderEffect(
                RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP)
            )
        }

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

    fun markNextTransitionDirection(direction: Int) {
        pendingDirection = direction
    }

    private fun setupArtworkSwitcher() {
        binding.nowPlayingArtworkSwitcher.setFactory {
            ImageView(requireContext()).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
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

    private fun updateFavoriteIcon(isFavorite: Boolean) {
        val cyan = ContextCompat.getColor(requireContext(), R.color.walkman_accent_cyan)
        val white = ContextCompat.getColor(requireContext(), android.R.color.white)
        binding.nowPlayingFavoriteBtn.setImageResource(
            if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border
        )
        binding.nowPlayingFavoriteBtn.setColorFilter(if (isFavorite) cyan else white)
    }

    private fun renderState(state: PlaybackState) {
        val app = requireActivity().application as WalkmanApp
        val track = state.currentTrack
        if (track == null) {
            binding.nowPlayingTitle.setText(R.string.no_track_playing)
            binding.nowPlayingArtist.text = ""
            binding.nowPlayingAlbum.text = ""
            val fallback = generateSquareGawBitmap("Walkman")
            applyArtworkAndBlurredBackground(fallback)
            updateFavoriteIcon(false)
            return
        }

        updateFavoriteIcon(track.id in app.preferences.favoriteTrackIds)
        binding.nowPlayingTitle.text = track.title
        binding.nowPlayingArtist.text = track.artist
        binding.nowPlayingAlbum.text =
            if (track.source == TrackSource.GOOGLE_DRIVE) "Google Drive" else track.album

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
            binding.nowPlayingTimerBadge.visibility = View.INVISIBLE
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

            loadArtworkOrGaw(track.title, track.artworkUri)
        }
    }

    private fun loadArtworkOrGaw(title: String, artworkUri: android.net.Uri?) {
        val ctx = requireContext()
        val gawFallback = generateSquareGawBitmap(title)
        if (artworkUri == null) {
            applyArtworkAndBlurredBackground(gawFallback)
            return
        }

        val request = ImageRequest.Builder(ctx)
            .data(artworkUri)
            .allowHardware(false)
            .target(
                onSuccess = { drawable ->
                    if (_binding == null) return@target
                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                    if (bmp != null) {
                        applyArtworkAndBlurredBackground(bmp)
                    } else {
                        binding.nowPlayingArtworkSwitcher.setImageDrawable(drawable)
                        binding.nowPlayingBlurBg.setImageDrawable(drawable)
                    }
                },
                onError = {
                    if (_binding == null) return@target
                    applyArtworkAndBlurredBackground(gawFallback)
                },
            )
            .build()
        ctx.imageLoader.enqueue(request)
    }

    private fun generateSquareGawBitmap(label: String): Bitmap {
        val sizePx = (320 * resources.displayMetrics.density).toInt().coerceAtLeast(512)
        return XperiaAvatarArtworkHelper.generateArtwork(label, sizePx)
    }

    private fun applyArtworkAndBlurredBackground(bitmap: Bitmap) {
        if (_binding == null) return
        val drawable = BitmapDrawable(resources, bitmap)
        binding.nowPlayingArtworkSwitcher.setImageDrawable(drawable)
        binding.nowPlayingBlurBg.setImageBitmap(bitmap)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Palette.from(bitmap).generate { palette ->
                if (_binding == null) return@generate
                val base = ContextCompat.getColor(requireContext(), R.color.walkman_bg_canvas)
                val dominant = palette?.getDarkMutedColor(base)
                    ?: palette?.getDarkVibrantColor(base)
                    ?: base
                binding.nowPlayingRoot.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(dominant, base),
                )
            }
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
