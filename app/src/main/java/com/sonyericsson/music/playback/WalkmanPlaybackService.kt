package com.sonyericsson.music.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.widget.WalkmanWidgetProvider
import com.sonyericsson.sync.SonyAuthManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WalkmanPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var audioEffects: WalkmanAudioEffects
    private lateinit var shakeDetector: ShakeDetector

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                val prefs = (application as WalkmanApp).preferences
                if (prefs.pauseOnUnplug) {
                    player?.pause()
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val app = application as WalkmanApp
        audioEffects = WalkmanAudioEffects(app.preferences)
        app.playbackController.attachEffects(audioEffects)
        shakeDetector = ShakeDetector(this) {
            if (app.preferences.shakeControlEnabled && player?.isPlaying == true) {
                player?.seekToNextMediaItem()
            }
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val httpFactory = DefaultHttpDataSource.Factory()
        val resolvingFactory = ResolvingDataSource.Factory(
            DefaultDataSource.Factory(this, httpFactory)
        ) { dataSpec ->
            if (dataSpec.uri.host?.contains("googleapis.com") == true) {
                val token = fetchDriveTokenBlocking()
                if (!token.isNullOrBlank()) {
                    dataSpec.withAdditionalHeaders(mapOf("Authorization" to "Bearer $token"))
                } else {
                    dataSpec
                }
            } else {
                dataSpec
            }
        }

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolvingFactory))
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                audioEffects.attachToSession(audioSessionId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && app.preferences.shakeControlEnabled) {
                    shakeDetector.start()
                } else {
                    shakeDetector.stop()
                }
                WalkmanWidgetProvider.refreshAll(this@WalkmanPlaybackService)
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                WalkmanWidgetProvider.refreshAll(this@WalkmanPlaybackService)
            }
        })

        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer).build()
        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    private fun fetchDriveTokenBlocking(): String? {
        var token: String? = null
        val latch = CountDownLatch(1)
        SonyAuthManager.getInstance(this).getValidAccessToken(object : SonyAuthManager.TokenCallback {
            override fun onTokenReady(accessToken: String) {
                token = accessToken
                latch.countDown()
            }

            override fun onError(error: String) {
                latch.countDown()
            }
        })
        runCatching { latch.await(5, TimeUnit.SECONDS) }
        return token
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        runCatching { unregisterReceiver(noisyReceiver) }
        shakeDetector.stop()
        audioEffects.release()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        player = null
        super.onDestroy()
    }
}
