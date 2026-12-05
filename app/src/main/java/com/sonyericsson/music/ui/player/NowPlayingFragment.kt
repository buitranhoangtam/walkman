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
    var onStartShrinkDismiss: (() -> Unit)? = null
    var onDragShrinkProgress: ((Float) -> Unit)? = null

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

        runEnterTransitionFromMiniPlayer()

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

    fun triggerShrinkDismiss() {
        dismissWithShrinkToMiniPlayer()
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

    private fun runEnterTransitionFromMiniPlayer() {
        val originX = arguments?.getInt(ARG_ORIGIN_X, -1) ?: -1
        val originY = arguments?.getInt(ARG_ORIGIN_Y, -1) ?: -1
        val originSize = arguments?.getInt(ARG_ORIGIN_SIZE, 0) ?: 0
        if (originX < 0 || originY < 0 || originSize <= 0) return

        binding.nowPlayingBlurBg.alpha = 0f
        binding.nowPlayingScrim.alpha = 0f
        binding.nowPlayingFlickContainer.post {
            if (_binding == null) return@post
            val loc = IntArray(2)
            binding.nowPlayingFlickContainer.getLocationInWindow(loc)
            val targetW = binding.nowPlayingFlickContainer.width.coerceAtLeast(1)
            val targetH = binding.nowPlayingFlickContainer.height.coerceAtLeast(1)
            val targetSize = minOf(targetW, targetH).toFloat()
            val targetCenterX = loc[0] + targetW / 2f
            val targetCenterY = loc[1] + targetH / 2f

            val startScale = (originSize / targetSize).coerceIn(0.08f, 0.5f)
            binding.nowPlayingFlickContainer.scaleX = startScale
            binding.nowPlayingFlickContainer.scaleY = startScale
            binding.nowPlayingFlickContainer.translationX = originX - targetCenterX
            binding.nowPlayingFlickContainer.translationY = originY - targetCenterY

            binding.nowPlayingBlurBg.animate().alpha(1f).setDuration(260L).start()
            binding.nowPlayingScrim.animate().alpha(1f).setDuration(260L).start()
            binding.nowPlayingFlickContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                .start()
        }
    }

    private fun setupAlbumFlickAndSwipeDown(controller: PlaybackController) {
        val density = resources.displayMetrics.density
        val touchSlop = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop
        val dismissThresholdPx = 100f * density
        val flickMinDxPx = 72f * density
        var downX = 0f
        var downY = 0f
        var isDraggingDown = false
        var isDismissing = false
        var dragTargetCenterX = 0f
        var dragTargetCenterY = 0f
        var dragTargetSize = 1f

        val flickDetector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (isDraggingDown || isDismissing) return false
                val dx = e2.x - (e1?.x ?: e2.x)
                val dy = e2.y - (e1?.y ?: e2.y)
                if (abs(dx) > abs(dy) * 1.8f && abs(dx) > flickMinDxPx && abs(velocityX) > 450f) {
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

        fun createTouchHandler(allowHorizontalFlick: Boolean) = View.OnTouchListener { view, event ->
            if (isDismissing) return@OnTouchListener true
            if (allowHorizontalFlick) {
                flickDetector.onTouchEvent(event)
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    isDraggingDown = false
                    val loc = IntArray(2)
                    binding.nowPlayingFlickContainer.getLocationInWindow(loc)
                    val w = binding.nowPlayingFlickContainer.width.coerceAtLeast(1)
                    val h = binding.nowPlayingFlickContainer.height.coerceAtLeast(1)
                    dragTargetSize = minOf(w, h).toFloat()
                    dragTargetCenterX = loc[0] + w / 2f
                    dragTargetCenterY = loc[1] + h / 2f
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!isDraggingDown && dy > touchSlop && dy > abs(dx) * 1.15f) {
                        isDraggingDown = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (isDraggingDown) {
                        val clampedY = dy.coerceAtLeast(0f)
                        val progress = (clampedY / (420f * density)).coerceIn(0f, 1f)
                        val originX = arguments?.getInt(ARG_ORIGIN_X, -1) ?: -1
                        val originY = arguments?.getInt(ARG_ORIGIN_Y, -1) ?: -1
                        val originSize = arguments?.getInt(ARG_ORIGIN_SIZE, 0) ?: 0

                        if (originX >= 0 && originY >= 0 && originSize > 0) {
                            val endScale = (originSize / dragTargetSize).coerceIn(0.08f, 0.5f)
                            val curScale = 1f - (1f - endScale) * progress
                            binding.nowPlayingFlickContainer.scaleX = curScale
                            binding.nowPlayingFlickContainer.scaleY = curScale
                            binding.nowPlayingFlickContainer.translationX = (originX - dragTargetCenterX) * progress
                            binding.nowPlayingFlickContainer.translationY = (originY - dragTargetCenterY) * progress
                        } else {
                            binding.nowPlayingFlickContainer.translationY = clampedY
                            val s = 1f - 0.55f * progress
                            binding.nowPlayingFlickContainer.scaleX = s
                            binding.nowPlayingFlickContainer.scaleY = s
                        }

                        val bgAlpha = (1f - progress * 0.9f).coerceIn(0.05f, 1f)
                        binding.nowPlayingBlurBg.alpha = bgAlpha
                        binding.nowPlayingScrim.alpha = bgAlpha
                        binding.nowPlayingTitle.alpha = bgAlpha
                        binding.nowPlayingArtist.alpha = bgAlpha
                        binding.nowPlayingAlbum.alpha = bgAlpha
                        binding.nowPlayingSeekbar.alpha = bgAlpha
                        onDragShrinkProgress?.invoke(progress)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingDown) {
                        val movedY = (event.rawY - downY).coerceAtLeast(0f)
                        if (movedY > dismissThresholdPx) {
                            isDismissing = true
                            dismissWithShrinkToMiniPlayer()
                        } else {
                            onDragShrinkProgress?.invoke(0f)
                            binding.nowPlayingFlickContainer.animate()
                                .scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                                .setDuration(180L).start()
                            binding.nowPlayingBlurBg.animate().alpha(1f).setDuration(180L).start()
                            binding.nowPlayingScrim.animate().alpha(1f).setDuration(180L).start()
                            binding.nowPlayingTitle.animate().alpha(1f).setDuration(180L).start()
                            binding.nowPlayingArtist.animate().alpha(1f).setDuration(180L).start()
                            binding.nowPlayingAlbum.animate().alpha(1f).setDuration(180L).start()
                            binding.nowPlayingSeekbar.animate().alpha(1f).setDuration(180L).start()
                        }
                        isDraggingDown = false
                    }
                }
            }
            true
        }

        binding.nowPlayingRoot.setOnTouchListener(createTouchHandler(allowHorizontalFlick = false))
        binding.nowPlayingFlickContainer.setOnTouchListener(createTouchHandler(allowHorizontalFlick = true))
    }

    private fun dismissWithShrinkToMiniPlayer() {
        onStartShrinkDismiss?.invoke()

        val originX = arguments?.getInt(ARG_ORIGIN_X, -1) ?: -1
        val originY = arguments?.getInt(ARG_ORIGIN_Y, -1) ?: -1
        val originSize = arguments?.getInt(ARG_ORIGIN_SIZE, 0) ?: 0

        val parentLoc = IntArray(2)
        (binding.nowPlayingFlickContainer.parent as? View)?.getLocationInWindow(parentLoc)
        val w = binding.nowPlayingFlickContainer.width.coerceAtLeast(1)
        val h = binding.nowPlayingFlickContainer.height.coerceAtLeast(1)
        val targetSize = minOf(w, h).toFloat()
        val restCenterX = parentLoc[0] + binding.nowPlayingFlickContainer.left + w / 2f
        val restCenterY = parentLoc[1] + binding.nowPlayingFlickContainer.top + h / 2f

        // Bo tròn dần ảnh bìa khi thu nhỏ về vòng tròn Mini-player
        binding.nowPlayingFlickContainer.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                val side = minOf(view.width, view.height)
                val left = (view.width - side) / 2
                val top = (view.height - side) / 2
                outline.setRoundRect(left, top, left + side, top + side, side / 2f)
            }
        }
        binding.nowPlayingFlickContainer.clipToOutline = true

        binding.nowPlayingBlurBg.animate().alpha(0f).setDuration(200L).start()
        binding.nowPlayingScrim.animate().alpha(0f).setDuration(200L).start()
        binding.nowPlayingTitle.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingArtist.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingAlbum.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingSeekbar.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingElapsed.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingDuration.animate().alpha(0f).setDuration(140L).start()

        val artAnim = binding.nowPlayingFlickContainer.animate()
            .setDuration(230L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.3f))

        if (originX >= 0 && originY >= 0 && originSize > 0) {
            val endScale = (originSize / targetSize).coerceIn(0.08f, 0.5f)
            artAnim.scaleX(endScale)
                .scaleY(endScale)
                .translationX(originX - restCenterX)
                .translationY(originY - restCenterY)
        } else {
            artAnim.scaleX(0.15f)
                .scaleY(0.15f)
                .translationY(binding.nowPlayingRoot.height.toFloat() * 0.45f)
        }

        artAnim.withEndAction {
            if (isAdded && !parentFragmentManager.isStateSaved) {
                parentFragmentManager.popBackStack()
            }
        }.start()
    }

    companion object {
        const val ARG_ORIGIN_X = "arg_origin_x"
        const val ARG_ORIGIN_Y = "arg_origin_y"
        const val ARG_ORIGIN_SIZE = "arg_origin_size"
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
