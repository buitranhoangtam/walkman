package com.sonyericsson.music.ui.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.FragmentNowPlayingBinding
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.Track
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
    private var lastArtworkKey: String? = null
    private var lastQueueSignature: List<String> = emptyList()
    private var isUserDraggingPager = false
    private var isProgrammaticPageChange = false
    private lateinit var artworkAdapter: ArtworkPagerAdapter
    private var pendingTrackIdTarget: Track? = null
    private var lastStatusBarTop = 0
    private var lastNavBarBottom = 0
    private var appliedArtworkStyle: String? = null
    private var appliedCardStyle: String? = null
    private var lastDominantColor: Int? = null
    private val gawBitmapCache = android.util.LruCache<String, Bitmap>(16)

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val target = pendingTrackIdTarget
        pendingTrackIdTarget = null
        if (granted && target != null && isAdded) {
            WalkmanExtensionsUi.identifyInlineWithTrackId(
                context = requireContext(),
                track = target,
                onRequestMicPermission = {},
            )
        } else if (!granted && isAdded) {
            Toast.makeText(
                requireContext(),
                "Microphone permission is required for TrackID™",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    private var activeVisualizerView: android.opengl.GLSurfaceView? = null
    private var activeVisualizerMode: Int = 0
    private var latestPaletteColors: IntArray = intArrayOf()

    private val trackIdLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val target = pendingTrackIdTarget
        pendingTrackIdTarget = null
        if (result.resultCode == Activity.RESULT_OK && target != null && isAdded) {
            val data = result.data ?: return@registerForActivityResult
            val title = data.getStringExtra("title").orEmpty()
            val artist = data.getStringExtra("artist").orEmpty()
            val album = data.getStringExtra("album").orEmpty()
            val artworkUrl = data.getStringExtra("artworkUrl")
            if (title.isNotBlank()) {
                WalkmanExtensionsUi.showTrackIdConfirmationOverlay(
                    context = requireContext(),
                    track = target,
                    title = title,
                    artist = artist,
                    album = album,
                    artworkUrl = artworkUrl,
                )
            }
        }
    }

    var onOpenEqualizer: (() -> Unit)? = null
    var onOpenVisualizer: (() -> Unit)? = null
    var onStartShrinkDismiss: (() -> Unit)? = null
    var onDragShrinkProgress: ((Float) -> Unit)? = null
    var onArtworkPaletteColor: ((Int) -> Unit)? = null
    var onUnifiedCardModeChanged: ((Boolean) -> Unit)? = null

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

        setupArtworkPager(controller)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.nowPlayingBlurBg.setRenderEffect(
                RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP)
            )
        }

        val baseTopPad = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.nowPlayingTopBar) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            lastStatusBarTop = sysBars.top
            lastNavBarBottom = sysBars.bottom
            v.updatePadding(top = sysBars.top + baseTopPad)
            applyArtworkAndCardStyle(app.preferences.artworkStyle, app.preferences.nowPlayingCardStyle)
            insets
        }
        applyArtworkAndCardStyle(app.preferences.artworkStyle, app.preferences.nowPlayingCardStyle)

        runEnterTransitionFromMiniPlayer()
        applyVisualizerMode(app.preferences.visualizerMode, animate = false)

        binding.nowPlayingVisualizerBtn.setOnClickListener {
            WalkmanExtensionsUi.showVisualizerSelector(
                context = requireContext(),
                currentMode = app.preferences.visualizerMode,
                onSelectMode = { mode ->
                    app.preferences.visualizerMode = mode
                    applyVisualizerMode(mode, animate = true)
                },
            )
        }
        binding.nowPlayingRoot.setOnTouchListener { _, event ->
            val vis = activeVisualizerView
            if (vis != null && activeVisualizerMode != 0) {
                vis.dispatchTouchEvent(event)
            }
            false
        }
        binding.nowPlayingEqBtn.setOnClickListener { onOpenEqualizer?.invoke() }
        binding.nowPlayingInfiniteBtn.setOnClickListener {
            val currentTrack = controller.state.value.currentTrack ?: return@setOnClickListener
            WalkmanExtensionsUi.showExtensionsMenu(
                context = requireContext(),
                track = currentTrack,
                onIdentifyWithTrackId = {
                    if (!controller.state.value.isPlaying) {
                        controller.togglePlayPauseLocalOnly()
                    }
                    WalkmanExtensionsUi.identifyInlineWithTrackId(
                        context = requireContext(),
                        track = currentTrack,
                        onRequestMicPermission = {
                            pendingTrackIdTarget = currentTrack
                            micPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                        },
                    )
                },
            )
        }
        binding.nowPlayingQueueBtn.setOnClickListener {
            PlayQueueBottomSheet().show(childFragmentManager, "play_queue")
        }
        binding.nowPlayingFavoriteBtn.setOnClickListener {
            val trackId = controller.state.value.currentTrack?.id ?: return@setOnClickListener
            val isFav = app.preferences.toggleFavorite(trackId)
            updateFavoriteIcon(isFav)
        }

        setupAlbumFlickAndSwipeDown(controller)

        binding.nowPlayingSeekbar.setOnSeekListener(object : GlassCapsuleSeekBar.OnSeekListener {
            override fun onProgressChanged(seekBar: GlassCapsuleSeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.nowPlayingElapsed.text = formatMs(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: GlassCapsuleSeekBar) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: GlassCapsuleSeekBar) {
                isSeeking = false
                controller.seekTo(seekBar.progress.toLong())
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect(::renderState)
            }
        }
    }

    fun markNextTransitionDirection(direction: Int) {
        // ViewPager2 tự xử lý hướng trượt theo chỉ số bài hát
    }

    fun triggerShrinkDismiss() {
        dismissWithShrinkToMiniPlayer()
    }

    private fun setupArtworkPager(controller: PlaybackController) {
        artworkAdapter = ArtworkPagerAdapter()
        binding.nowPlayingArtworkPager.apply {
            adapter = artworkAdapter
            offscreenPageLimit = 1
            clipChildren = true
            clipToPadding = true
            (getChildAt(0) as? RecyclerView)?.apply {
                clipChildren = true
                clipToPadding = true
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrollStateChanged(state: Int) {
                    when (state) {
                        ViewPager2.SCROLL_STATE_DRAGGING -> isUserDraggingPager = true
                        ViewPager2.SCROLL_STATE_IDLE -> isUserDraggingPager = false
                    }
                }

                override fun onPageSelected(position: Int) {
                    if (!isProgrammaticPageChange && isUserDraggingPager) {
                        val queue = controller.state.value.queue
                        if (position in queue.indices && position != controller.state.value.currentIndex) {
                            controller.skipToQueueIndex(position)
                        }
                    }
                }
            })
        }
    }

    private fun runEnterTransitionFromMiniPlayer() {
        val originX = arguments?.getInt(ARG_ORIGIN_X, -1) ?: -1
        val originY = arguments?.getInt(ARG_ORIGIN_Y, -1) ?: -1
        val originSize = arguments?.getInt(ARG_ORIGIN_SIZE, 0) ?: 0
        if (originX < 0 || originY < 0 || originSize <= 0) return

        binding.nowPlayingBlurBg.alpha = 0f
        binding.nowPlayingScrim.alpha = 0f
        binding.nowPlayingInfoCardHost.alpha = 0f
        binding.nowPlayingTopBar.alpha = 0f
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

            val targetBlurAlpha = if (activeVisualizerMode == 0) 1f else 0f
            binding.nowPlayingBlurBg.animate().alpha(targetBlurAlpha).setDuration(260L).start()
            if (activeVisualizerMode != 0) {
                binding.nowPlayingVisualizerHost.alpha = 0f
                binding.nowPlayingVisualizerHost.animate().alpha(1f).setDuration(260L).start()
            }
            binding.nowPlayingScrim.animate().alpha(1f).setDuration(260L).start()
            binding.nowPlayingInfoCardHost.animate().alpha(1f).setDuration(260L).start()
            binding.nowPlayingTopBar.animate().alpha(1f).setDuration(260L).start()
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
        var downY = 0f
        var downX = 0f
        var isDraggingDown = false
        var isDismissing = false
        var dragTargetCenterX = 0f
        var dragTargetCenterY = 0f
        var dragTargetSize = 1f

        fun captureDragMetrics() {
            val loc = IntArray(2)
            binding.nowPlayingFlickContainer.getLocationInWindow(loc)
            val w = binding.nowPlayingFlickContainer.width.coerceAtLeast(1)
            val h = binding.nowPlayingFlickContainer.height.coerceAtLeast(1)
            dragTargetSize = minOf(w, h).toFloat()
            dragTargetCenterX = loc[0] + w / 2f
            dragTargetCenterY = loc[1] + h / 2f
        }

        fun applyVerticalDrag(clampedY: Float) {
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
            if (activeVisualizerMode == 0) {
                binding.nowPlayingBlurBg.alpha = bgAlpha
            } else {
                binding.nowPlayingVisualizerHost.alpha = bgAlpha
            }
            binding.nowPlayingScrim.alpha = bgAlpha
            binding.nowPlayingInfoCardHost.alpha = bgAlpha
            binding.nowPlayingTopBar.alpha = bgAlpha
            binding.nowPlayingTitle.alpha = bgAlpha
            binding.nowPlayingArtist.alpha = bgAlpha
            binding.nowPlayingAlbum.alpha = bgAlpha
            binding.nowPlayingSeekbar.alpha = bgAlpha
            onDragShrinkProgress?.invoke(progress)
        }

        fun releaseVerticalDrag(movedY: Float) {
            if (movedY > dismissThresholdPx) {
                isDismissing = true
                dismissWithShrinkToMiniPlayer()
            } else {
                onDragShrinkProgress?.invoke(0f)
                binding.nowPlayingFlickContainer.animate()
                    .scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                    .setDuration(180L).start()
                if (activeVisualizerMode == 0) {
                    binding.nowPlayingBlurBg.animate().alpha(1f).setDuration(180L).start()
                } else {
                    binding.nowPlayingVisualizerHost.animate().alpha(1f).setDuration(180L).start()
                }
                binding.nowPlayingScrim.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingInfoCardHost.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingTopBar.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingTitle.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingArtist.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingAlbum.animate().alpha(1f).setDuration(180L).start()
                binding.nowPlayingSeekbar.animate().alpha(1f).setDuration(180L).start()
            }
        }

        binding.nowPlayingFlickContainer.apply {
            canInterceptVerticalDown = { !isDismissing && !isUserDraggingPager }
            onVerticalDragDown = { dy ->
                if (!isDraggingDown) {
                    isDraggingDown = true
                    captureDragMetrics()
                }
                applyVerticalDrag(dy)
            }
            onVerticalDragRelease = { dy ->
                if (isDraggingDown) {
                    isDraggingDown = false
                    releaseVerticalDrag(dy)
                }
            }
        }

        binding.nowPlayingRoot.setOnTouchListener { _, event ->
            if (isDismissing) return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    isDraggingDown = false
                    captureDragMetrics()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!isDraggingDown && dy > touchSlop && dy > abs(dx) * 1.15f) {
                        isDraggingDown = true
                    }
                    if (isDraggingDown) {
                        applyVerticalDrag(dy.coerceAtLeast(0f))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingDown) {
                        isDraggingDown = false
                        releaseVerticalDrag((event.rawY - downY).coerceAtLeast(0f))
                    }
                }
            }
            true
        }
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
        binding.nowPlayingVisualizerHost.animate().alpha(0f).setDuration(200L).start()
        binding.nowPlayingScrim.animate().alpha(0f).setDuration(200L).start()
        binding.nowPlayingInfoCardHost.animate().alpha(0f).setDuration(140L).start()
        binding.nowPlayingTopBar.animate().alpha(0f).setDuration(140L).start()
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

        val queueSig = state.queue.map { "${it.id}|${it.artworkUri}|${it.title}|${it.artist}" }
        if (queueSig != lastQueueSignature) {
            lastQueueSignature = queueSig
            artworkAdapter.submitList(state.queue)
        }

        if (state.currentIndex in state.queue.indices &&
            binding.nowPlayingArtworkPager.currentItem != state.currentIndex &&
            !isUserDraggingPager
        ) {
            val isFirstLoad = lastTrackId == null
            isProgrammaticPageChange = true
            binding.nowPlayingArtworkPager.setCurrentItem(state.currentIndex, !isFirstLoad)
            binding.nowPlayingArtworkPager.post { isProgrammaticPageChange = false }
        }

        val artworkKey = "${track.id}|${track.artworkUri}"
        if (lastTrackId != track.id || lastArtworkKey != artworkKey) {
            val isFirstLoad = lastTrackId == null
            val isTrackChanged = lastTrackId != track.id
            lastTrackId = track.id
            lastArtworkKey = artworkKey

            if (!isFirstLoad && isTrackChanged) {
                listOf(binding.nowPlayingTitle, binding.nowPlayingArtist, binding.nowPlayingAlbum).forEach { tv ->
                    tv.alpha = 0.25f
                    tv.animate().alpha(1f).setDuration(260L).start()
                }
            }

            loadBlurredBackgroundForTrack(track.title, track.artworkUri)
        }
    }

    private fun loadBlurredBackgroundForTrack(title: String, artworkUri: android.net.Uri?) {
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
        gawBitmapCache.get(label)?.let { return it }
        val bmp = SquareGawArtworkHelper.generateSquareArtwork(label, 512)
        gawBitmapCache.put(label, bmp)
        return bmp
    }

    private fun applyArtworkAndBlurredBackground(bitmap: Bitmap) {
        if (_binding == null) return
        binding.nowPlayingBlurBg.setImageBitmap(bitmap)
        binding.nowPlayingArtworkBottomFade.setBlurBitmap(bitmap)

        Palette.from(bitmap).generate { palette ->
            if (_binding == null) return@generate
            val base = ContextCompat.getColor(requireContext(), R.color.walkman_bg_canvas)
            val dominant = palette?.getDarkMutedColor(base)
                ?: palette?.getDarkVibrantColor(base)
                ?: palette?.getMutedColor(base)
                ?: base
            lastDominantColor = dominant
            onArtworkPaletteColor?.invoke(dominant)
            updateCardAndFadeColors()
            val paletteList = listOfNotNull(
                palette?.vibrantSwatch?.rgb,
                palette?.lightVibrantSwatch?.rgb,
                palette?.darkVibrantSwatch?.rgb,
                palette?.mutedSwatch?.rgb,
                dominant,
            ).distinct().toIntArray()
            latestPaletteColors = paletteList
            pushPaletteToActiveVisualizer(paletteList)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                binding.nowPlayingRoot.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(dominant, base),
                )
            }
        }
    }

    private fun pushPaletteToActiveVisualizer(colors: IntArray) {
        if (colors.isEmpty()) return
        when (val vis = activeVisualizerView) {
            is GraffitiVisualizerView -> vis.setPaletteColors(colors)
            is FluidVisualizerView -> vis.setPaletteColors(colors)
        }
    }

    private fun applyVisualizerMode(mode: Int, animate: Boolean) {
        if (_binding == null) return
        val prevMode = activeVisualizerMode
        activeVisualizerMode = mode

        if (mode == 0) {
            val oldVis = activeVisualizerView
            activeVisualizerView = null
            if (animate) {
                binding.nowPlayingBlurBg.animate().alpha(1f).setDuration(350L).start()
                binding.nowPlayingVisualizerHost.animate()
                    .alpha(0f)
                    .setDuration(350L)
                    .withEndAction {
                        oldVis?.onPause()
                        if (_binding != null && activeVisualizerMode == 0) {
                            binding.nowPlayingVisualizerHost.removeAllViews()
                            binding.nowPlayingVisualizerHost.visibility = View.GONE
                        }
                    }
                    .start()
            } else {
                oldVis?.onPause()
                binding.nowPlayingVisualizerHost.removeAllViews()
                binding.nowPlayingVisualizerHost.alpha = 0f
                binding.nowPlayingVisualizerHost.visibility = View.GONE
                binding.nowPlayingBlurBg.alpha = 1f
            }
            return
        }

        if (prevMode != mode || activeVisualizerView == null) {
            activeVisualizerView?.onPause()
            binding.nowPlayingVisualizerHost.removeAllViews()
            val ctx = requireContext()
            val newVis: android.opengl.GLSurfaceView = if (mode == 2) {
                FluidVisualizerView(ctx).also {
                    if (latestPaletteColors.isNotEmpty()) it.setPaletteColors(latestPaletteColors)
                }
            } else {
                GraffitiVisualizerView(ctx).also {
                    if (latestPaletteColors.isNotEmpty()) it.setPaletteColors(latestPaletteColors)
                }
            }
            binding.nowPlayingVisualizerHost.addView(
                newVis,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            activeVisualizerView = newVis
            newVis.onResume()
        }

        binding.nowPlayingVisualizerHost.visibility = View.VISIBLE
        if (animate) {
            binding.nowPlayingVisualizerHost.animate().alpha(1f).setDuration(350L).start()
            binding.nowPlayingBlurBg.animate().alpha(0f).setDuration(350L).start()
        } else {
            binding.nowPlayingVisualizerHost.alpha = 1f
            binding.nowPlayingBlurBg.alpha = 0f
        }
    }

    override fun onResume() {
        super.onResume()
        activeVisualizerView?.onResume()
        val app = requireActivity().application as WalkmanApp
        if (app.preferences.artworkStyle != appliedArtworkStyle ||
            app.preferences.nowPlayingCardStyle != appliedCardStyle
        ) {
            applyArtworkAndCardStyle(app.preferences.artworkStyle, app.preferences.nowPlayingCardStyle)
        }
    }

    private fun applyArtworkAndCardStyle(artworkStyle: String, cardStyle: String) {
        if (_binding == null) return
        appliedArtworkStyle = artworkStyle
        appliedCardStyle = cardStyle
        val isNewArt = artworkStyle == com.sonyericsson.music.data.WalkmanPreferences.ARTWORK_STYLE_NEW
        val isRoundedCard = artworkStyle == com.sonyericsson.music.data.WalkmanPreferences.ARTWORK_STYLE_ROUNDED_CARD
        val density = resources.displayMetrics.density

        binding.nowPlayingFlickContainer.fullBleedMode = isNewArt
        binding.nowPlayingFlickContainer.squareSelfMode = isRoundedCard
        binding.nowPlayingTopScrim.visibility = if (isNewArt) View.VISIBLE else View.GONE
        binding.nowPlayingArtworkBottomFade.visibility = if (isNewArt) View.VISIBLE else View.GONE

        val stage = binding.nowPlayingArtworkStage
        val pager = binding.nowPlayingArtworkPager
        if (isRoundedCard) {
            // Square 1:1 rounded card matching Info Card & Pill glass border (no heavy drop shadow)
            val radiusPx = 24f * density
            pager.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            pager.clipToOutline = true
            pager.foreground = ContextCompat.getDrawable(requireContext(), R.drawable.bg_rounded_artwork_frame)
            stage.clipToOutline = false
            stage.outlineProvider = null
            stage.elevation = 0f
            stage.foreground = null
        } else {
            pager.clipToOutline = false
            pager.outlineProvider = null
            pager.foreground = null
            stage.clipToOutline = false
            stage.outlineProvider = null
            stage.elevation = 0f
            stage.foreground = null
        }

        val stageLp = stage.layoutParams as? android.widget.LinearLayout.LayoutParams
        if (stageLp != null) {
            when {
                isNewArt -> {
                    stageLp.height = 0
                    stageLp.marginStart = 0
                    stageLp.marginEnd = 0
                    stageLp.topMargin = 0
                    stageLp.bottomMargin = 0
                    stageLp.weight = 1.18f
                }
                isRoundedCard -> {
                    val sideMargin = (16 * density).toInt()
                    stageLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    stageLp.marginStart = sideMargin
                    stageLp.marginEnd = sideMargin
                    stageLp.topMargin = lastStatusBarTop + (58 * density).toInt()
                    stageLp.bottomMargin = 0
                    stageLp.weight = 0f
                }
                else -> {
                    val sideMargin = (34 * density).toInt()
                    stageLp.height = 0
                    stageLp.marginStart = sideMargin
                    stageLp.marginEnd = sideMargin
                    stageLp.topMargin = lastStatusBarTop + (64 * density).toInt()
                    stageLp.bottomMargin = (8 * density).toInt()
                    stageLp.weight = 1.0f
                }
            }
            stage.layoutParams = stageLp
        }

        val isUnified = cardStyle == com.sonyericsson.music.data.WalkmanPreferences.CARD_STYLE_UNIFIED
        val isSeparate = cardStyle == com.sonyericsson.music.data.WalkmanPreferences.CARD_STYLE_SEPARATE
        onUnifiedCardModeChanged?.invoke(isUnified)

        val hPad = (18 * density).toInt()
        val topPad = (16 * density).toInt()
        val spacerWeight = if (isRoundedCard) 1f else 0.06f
        when {
            isUnified -> {
                binding.nowPlayingContentColumn.updatePadding(bottom = lastNavBarBottom + (12 * density).toInt())
                binding.nowPlayingInfoCard.updatePadding(
                    left = hPad,
                    top = topPad,
                    right = hPad,
                    bottom = (86 * density).toInt(),
                )
                (binding.nowPlayingTopSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight =
                    if (isRoundedCard) 1f else 0.04f
                (binding.nowPlayingBottomSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = 0f
            }
            isSeparate -> {
                binding.nowPlayingContentColumn.updatePadding(bottom = lastNavBarBottom + (90 * density).toInt())
                binding.nowPlayingInfoCard.updatePadding(
                    left = hPad,
                    top = topPad,
                    right = hPad,
                    bottom = (14 * density).toInt(),
                )
                (binding.nowPlayingTopSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = spacerWeight
                (binding.nowPlayingBottomSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = spacerWeight
            }
            else -> {
                binding.nowPlayingContentColumn.updatePadding(bottom = lastNavBarBottom + (88 * density).toInt())
                binding.nowPlayingInfoCard.updatePadding(
                    left = hPad,
                    top = (6 * density).toInt(),
                    right = hPad,
                    bottom = (6 * density).toInt(),
                )
                (binding.nowPlayingTopSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = spacerWeight
                (binding.nowPlayingBottomSpacer.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = spacerWeight
            }
        }
        binding.nowPlayingTopSpacer.requestLayout()
        binding.nowPlayingBottomSpacer.requestLayout()
        updateCardAndFadeColors()
    }

    private fun updateCardAndFadeColors() {
        if (_binding == null) return
        val density = resources.displayMetrics.density

        val cardStyle = appliedCardStyle ?: com.sonyericsson.music.data.WalkmanPreferences.CARD_STYLE_SEPARATE
        if (cardStyle == com.sonyericsson.music.data.WalkmanPreferences.CARD_STYLE_NONE) {
            binding.nowPlayingInfoCardHost.background = null
        } else {
            val topHighlight = android.graphics.Color.argb(38, 255, 255, 255)
            val bottomGlass = android.graphics.Color.argb(20, 255, 255, 255)
            val cardBg = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topHighlight, bottomGlass),
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * density
                setStroke((1f * density).toInt().coerceAtLeast(1), android.graphics.Color.argb(61, 255, 255, 255))
            }
            binding.nowPlayingInfoCardHost.background = cardBg
        }
    }

    override fun onPause() {
        activeVisualizerView?.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        activeVisualizerView?.onPause()
        activeVisualizerView = null
        super.onDestroyView()
        _binding = null
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private inner class ArtworkPagerAdapter :
        ListAdapter<Track, ArtworkPagerAdapter.Holder>(TRACK_DIFF) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val imageView = ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            return Holder(imageView)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(getItem(position))
        }

        inner class Holder(private val imageView: ImageView) : RecyclerView.ViewHolder(imageView) {
            fun bind(track: Track) {
                val fallback = BitmapDrawable(imageView.resources, generateSquareGawBitmap(track.title))
                if (track.artworkUri != null) {
                    imageView.load(track.artworkUri) {
                        placeholder(fallback)
                        error(fallback)
                    }
                } else {
                    imageView.setImageDrawable(fallback)
                }
            }
        }
    }
}

private val TRACK_DIFF = object : DiffUtil.ItemCallback<Track>() {
    override fun areItemsTheSame(oldItem: Track, newItem: Track) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: Track, newItem: Track) = oldItem == newItem
}
