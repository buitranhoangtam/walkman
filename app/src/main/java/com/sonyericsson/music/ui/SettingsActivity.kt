package com.sonyericsson.music.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.data.WalkmanPreferences
import com.sonyericsson.music.databinding.ActivitySettingsBinding
import com.sonyericsson.sync.SonySyncActivity

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = sysBars.top, bottom = sysBars.bottom)
            insets
        }

        binding.settingsBackBtn.setOnClickListener { finish() }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_container, WalkmanSettingsFragment())
                .commit()
        }
    }

    class WalkmanSettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = WalkmanPreferences.PREFS_NAME
            setPreferencesFromResource(R.xml.settings_preferences, rootKey)

            val app = requireActivity().application as WalkmanApp

            findPreference<SwitchPreferenceCompat>(WalkmanPreferences.KEY_CLEAR_AUDIO)
                ?.setOnPreferenceChangeListener { _, newValue ->
                    app.preferences.clearAudioEnabled = newValue as Boolean
                    app.playbackController.refreshAudioEffects()
                    true
                }

            findPreference<Preference>("pref_key_sound_enhancements")
                ?.setOnPreferenceClickListener {
                    // Trả về MainActivity hoặc mở trực tiếp cấu hình nhanh
                    showQuickSoundDialog(app)
                    true
                }

            findPreference<Preference>("pref_key_sleep_timer")
                ?.let { pref ->
                    val remaining = app.playbackController.state.value.sleepTimerRemainingMs
                    if (remaining > 0L) {
                        pref.summary = "${(remaining / 60_000L) + 1} min left"
                    }
                    pref.setOnPreferenceClickListener {
                        showSleepTimerDialog(app, pref)
                        true
                    }
                }

            findPreference<Preference>("pref_key_xperia_sync")
                ?.setOnPreferenceClickListener {
                    startActivity(Intent(requireContext(), SonySyncActivity::class.java))
                    true
                }
        }

        private fun showSleepTimerDialog(app: WalkmanApp, pref: Preference) {
            val labels = arrayOf("Off", "15 minutes", "30 minutes", "45 minutes", "60 minutes")
            val minutes = intArrayOf(0, 15, 30, 45, 60)
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.setting_sleep_timer_title)
                .setItems(labels) { _, which ->
                    val min = minutes[which]
                    app.playbackController.startSleepTimer(min)
                    pref.summary = if (min == 0) {
                        getString(R.string.setting_sleep_timer_off)
                    } else {
                        "Set to ${labels[which]}"
                    }
                }
                .show()
        }

        private fun showQuickSoundDialog(app: WalkmanApp) {
            val presets = app.playbackController.getAudioEffects()?.getPresetNames()
                ?: listOf("Normal", "Pop", "Rock", "Jazz", "Classic", "Bass Boost")
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.menu_equalizer_ics)
                .setSingleChoiceItems(presets.toTypedArray(), app.preferences.eqPresetIndex) { dialog, which ->
                    app.preferences.clearAudioEnabled = false
                    app.playbackController.getAudioEffects()?.applyPreset(which)
                        ?: run {
                            app.preferences.eqPresetIndex = which
                            app.preferences.eqBandLevels = emptyList()
                        }
                    app.playbackController.refreshAudioEffects()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
