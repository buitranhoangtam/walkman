package com.sonyericsson.music.ui.player

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import coil.load
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.FragmentNowPlayingBinding
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.RepeatMode
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class NowPlayingFragment : Fragment() {
    private var _binding: FragmentNowPlayingBinding? = null
    private val binding get() = _binding!!
    private var isSeeking = false
    private var lastTrackId: Long? = null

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

        binding.nowPlayingPlayPause.setOnClickListener { controller.togglePlayPause() }
        binding.nowPlayingNext.setOnClickListener { controller.next() }
        binding.nowPlayingPrev.setOnClickListener { controller.previous() }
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

    private fun setupAlbumFlickGesture(controller: com.sonyericsson.music.playback.PlaybackController) {
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                if (abs(dx) > 90f && abs(velocityX) > 250f) {
                    if (dx < 0) controller.next() else controller.previous()
                    return true
                }
                return false
            }
        })
        binding.nowPlayingArtwork.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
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
            binding.nowPlayingArtwork.setImageResource(R.drawable.ic_music_note)
            updateFavoriteIcon(false)
            return
        }

        updateFavoriteIcon(track.id in app.preferences.favoriteTrackIds)

        binding.nowPlayingTitle.text = track.title
        binding.nowPlayingArtist.text = "${track.artist} — ${track.album}"
        binding.nowPlayingPlayPause.setImageResource(
            if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )

        val cyan = ContextCompat.getColor(requireContext(), R.color.walkman_accent_cyan)
        val muted = ContextCompat.getColor(requireContext(), R.color.walkman_text_secondary)
        binding.nowPlayingShuffle.setColorFilter(if (state.shuffleEnabled) cyan else muted)

        binding.nowPlayingRepeat.setImageResource(
            if (state.repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        binding.nowPlayingRepeat.setColorFilter(
            if (state.repeatMode == RepeatMode.OFF) muted else cyan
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
            binding.nowPlayingTimerBadge.visibility = View.INVISIBLE
        }

        if (lastTrackId != track.id) {
            lastTrackId = track.id
            binding.nowPlayingArtwork.load(track.artworkUri) {
                allowHardware(false)
                placeholder(R.drawable.ic_music_note)
                error(R.drawable.ic_music_note)
                listener(onSuccess = { _, result ->
                    val bmp = (result.drawable as? BitmapDrawable)?.bitmap ?: return@listener
                    Palette.from(bmp).generate { palette ->
                        val base = ContextCompat.getColor(requireContext(), R.color.walkman_bg_canvas)
                        val dominant = palette?.getDarkMutedColor(base)
                            ?: palette?.getDarkVibrantColor(base)
                            ?: base
                        binding.nowPlayingRoot.background = GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(dominant, base),
                        )
                    }
                })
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
