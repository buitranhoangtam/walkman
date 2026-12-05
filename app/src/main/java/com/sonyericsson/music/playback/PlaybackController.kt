package com.sonyericsson.music.playback

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.sonyericsson.music.data.TimescapeRepository
import com.sonyericsson.music.model.PlaybackState
import com.sonyericsson.music.model.RepeatMode
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PlaybackController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: MediaController? = null
    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var activeQueue: List<Track> = emptyList()
    private var audioEffects: WalkmanAudioEffects? = null

    private var trackedTrack: Track? = null
    private var activeSessionStartMs: Long = 0L
    private var activeSegmentStartMs: Long = 0L
    private var accumulatedListenMs: Long = 0L

    interface NearbyDelegate {
        fun isCasting(): Boolean
        fun onCastPlayQueue(tracks: List<Track>, startIndex: Int)
        fun onCastControl(action: String, positionMs: Long = 0L)
    }

    var nearbyDelegate: NearbyDelegate? = null

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    init {
        connectService()
    }

    fun attachEffects(effects: WalkmanAudioEffects) {
        audioEffects = effects
    }

    fun refreshAudioEffects() {
        audioEffects?.applyFromPreferences()
    }

    fun getAudioEffects(): WalkmanAudioEffects? = audioEffects

    private fun connectService() {
        val token = SessionToken(context, ComponentName(context, WalkmanPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                runCatching {
                    controller = future.get().apply {
                        addListener(playerListener)
                        syncStateFromPlayer()
                    }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val now = System.currentTimeMillis()
            if (isPlaying) {
                if (activeSessionStartMs == 0L) activeSessionStartMs = now
                if (activeSegmentStartMs == 0L) activeSegmentStartMs = now
            } else {
                flushTimescapeSession(resetSession = false)
            }
            syncStateFromPlayer()
            if (isPlaying) startProgressLoop() else stopProgressLoop()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncStateFromPlayer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncStateFromPlayer()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            syncStateFromPlayer()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncStateFromPlayer()
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        if (nearbyDelegate?.isCasting() == true) {
            controller?.pause()
            activeQueue = tracks
            val current = tracks[safeIndex]
            _state.update {
                it.copy(
                    currentTrack = current,
                    queue = tracks,
                    currentIndex = safeIndex,
                    isPlaying = true,
                    positionMs = 0L,
                    durationMs = current.durationMs,
                )
            }
            nearbyDelegate?.onCastPlayQueue(tracks, safeIndex)
            return
        }
        playQueueLocalOnly(tracks, safeIndex)
    }

    fun playQueueLocalOnly(tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        activeQueue = tracks

        val player = controller ?: return
        val mediaItems = tracks.map { it.toMediaItem() }
        player.setMediaItems(mediaItems, safeIndex, 0L)
        player.prepare()
        player.play()
        syncStateFromPlayer()
    }

    fun playNext(track: Track) {
        val player = controller ?: return
        if (activeQueue.isEmpty()) {
            playQueue(listOf(track), 0)
            return
        }
        val insertIndex = (player.currentMediaItemIndex + 1).coerceIn(0, activeQueue.size)
        val mutable = activeQueue.toMutableList()
        mutable.add(insertIndex, track)
        activeQueue = mutable
        player.addMediaItem(insertIndex, track.toMediaItem())
        syncStateFromPlayer()
    }

    fun addToQueue(track: Track) {
        val player = controller ?: return
        if (activeQueue.isEmpty()) {
            playQueue(listOf(track), 0)
            return
        }
        activeQueue = activeQueue + track
        player.addMediaItem(track.toMediaItem())
        syncStateFromPlayer()
    }

    fun skipToQueueIndex(index: Int) {
        if (nearbyDelegate?.isCasting() == true) {
            if (index in activeQueue.indices) {
                val target = activeQueue[index]
                _state.update {
                    it.copy(
                        currentTrack = target,
                        currentIndex = index,
                        isPlaying = true,
                        positionMs = 0L,
                        durationMs = target.durationMs,
                    )
                }
                nearbyDelegate?.onCastPlayQueue(activeQueue, index)
            }
            return
        }
        val player = controller ?: return
        if (index in activeQueue.indices) {
            player.seekTo(index, 0L)
            player.play()
            syncStateFromPlayer()
        }
    }

    private fun Track.toMediaItem(): MediaItem {
        val artUri = artworkUri
        val hasLocalArt = artUri != null && runCatching {
            context.contentResolver.openAssetFileDescriptor(artUri, "r")?.use { true } ?: false
        }.getOrDefault(false)

        val metaBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)

        if (hasLocalArt) {
            metaBuilder.setArtworkUri(artworkUri)
        } else {
            val gawBytes = SquareGawArtworkHelper.generateSquareArtworkJpeg(title, 384)
            metaBuilder.setArtworkData(gawBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }

        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(contentUri)
            .setMediaMetadata(metaBuilder.build())
            .build()
    }

    fun togglePlayPause() {
        if (nearbyDelegate?.isCasting() == true) {
            nearbyDelegate?.onCastControl("toggle")
            _state.update { it.copy(isPlaying = !it.isPlaying) }
            return
        }
        togglePlayPauseLocalOnly()
    }

    fun togglePlayPauseLocalOnly() {
        val player = controller ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun playLocalOnly() {
        controller?.play()
    }

    fun pauseLocalOnly() {
        controller?.pause()
    }

    fun next() {
        if (nearbyDelegate?.isCasting() == true) {
            nearbyDelegate?.onCastControl("next")
            return
        }
        controller?.seekToNextMediaItem()
    }

    fun previous() {
        if (nearbyDelegate?.isCasting() == true) {
            nearbyDelegate?.onCastControl("prev")
            return
        }
        val player = controller ?: return
        if (player.currentPosition > 3000L) {
            player.seekTo(0L)
        } else {
            player.seekToPreviousMediaItem()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        if (nearbyDelegate?.isCasting() == true) {
            nearbyDelegate?.onCastControl("seek", clamped)
            _state.update { it.copy(positionMs = clamped) }
            return
        }
        seekToLocalOnly(clamped)
    }

    fun seekToLocalOnly(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        controller?.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun toggleShuffle() {
        val player = controller ?: return
        player.shuffleModeEnabled = !player.shuffleModeEnabled
    }

    fun cycleRepeatMode() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun updateTrackMetadata(updated: Track) {
        activeQueue = activeQueue.map { if (it.id == updated.id) updated else it }
        if (trackedTrack?.id == updated.id) {
            trackedTrack = updated
        }
        _state.update { current ->
            current.copy(
                currentTrack = if (current.currentTrack?.id == updated.id) updated else current.currentTrack,
                queue = activeQueue,
            )
        }
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingMs = 0L) }
            return
        }
        sleepTimerJob = scope.launch {
            var remaining = minutes * 60_000L
            while (remaining > 0L && isActive) {
                _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                delay(1000L)
                remaining -= 1000L
            }
            _state.update { it.copy(sleepTimerRemainingMs = 0L) }
            controller?.pause()
        }
    }

    private fun flushTimescapeSession(resetSession: Boolean) {
        val now = System.currentTimeMillis()
        if (activeSegmentStartMs > 0L) {
            accumulatedListenMs += (now - activeSegmentStartMs).coerceAtLeast(0L)
            activeSegmentStartMs = if (!resetSession && controller?.isPlaying == true) now else 0L
        }
        val track = trackedTrack
        if (track != null && activeSessionStartMs > 0L && accumulatedListenMs >= 3000L) {
            TimescapeRepository.recordListenSession(
                context = context.applicationContext,
                track = track,
                startedAtMs = activeSessionStartMs,
                durationListenedMs = accumulatedListenMs,
            )
        }
        if (resetSession) {
            trackedTrack = null
            activeSessionStartMs = 0L
            activeSegmentStartMs = 0L
            accumulatedListenMs = 0L
        }
    }

    private fun syncStateFromPlayer() {
        val player = controller ?: return
        val index = player.currentMediaItemIndex
        val current = activeQueue.getOrNull(index)
        if (current?.id != trackedTrack?.id) {
            flushTimescapeSession(resetSession = true)
            if (current != null) {
                val now = System.currentTimeMillis()
                trackedTrack = current
                activeSessionStartMs = now
                activeSegmentStartMs = if (player.isPlaying) now else 0L
                accumulatedListenMs = 0L
            }
        }
        if (current != null && current.id != _state.value.currentTrack?.id) {
            (context.applicationContext as? com.sonyericsson.music.WalkmanApp)
                ?.preferences?.recordRecentlyPlayed(current.id)
        }
        val repeat = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            else -> RepeatMode.OFF
        }
        _state.update {
            it.copy(
                currentTrack = current,
                queue = activeQueue,
                currentIndex = index,
                isPlaying = player.isPlaying,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                durationMs = player.duration.takeIf { d -> d > 0L } ?: (current?.durationMs ?: 0L),
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = repeat,
            )
        }
    }

    private fun startProgressLoop() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive) {
                val player = controller
                if (player != null && player.isPlaying) {
                    _state.update {
                        it.copy(
                            positionMs = player.currentPosition.coerceAtLeast(0L),
                            durationMs = player.duration.takeIf { d -> d > 0L } ?: it.durationMs,
                        )
                    }
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }
}
