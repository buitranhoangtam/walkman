package com.sonyericsson.music.playback

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import com.sonyericsson.music.data.WalkmanPreferences

class WalkmanAudioEffects(private val preferences: WalkmanPreferences) {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var currentSessionId: Int = 0

    var bandCount: Short = 5
        private set
    var minLevelMb: Short = -1500
        private set
    var maxLevelMb: Short = 1500
        private set

    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId == 0 || audioSessionId == currentSessionId) return
        release()
        currentSessionId = audioSessionId

        runCatching {
            equalizer = Equalizer(0, audioSessionId).apply {
                bandCount = numberOfBands
                minLevelMb = bandLevelRange[0]
                maxLevelMb = bandLevelRange[1]
            }
            bassBoost = BassBoost(0, audioSessionId)
            virtualizer = Virtualizer(0, audioSessionId)
            applyFromPreferences()
        }
    }

    fun applyFromPreferences() {
        val clearAudio = preferences.clearAudioEnabled
        runCatching {
            equalizer?.let { eq ->
                eq.enabled = true
                if (clearAudio) {
                    // ClearAudio+ curve: warm low-end + crisp presence
                    val curve = listOf(350, 150, 0, 220, 420)
                    for (band in 0 until eq.numberOfBands) {
                        val level = curve.getOrElse(band) { 0 }.toShort()
                            .coerceIn(minLevelMb, maxLevelMb)
                        eq.setBandLevel(band.toShort(), level)
                    }
                } else {
                    val saved = preferences.eqBandLevels
                    if (saved.isNotEmpty()) {
                        for (band in 0 until eq.numberOfBands) {
                            val level = saved.getOrElse(band) { 0 }.toShort()
                                .coerceIn(minLevelMb, maxLevelMb)
                            eq.setBandLevel(band.toShort(), level)
                        }
                    } else if (preferences.eqPresetIndex in 0 until eq.numberOfPresets) {
                        eq.usePreset(preferences.eqPresetIndex.toShort())
                    }
                }
            }

            bassBoost?.let { bb ->
                val strength = if (clearAudio) 450 else preferences.bassBoostStrength
                bb.enabled = strength > 0
                if (bb.strengthSupported && strength > 0) {
                    bb.setStrength(strength.coerceIn(0, 1000).toShort())
                }
            }

            virtualizer?.let { virt ->
                val strength = if (clearAudio) 350 else preferences.virtualizerStrength
                virt.enabled = strength > 0
                if (virt.strengthSupported && strength > 0) {
                    virt.setStrength(strength.coerceIn(0, 1000).toShort())
                }
            }
        }
    }

    fun applyPreset(presetIndex: Int) {
        preferences.eqPresetIndex = presetIndex
        runCatching {
            val eq = equalizer ?: return
            if (presetIndex in 0 until eq.numberOfPresets) {
                eq.usePreset(presetIndex.toShort())
                val levels = (0 until eq.numberOfBands).map { band ->
                    eq.getBandLevel(band.toShort()).toInt()
                }
                preferences.eqBandLevels = levels
            }
        }
    }

    fun getBandCenterFreqHz(bandIndex: Int): Int {
        return runCatching { (equalizer?.getCenterFreq(bandIndex.toShort()) ?: 0) / 1000 }
            .getOrDefault(when (bandIndex) {
                0 -> 60
                1 -> 230
                2 -> 910
                3 -> 3600
                else -> 14000
            })
    }

    fun getPresetNames(): List<String> {
        val eq = equalizer ?: return listOf("Normal", "Pop", "Rock", "Jazz", "Classic", "Bass Boost")
        val count = runCatching { eq.numberOfPresets.toInt() }.getOrDefault(0)
        return if (count > 0) {
            (0 until count).map { eq.getPresetName(it.toShort()) }
        } else {
            listOf("Normal", "Pop", "Rock", "Jazz", "Classic", "Bass Boost")
        }
    }

    fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { virtualizer?.release() }
        equalizer = null
        bassBoost = null
        virtualizer = null
        currentSessionId = 0
    }
}
