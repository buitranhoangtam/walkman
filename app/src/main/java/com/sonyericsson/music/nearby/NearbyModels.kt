package com.sonyericsson.music.nearby

import com.sonyericsson.music.model.Track

enum class NearbyRole {
    IDLE,
    CONTROLLER, // Phone A: picks songs and sends playback to Phone B
    SPEAKER,    // Phone B: receives and plays audio, can download track
}

data class NearbyDevice(
    val serviceName: String,
    val displayName: String,
    val host: String,
    val port: Int,
) {
    val baseUrl: String get() = "http://$host:$port"
}

data class NearbyTrackPayload(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val streamUrl: String,
    val artworkUrl: String,
    val downloadUrl: String,
    val fileName: String,
    val mimeType: String,
)

data class NearbyState(
    val role: NearbyRole = NearbyRole.IDLE,
    val localIp: String? = null,
    val receiverPort: Int = 0,
    val pinCode: String = "",
    val pinSecondsRemaining: Int = 60,
    val isDiscovering: Boolean = false,
    val discoveredDevices: List<NearbyDevice> = emptyList(),
    val isPaired: Boolean = false,
    val peerName: String? = null,
    val statusText: String = "Select a mode to start Nearby Playing",
    val activeRemoteTrack: NearbyTrackPayload? = null,
    val controllerQueue: List<Track> = emptyList(),
    val controllerIndex: Int = -1,
    val isDownloading: Boolean = false,
    val downloadProgressPct: Int = 0,
)
