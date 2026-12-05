package com.sonyericsson.music.ui.player

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.FragmentEqualizerBinding

class EqualizerFragment : Fragment() {
    private var _binding: FragmentEqualizerBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentEqualizerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as WalkmanApp
        val prefs = app.preferences
        val effects = app.playbackController.getAudioEffects()

        binding.eqClearAudioSwitch.isChecked = prefs.clearAudioEnabled
        updateManualControlsEnabled(!prefs.clearAudioEnabled)

        binding.eqClearAudioSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.clearAudioEnabled = isChecked
            updateManualControlsEnabled(!isChecked)
            app.playbackController.refreshAudioEffects()
        }

        val bandCount = effects?.bandCount?.toInt() ?: 5
        val minMb = effects?.minLevelMb?.toInt() ?: -1500
        val maxMb = effects?.maxLevelMb?.toInt() ?: 1500
        val span = (maxMb - minMb).coerceAtLeast(1)
        val savedBands = prefs.eqBandLevels.toMutableList()
        while (savedBands.size < bandCount) savedBands.add(0)

        binding.eqBandsContainer.removeAllViews()
        for (i in 0 until bandCount) {
            val freqHz = effects?.getBandCenterFreqHz(i) ?: listOf(60, 230, 910, 3600, 14000).getOrElse(i) { 1000 }
            val labelText = if (freqHz >= 1000) "${freqHz / 1000} kHz" else "$freqHz Hz"

            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 8)
            }
            val label = TextView(requireContext()).apply {
                text = labelText
                width = (68 * resources.displayMetrics.density).toInt()
                setTextColor(ContextCompat.getColor(requireContext(), R.color.walkman_text_secondary))
                textSize = 13f
            }
            val seek = SeekBar(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                max = span
                progress = (savedBands[i] - minMb).coerceIn(0, span)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            savedBands[i] = minMb + progress
                            prefs.eqBandLevels = savedBands
                            app.playbackController.refreshAudioEffects()
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            row.addView(label)
            row.addView(seek)
            binding.eqBandsContainer.addView(row)
        }

        binding.eqClearBassSeek.progress = prefs.bassBoostStrength
        binding.eqClearBassSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    prefs.bassBoostStrength = progress
                    app.playbackController.refreshAudioEffects()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.eqVirtualizerSeek.progress = prefs.virtualizerStrength
        binding.eqVirtualizerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    prefs.virtualizerStrength = progress
                    app.playbackController.refreshAudioEffects()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun updateManualControlsEnabled(enabled: Boolean) {
        binding.eqBandsCard.alpha = if (enabled) 1.0f else 0.45f
        binding.eqClearBassSeek.isEnabled = enabled
        binding.eqVirtualizerSeek.isEnabled = enabled
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
