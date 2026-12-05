package com.sonyericsson.music

import android.app.Application
import com.sonyericsson.music.data.WalkmanPreferences
import com.sonyericsson.music.nearby.NearbyPlayingManager
import com.sonyericsson.music.playback.PlaybackController
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper

class WalkmanApp : Application() {
    lateinit var preferences: WalkmanPreferences
        private set

    lateinit var playbackController: PlaybackController
        private set

    lateinit var nearbyManager: NearbyPlayingManager
        private set

    override fun onCreate() {
        super.onCreate()
        SquareGawArtworkHelper.init(this)
        preferences = WalkmanPreferences(this)
        playbackController = PlaybackController(this)
        nearbyManager = NearbyPlayingManager(this, playbackController)
        playbackController.nearbyDelegate = object : PlaybackController.NearbyDelegate {
            override fun isCasting(): Boolean = nearbyManager.isControllerCasting
            override fun onCastPlayQueue(tracks: List<com.sonyericsson.music.model.Track>, startIndex: Int) {
                nearbyManager.castPlayQueue(tracks, startIndex)
            }
            override fun onCastControl(action: String, positionMs: Long) {
                nearbyManager.castControl(action, positionMs)
            }
        }
    }
}
