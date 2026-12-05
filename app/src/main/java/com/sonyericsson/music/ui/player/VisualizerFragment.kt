package com.sonyericsson.music.ui.player

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import com.sonyericsson.music.databinding.FragmentVisualizerBinding
import com.sonyericsson.music.model.Track
import kotlinx.coroutines.launch

/**
 * Màn hình Visualizer hiệu ứng Tạt sơn (Graffiti) toàn màn hình cho Walkman.
 */
class VisualizerFragment : Fragment() {
    private var _binding: FragmentVisualizerBinding? = null
    private val binding get() = _binding!!
    private var lastTrackId: Long? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentVisualizerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val baseTopPad = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.visualizerOverlay) { v, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.updatePadding(top = topInset + baseTopPad)
            insets
        }

        binding.visualizerSplashBtn.setOnClickListener {
            binding.visualizerGlView.triggerManualSplash()
        }
        binding.visualizerClearBtn.setOnClickListener {
            binding.visualizerGlView.clearSplats()
        }

        val controller = (requireActivity().application as WalkmanApp).playbackController
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    val track = state.currentTrack
                    binding.visualizerTrackTitle.text = track?.title ?: getString(R.string.no_track_playing)
                    binding.visualizerTrackArtist.text = track?.artist ?: ""
                    if (track != null && track.id != lastTrackId) {
                        lastTrackId = track.id
                        extractPaletteFromCover(track)
                    }
                }
            }
        }
    }

    private fun extractPaletteFromCover(track: Track) {
        val ctx = context ?: return
        val artworkUri = track.artworkUri
        if (artworkUri == null) {
            applyPaletteFromBitmap(SquareGawArtworkHelper.generateSquareArtwork(track.title, 384))
            return
        }
        val request = ImageRequest.Builder(ctx)
            .data(artworkUri)
            .allowHardware(false)
            .size(160)
            .target(
                onSuccess = { drawable ->
                    if (_binding == null) return@target
                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                        ?: SquareGawArtworkHelper.generateSquareArtwork(track.title, 384)
                    applyPaletteFromBitmap(bmp)
                },
                onError = {
                    if (_binding == null) return@target
                    applyPaletteFromBitmap(SquareGawArtworkHelper.generateSquareArtwork(track.title, 384))
                },
            )
            .build()
        ctx.imageLoader.enqueue(request)
    }

    private fun applyPaletteFromBitmap(bmp: android.graphics.Bitmap) {
        Palette.from(bmp).generate { palette ->
            if (_binding == null || palette == null) return@generate
            val hsv = FloatArray(3)
            val extracted = listOfNotNull(
                palette.vibrantSwatch?.rgb,
                palette.lightVibrantSwatch?.rgb,
                palette.dominantSwatch?.rgb,
                palette.mutedSwatch?.rgb,
                palette.darkVibrantSwatch?.rgb,
            ).filter { color ->
                Color.colorToHSV(color, hsv)
                hsv[1] >= 0.22f && hsv[2] >= 0.25f
            }.distinct().toMutableList()

            if (extracted.size < 3) {
                extracted.addAll(
                    listOf(
                        Color.rgb(255, 59, 107),
                        Color.rgb(0, 212, 255),
                        Color.rgb(255, 196, 0),
                        Color.rgb(165, 85, 255),
                    )
                )
            }
            binding.visualizerGlView.setPaletteColors(extracted.distinct().toIntArray())
        }
    }

    override fun onResume() {
        super.onResume()
        _binding?.visualizerGlView?.onResume()
    }

    override fun onPause() {
        _binding?.visualizerGlView?.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
