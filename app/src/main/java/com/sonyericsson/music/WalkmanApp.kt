package com.sonyericsson.music

import android.app.Application
import com.sonyericsson.music.data.WalkmanPreferences
import com.sonyericsson.music.playback.PlaybackController

class WalkmanApp : Application() {
    lateinit var preferences: WalkmanPreferences
        private set

    lateinit var playbackController: PlaybackController
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = WalkmanPreferences(this)
        playbackController = PlaybackController(this)
    }
}
