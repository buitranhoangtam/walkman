package com.sonyericsson.music

import android.app.Application
import com.sonyericsson.music.data.WalkmanPreferences
import com.sonyericsson.music.playback.PlaybackController
import com.sonyericsson.music.ui.player.SquareGawArtworkHelper

class WalkmanApp : Application() {
    lateinit var preferences: WalkmanPreferences
        private set

    lateinit var playbackController: PlaybackController
        private set

    override fun onCreate() {
        super.onCreate()
        SquareGawArtworkHelper.init(this)
        preferences = WalkmanPreferences(this)
        playbackController = PlaybackController(this)
    }
}
