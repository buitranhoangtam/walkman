package com.sonyericsson.music.ui

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.databinding.ActivityNearbyPlayingBinding
import com.sonyericsson.music.nearby.NearbyDevice
import com.sonyericsson.music.nearby.NearbyRole
import com.sonyericsson.music.nearby.NearbyState
import kotlinx.coroutines.launch

class NearbyPlayingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNearbyPlayingBinding
    private lateinit var deviceAdapter: NearbyDeviceAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityNearbyPlayingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.nearbyRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(bottom = bars.bottom)
            binding.nearbyTopBar.updatePadding(top = bars.top + (6 * resources.displayMetrics.density).toInt())
            insets
        }

        val app = application as WalkmanApp
        val nearby = app.nearbyManager

        binding.nearbyBackBtn.setOnClickListener { finish() }
        binding.nearbyStopBtn.setOnClickListener { nearby.stopAll() }
        binding.nearbyModeControllerBtn.setOnClickListener { nearby.startAsController() }
        binding.nearbyModeSpeakerBtn.setOnClickListener { nearby.startAsSpeaker() }
        binding.nearbyRefreshBtn.setOnClickListener { nearby.refreshDiscovery() }
        binding.nearbyManualIpBtn.setOnClickListener { showManualIpDialog() }
        binding.nearbyDownloadBtn.setOnClickListener {
            nearby.downloadActiveRemoteTrack { ok, msg ->
                Toast.makeText(this, msg, if (ok) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            }
        }

        deviceAdapter = NearbyDeviceAdapter { device ->
            showPinPromptDialog(device)
        }
        binding.nearbyDevicesList.layoutManager = LinearLayoutManager(this)
        binding.nearbyDevicesList.adapter = deviceAdapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                nearby.state.collect(::renderState)
            }
        }
    }

    private fun renderState(state: NearbyState) {
        binding.nearbyStatusText.text = state.statusText
        binding.nearbyStopBtn.visibility = if (state.role == NearbyRole.IDLE) View.GONE else View.VISIBLE

        when (state.role) {
            NearbyRole.IDLE -> {
                binding.nearbyModeControllerBtn.setBackgroundResource(R.drawable.bg_xperia_sheet_card)
                binding.nearbyModeSpeakerBtn.setBackgroundResource(R.drawable.bg_xperia_sheet_card)
                binding.nearbySpeakerPanel.visibility = View.GONE
                binding.nearbyControllerPanel.visibility = View.GONE
            }
            NearbyRole.SPEAKER -> {
                binding.nearbyModeControllerBtn.setBackgroundResource(R.drawable.bg_xperia_sheet_card)
                binding.nearbyModeSpeakerBtn.setBackgroundResource(R.drawable.bg_xperia_card_active)
                binding.nearbySpeakerPanel.visibility = View.VISIBLE
                binding.nearbyControllerPanel.visibility = View.GONE
                binding.nearbySpeakerPin.text = state.pinCode
                binding.nearbySpeakerPinTimer.visibility = if (state.isPaired) View.GONE else View.VISIBLE
                binding.nearbySpeakerPinTimer.text = "Refreshes in ${state.pinSecondsRemaining}s"
                binding.nearbySpeakerEndpoint.text = if (state.localIp != null) {
                    "Wi-Fi IP: ${state.localIp}:${state.receiverPort}"
                } else {
                    "Connect to a Wi-Fi network"
                }

                val remote = state.activeRemoteTrack
                if (remote != null) {
                    binding.nearbyRemoteTrackCard.visibility = View.VISIBLE
                    binding.nearbyRemoteTitle.text = remote.title
                    binding.nearbyRemoteArtist.text = "${remote.artist} · ${remote.album}"
                    binding.nearbyRemoteArt.load(remote.artworkUrl) {
                        placeholder(R.drawable.ic_walkman_launcher)
                        error(R.drawable.ic_walkman_launcher)
                    }
                    binding.nearbyDownloadBtn.isEnabled = !state.isDownloading
                    binding.nearbyDownloadBtn.text = if (state.isDownloading) {
                        "Downloading… ${state.downloadProgressPct}%"
                    } else {
                        "Download song to this device"
                    }
                } else {
                    binding.nearbyRemoteTrackCard.visibility = View.GONE
                }
            }
            NearbyRole.CONTROLLER -> {
                binding.nearbyModeControllerBtn.setBackgroundResource(R.drawable.bg_xperia_card_active)
                binding.nearbyModeSpeakerBtn.setBackgroundResource(R.drawable.bg_xperia_sheet_card)
                binding.nearbySpeakerPanel.visibility = View.GONE
                binding.nearbyControllerPanel.visibility = View.VISIBLE
                deviceAdapter.submit(state.discoveredDevices)
                binding.nearbyEmptyDevices.visibility =
                    if (state.discoveredDevices.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showPinPromptDialog(device: NearbyDevice) {
        val input = EditText(this).apply {
            hint = "6-digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER
            setPadding(48, 28, 48, 28)
        }
        AlertDialog.Builder(this)
            .setTitle("Pair with ${device.displayName}")
            .setMessage("Enter the 6-digit PIN shown on the Speaker phone:")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val pin = input.text?.toString().orEmpty().trim()
                if (pin.length != 6) {
                    Toast.makeText(this, "Please enter a 6-digit PIN", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                (application as WalkmanApp).nearbyManager.pairWithDevice(device, pin) { ok, msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    if (ok) finish()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showManualIpDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 20, 48, 8)
        }
        val ipEdit = EditText(this).apply {
            hint = "Speaker IP:Port (e.g. 192.168.1.50:45123)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val pinEdit = EditText(this).apply {
            hint = "6-digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        container.addView(ipEdit)
        container.addView(pinEdit)

        AlertDialog.Builder(this)
            .setTitle("Connect by IP")
            .setView(container)
            .setPositiveButton("Connect") { _, _ ->
                val raw = ipEdit.text?.toString().orEmpty().trim()
                val pin = pinEdit.text?.toString().orEmpty().trim()
                val parts = raw.split(":")
                val host = parts.getOrNull(0)?.trim().orEmpty()
                val port = parts.getOrNull(1)?.toIntOrNull() ?: 0
                if (host.isEmpty() || port <= 0 || pin.length != 6) {
                    Toast.makeText(this, "Enter valid IP:Port and 6-digit PIN", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val manual = NearbyDevice(
                    serviceName = "Manual-$host",
                    displayName = host,
                    host = host,
                    port = port,
                )
                (application as WalkmanApp).nearbyManager.pairWithDevice(manual, pin) { ok, msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    if (ok) finish()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private class NearbyDeviceAdapter(
        private val onPairClick: (NearbyDevice) -> Unit,
    ) : RecyclerView.Adapter<NearbyDeviceAdapter.Holder>() {
        private var items: List<NearbyDevice> = emptyList()

        fun submit(newItems: List<NearbyDevice>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_nearby_device, parent, false)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], onPairClick)
        }

        override fun getItemCount(): Int = items.size

        class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val name = itemView.findViewById<TextView>(R.id.nearby_device_name)
            private val addr = itemView.findViewById<TextView>(R.id.nearby_device_addr)
            private val pairBtn = itemView.findViewById<Button>(R.id.nearby_device_pair_btn)

            fun bind(item: NearbyDevice, onPairClick: (NearbyDevice) -> Unit) {
                name.text = item.displayName
                addr.text = "${item.host}:${item.port}"
                pairBtn.setOnClickListener { onPairClick(item) }
                itemView.setOnClickListener { onPairClick(item) }
            }
        }
    }
}
