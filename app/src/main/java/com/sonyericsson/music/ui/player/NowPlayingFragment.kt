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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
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

        val baseTopPad = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.nowPlayingContentColumn) { v, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.updatePadding(top = topInset + baseTopPad)
            insets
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

        setupAlbumFlickAndSwipeDown(controller)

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

    private fun setupAlbumFlickAndSwipeDown(controller: PlaybackController) {
        val touchSlop = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop
        val dismissThresholdPx = 110f * resources.displayMetrics.density
        var downX = 0f
        var downY = 0f
        var isDraggingDown = false
        var isDismissing = false

        val flickDetector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                val dy = e2.y - (e1?.y ?: e2.y)
                if (abs(dx) > abs(dy) && abs(dx) > 80f && abs(velocityX) > 220f) {
                    if (dx < 0) {
                        pendingDirection = 1
                        controller.next()
                    } else {
                        pendingDirection = -1
                        controller.previous()
                    }
                    return true
                }
                if (dy > 110f && abs(dy) > abs(dx) && velocityY > 650f && !isDismissing) {
                    isDismissing = true
                    dismissWithSlideDown()
                    return true
                }
                return false
            }
        })

        val touchHandler = View.OnTouchListener { view, event ->
            if (isDismissing) return@OnTouchListener true
            flickDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    isDraggingDown = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!isDraggingDown && dy > touchSlop && dy > abs(dx) * 1.2f) {
                        isDraggingDown = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (isDraggingDown) {
                        val clampedY = dy.coerceAtLeast(0f)
                        binding.nowPlayingRoot.translationY = clampedY
                        binding.nowPlayingRoot.alpha = (1f - (clampedY / 1200f)).coerceIn(0.45f, 1f)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingDown) {
                        val currentY = binding.nowPlayingRoot.translationY
                        if (currentY > dismissThresholdPx) {
                            isDismissing = true
                            dismissWithSlideDown()
                        } else {
                            binding.nowPlayingRoot.animate()
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(180L)
                                .start()
                        }
                        isDraggingDown = false
                    }
                }
            }
            true
        }

        binding.nowPlayingRoot.setOnTouchListener(touchHandler)
        binding.nowPlayingFlickContainer.setOnTouchListener(touchHandler)
    }

    private fun dismissWithSlideDown() {
        val h = binding.nowPlayingRoot.height.takeIf { it > 0 }?.toFloat() ?: 1800f
        binding.nowPlayingRoot.animate()
            .translationY(h)
            .alpha(0.3f)
            .setDuration(200L)
            .withEndAction {
                if (isAdded && !parentFragmentManager.isStateSaved) {
                    parentFragmentManager.popBackStack()
                }
            }
            .start()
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
        return SquareGawArtworkHelper.generateSquareArtwork(label, sizePx)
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
