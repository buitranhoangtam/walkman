package com.sonyericsson.music.nearby

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.music.playback.PlaybackController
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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import kotlin.random.Random

class NearbyPlayingManager(
    private val context: Context,
    private val playbackController: PlaybackController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var mediaHostServer: NearbyMediaHostServer? = null
    private var receiverServer: NearbyReceiverHttpServer? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var pinTimerJob: Job? = null
    private var udpListenerSocket: DatagramSocket? = null
    private var activeDiscoveryJob: Job? = null

    private var pairedPeer: NearbyDevice? = null
    private var pairedToken: String? = null
    private var lastCastTrackId: Long? = null

    private val _state = MutableStateFlow(NearbyState())
    val state: StateFlow<NearbyState> = _state.asStateFlow()

    val isControllerCasting: Boolean
        get() = _state.value.role == NearbyRole.CONTROLLER && _state.value.isPaired && pairedPeer != null

    fun startAsSpeaker() {
        stopAll()
        acquireMulticastLock()
        val pin = String.format("%06d", Random.nextInt(0, 1_000_000))
        val ip = getLocalIpv4Address()

        val server = NearbyReceiverHttpServer(
            expectedPinProvider = { _state.value.pinCode },
            onPaired = { peerName, _ ->
                pinTimerJob?.cancel()
                _state.update {
                    it.copy(
                        isPaired = true,
                        peerName = peerName,
                        statusText = "Connected to $peerName. Waiting for music…",
                    )
                }
            },
            onPlayCommand = { payload ->
                scope.launch { handleIncomingPlay(payload) }
            },
            onControlCommand = { action, pos ->
                scope.launch { handleIncomingControl(action, pos) }
            },
            onDisconnectCommand = {
                _state.update {
                    it.copy(
                        isPaired = false,
                        peerName = null,
                        activeRemoteTrack = null,
                        statusText = "Controller disconnected. Ready with PIN ${_state.value.pinCode}",
                    )
                }
                startPinRotationTimer()
            },
        )
        val port = server.start()
        receiverServer = server
        registerNsdService(port)
        startUdpSpeakerResponder(port)

        _state.value = NearbyState(
            role = NearbyRole.SPEAKER,
            localIp = ip,
            receiverPort = port,
            pinCode = pin,
            pinSecondsRemaining = 60,
            statusText = "Waiting for controller on Wi-Fi…",
        )
        startPinRotationTimer()
    }

    private fun startPinRotationTimer() {
        pinTimerJob?.cancel()
        pinTimerJob = scope.launch {
            while (isActive) {
                val cur = _state.value
                if (cur.role != NearbyRole.SPEAKER || cur.isPaired) break
                delay(1000L)
                val nextSec = cur.pinSecondsRemaining - 1
                if (nextSec <= 0) {
                    val newPin = String.format("%06d", Random.nextInt(0, 1_000_000))
                    _state.update { it.copy(pinCode = newPin, pinSecondsRemaining = 60) }
                } else {
                    _state.update { it.copy(pinSecondsRemaining = nextSec) }
                }
            }
        }
    }

    fun startAsController() {
        stopAll()
        acquireMulticastLock()
        val host = NearbyMediaHostServer(context).apply { start() }
        mediaHostServer = host

        _state.value = NearbyState(
            role = NearbyRole.CONTROLLER,
            localIp = getLocalIpv4Address(),
            isDiscovering = true,
            statusText = "Searching for Walkman speakers on Wi-Fi…",
        )
        startDiscovery()
    }

    fun refreshDiscovery() {
        if (_state.value.role != NearbyRole.CONTROLLER) return
        stopDiscovery()
        _state.update {
            it.copy(
                isDiscovering = true,
                discoveredDevices = emptyList(),
                statusText = "Searching for Walkman speakers on Wi-Fi…",
            )
        }
        startDiscovery()
    }

    fun pairWithDevice(
        device: NearbyDevice,
        pin: String,
        onResult: (Boolean, String) -> Unit,
    ) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val req = JSONObject().apply {
                        put("pin", pin.trim())
                        put("deviceName", Build.MODEL ?: "Walkman")
                    }
                    val resp = postJson("${device.baseUrl}/pair", req.toString(), null)
                    val code = resp.first
                    val body = resp.second
                    if (code in 200..299) {
                        val json = JSONObject(body)
                        val token = json.getString("token")
                        val speakerName = json.optString("device", device.displayName)
                        Result.success(token to speakerName)
                    } else {
                        Result.failure(IllegalStateException("Invalid PIN or connection refused"))
                    }
                }.getOrElse { Result.failure(it) }
            }

            result.onSuccess { (token, speakerName) ->
                pairedPeer = device
                pairedToken = token
                lastCastTrackId = null
                val curPlayback = playbackController.state.value
                _state.update {
                    it.copy(
                        isPaired = true,
                        peerName = speakerName,
                        controllerQueue = curPlayback.queue,
                        controllerIndex = curPlayback.currentIndex,
                        statusText = "Paired with $speakerName. Tap any song to play on it.",
                    )
                }
                if (curPlayback.isPlaying && curPlayback.currentTrack != null && curPlayback.currentIndex in curPlayback.queue.indices) {
                    playbackController.pauseLocalOnly()
                    castPlayQueue(curPlayback.queue, curPlayback.currentIndex)
                }
                onResult(true, "Connected to $speakerName")
            }.onFailure { err ->
                onResult(false, err.message ?: "Pairing failed")
            }
        }
    }

    fun castPlayQueue(tracks: List<Track>, startIndex: Int) {
        val target = tracks.getOrNull(startIndex) ?: return
        _state.update {
            it.copy(
                controllerQueue = tracks,
                controllerIndex = startIndex,
            )
        }
        sendTrackToSpeaker(target)
    }

    fun castControl(action: String, positionMs: Long = 0L) {
        if (action == "toggle" && lastCastTrackId == null) {
            val curPlayback = playbackController.state.value
            if (curPlayback.currentTrack != null && curPlayback.currentIndex in curPlayback.queue.indices) {
                castPlayQueue(curPlayback.queue, curPlayback.currentIndex)
                return
            }
        }
        when (action) {
            "next" -> {
                val q = _state.value.controllerQueue
                val idx = _state.value.controllerIndex
                if (q.isNotEmpty() && idx + 1 in q.indices) {
                    castPlayQueue(q, idx + 1)
                }
                return
            }
            "prev" -> {
                val q = _state.value.controllerQueue
                val idx = _state.value.controllerIndex
                if (q.isNotEmpty() && idx - 1 in q.indices) {
                    castPlayQueue(q, idx - 1)
                }
                return
            }
        }

        val peer = pairedPeer ?: return
        val token = pairedToken ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().apply {
                    put("action", action)
                    put("positionMs", positionMs)
                }
                postJson("${peer.baseUrl}/control", body.toString(), token)
            }
        }
    }

    private fun sendTrackToSpeaker(track: Track) {
        val peer = pairedPeer ?: return
        val token = pairedToken ?: return
        val host = mediaHostServer ?: return
        val localIp = getLocalIpv4Address() ?: return
        val port = host.start()
        host.registerTrack(track)
        lastCastTrackId = track.id

        val base = "http://$localIp:$port"
        val payload = JSONObject().apply {
            put("trackId", track.id)
            put("title", track.title)
            put("artist", track.artist)
            put("album", track.album)
            put("durationMs", track.durationMs)
            put("streamUrl", "$base/stream/${track.id}")
            put("artworkUrl", "$base/art/${track.id}")
            put("downloadUrl", "$base/download/${track.id}")
            put("fileName", host.buildSafeFileName(track))
            put("mimeType", context.contentResolver.getType(track.contentUri) ?: "audio/mpeg")
        }

        scope.launch {
            _state.update { it.copy(statusText = "Playing \"${track.title}\" on ${it.peerName ?: "Speaker"}") }
            withContext(Dispatchers.IO) {
                runCatching {
                    postJson("${peer.baseUrl}/play", payload.toString(), token)
                }
            }
        }
    }

    private fun handleIncomingPlay(payload: NearbyTrackPayload) {
        _state.update {
            it.copy(
                activeRemoteTrack = payload,
                statusText = "Playing: ${payload.title} — ${payload.artist}",
            )
        }
        val remoteTrack = Track(
            id = -kotlin.math.abs(payload.trackId.takeIf { it != 0L } ?: System.currentTimeMillis()),
            title = payload.title,
            artist = payload.artist,
            album = payload.album,
            albumId = -1L,
            durationMs = payload.durationMs,
            contentUri = Uri.parse(payload.streamUrl),
            artworkUri = payload.artworkUrl.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
            folderPath = "Nearby Playing",
            folderName = "Nearby Playing",
            source = TrackSource.LOCAL,
        )
        playbackController.playQueueLocalOnly(listOf(remoteTrack), 0)
    }

    private fun handleIncomingControl(action: String, positionMs: Long) {
        when (action) {
            "toggle" -> playbackController.togglePlayPauseLocalOnly()
            "pause" -> playbackController.pauseLocalOnly()
            "play" -> playbackController.playLocalOnly()
            "seek" -> playbackController.seekToLocalOnly(positionMs)
        }
    }

    fun downloadActiveRemoteTrack(onComplete: (Boolean, String) -> Unit) {
        val payload = _state.value.activeRemoteTrack ?: return
        if (_state.value.isDownloading) return

        _state.update { it.copy(isDownloading = true, downloadProgressPct = 0) }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                downloadTrackToMusicFolder(payload) { pct ->
                    _state.update { it.copy(downloadProgressPct = pct) }
                }
            }
            _state.update { it.copy(isDownloading = false, downloadProgressPct = 0) }
            result.onSuccess { msg ->
                onComplete(true, msg)
            }.onFailure { err ->
                onComplete(false, err.message ?: "Download failed")
            }
        }
    }

    private fun downloadTrackToMusicFolder(
        payload: NearbyTrackPayload,
        onProgress: (Int) -> Unit,
    ): Result<String> = runCatching {
        val conn = (URL(payload.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}")
            }
            val total = conn.contentLengthLong
            val fileName = payload.fileName.ifBlank { "${payload.artist} - ${payload.title}.mp3" }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, payload.mimeType.ifBlank { "audio/mpeg" })
                    put(MediaStore.Audio.Media.TITLE, payload.title)
                    put(MediaStore.Audio.Media.ARTIST, payload.artist)
                    put(MediaStore.Audio.Media.ALBUM, payload.album)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Walkman")
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Failed to create MediaStore entry")

                resolver.openOutputStream(itemUri)?.use { out ->
                    copyWithProgress(conn.inputStream, out, total, onProgress)
                } ?: error("Cannot write to MediaStore")

                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                "Saved to Music/Walkman/$fileName"
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    "Walkman"
                ).apply { mkdirs() }
                val target = File(dir, fileName)
                FileOutputStream(target).use { out ->
                    copyWithProgress(conn.inputStream, out, total, onProgress)
                }
                "Saved to ${target.absolutePath}"
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun copyWithProgress(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        totalBytes: Long,
        onProgress: (Int) -> Unit,
    ) {
        val buf = ByteArray(16 * 1024)
        var copied = 0L
        var lastPct = -1
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            output.write(buf, 0, read)
            copied += read
            if (totalBytes > 0L) {
                val pct = ((copied * 100L) / totalBytes).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }
        }
        output.flush()
    }

    fun stopAll() {
        pinTimerJob?.cancel()
        pinTimerJob = null
        val peer = pairedPeer
        val token = pairedToken
        if (peer != null && token != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { postJson("${peer.baseUrl}/disconnect", "{}", token) }
            }
        }
        pairedPeer = null
        pairedToken = null
        lastCastTrackId = null
        stopDiscovery()
        unregisterNsdService()
        stopUdpSpeakerResponder()
        receiverServer?.stop()
        receiverServer = null
        mediaHostServer?.stop()
        mediaHostServer = null
        releaseMulticastLock()
        _state.value = NearbyState()
    }

    private fun registerNsdService(port: Int) {
        val mgr = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Walkman-${Build.MODEL ?: "Device"}"
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun unregisterNsdService() {
        val mgr = nsdManager ?: return
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { mgr.unregisterService(listener) }
    }

    private fun startDiscovery() {
        val mgr = nsdManager
        if (mgr != null) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType != SERVICE_TYPE) return
                    mgr.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val hostAddr = serviceInfo.host?.hostAddress ?: return
                            addDiscoveredDevice(
                                serviceName = serviceInfo.serviceName,
                                displayName = serviceInfo.serviceName.removePrefix("Walkman-"),
                                host = hostAddr,
                                port = serviceInfo.port,
                            )
                        }
                    })
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    _state.update { cur ->
                        cur.copy(
                            discoveredDevices = cur.discoveredDevices.filterNot { it.serviceName == service.serviceName }
                        )
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            discoveryListener = listener
            runCatching { mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        }

        // Parallel UDP broadcast + fast subnet scan so MIUI/router mDNS blocks never stop discovery
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = scope.launch(Dispatchers.IO) {
            launch { sendUdpDiscoverBroadcast() }
            launch { fastSubnetPingScan() }
        }
    }

    private fun stopDiscovery() {
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = null
        val mgr = nsdManager ?: return
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { mgr.stopServiceDiscovery(listener) }
    }

    private fun addDiscoveredDevice(
        serviceName: String,
        displayName: String,
        host: String,
        port: Int,
    ) {
        if (host == getLocalIpv4Address() && port == receiverServer?.port) return
        val found = NearbyDevice(
            serviceName = serviceName,
            displayName = displayName,
            host = host,
            port = port,
        )
        _state.update { cur ->
            val updated = (cur.discoveredDevices.filterNot {
                it.host == found.host && it.port == found.port
            } + found)
            cur.copy(
                discoveredDevices = updated,
                statusText = "Found ${updated.size} speaker(s) on Wi-Fi — tap to enter 6-digit PIN",
            )
        }
    }

    private fun startUdpSpeakerResponder(receiverPort: Int) {
        stopUdpSpeakerResponder()
        Thread {
            runCatching {
                val sock = DatagramSocket(UDP_DISCOVERY_PORT).apply {
                    broadcast = true
                }
                udpListenerSocket = sock
                val buf = ByteArray(512)
                val replyPayload = "WALKMAN_SPEAKER|${Build.MODEL ?: "Walkman"}|$receiverPort"
                    .toByteArray(StandardCharsets.UTF_8)
                while (!sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                    if (msg == "WALKMAN_DISCOVER") {
                        val reply = DatagramPacket(replyPayload, replyPayload.size, pkt.address, pkt.port)
                        sock.send(reply)
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "WalkmanUdpResponder"
            start()
        }
    }

    private fun stopUdpSpeakerResponder() {
        runCatching { udpListenerSocket?.close() }
        udpListenerSocket = null
    }

    private fun sendUdpDiscoverBroadcast() {
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 1500
                val payload = "WALKMAN_DISCOVER".toByteArray(StandardCharsets.UTF_8)
                val targets = buildList {
                    add(InetAddress.getByName("255.255.255.255"))
                    val local = getLocalIpv4Address()
                    if (local != null) {
                        val prefix = local.substringBeforeLast('.', "")
                        if (prefix.isNotEmpty()) {
                            add(InetAddress.getByName("$prefix.255"))
                        }
                    }
                }
                targets.forEach { addr ->
                    runCatching {
                        sock.send(DatagramPacket(payload, payload.size, addr, UDP_DISCOVERY_PORT))
                    }
                }

                val deadline = System.currentTimeMillis() + 1800L
                val buf = ByteArray(512)
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                    if (msg.startsWith("WALKMAN_SPEAKER|")) {
                        val parts = msg.split("|")
                        val model = parts.getOrNull(1)?.ifBlank { "Walkman" } ?: "Walkman"
                        val port = parts.getOrNull(2)?.toIntOrNull() ?: NearbyReceiverHttpServer.DEFAULT_RECEIVER_PORT
                        val host = pkt.address.hostAddress ?: continue
                        addDiscoveredDevice("Walkman-$model", model, host, port)
                    }
                }
            }
        }
    }

    private fun fastSubnetPingScan() {
        val localIp = getLocalIpv4Address() ?: return
        val prefix = localIp.substringBeforeLast('.', "")
        if (prefix.isEmpty()) return
        val pool = Executors.newFixedThreadPool(32)
        try {
            for (lastOctet in 1..254) {
                val candidate = "$prefix.$lastOctet"
                if (candidate == localIp) continue
                pool.execute {
                    runCatching {
                        val conn = (URL("http://$candidate:${NearbyReceiverHttpServer.DEFAULT_RECEIVER_PORT}/ping")
                            .openConnection() as HttpURLConnection).apply {
                            connectTimeout = 350
                            readTimeout = 350
                        }
                        try {
                            if (conn.responseCode == 200) {
                                val text = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                                val json = JSONObject(text)
                                val name = json.optString("device", candidate)
                                addDiscoveredDevice(
                                    serviceName = "Walkman-$name",
                                    displayName = name,
                                    host = candidate,
                                    port = NearbyReceiverHttpServer.DEFAULT_RECEIVER_PORT,
                                )
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                }
            }
        } finally {
            pool.shutdown()
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("walkman_nearby_lock")?.apply {
                    setReferenceCounted(false)
                }
            }
            multicastLock?.takeIf { !it.isHeld }?.acquire()
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            multicastLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun postJson(urlStr: String, jsonBody: String, token: String?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (!token.isNullOrBlank()) {
                setRequestProperty("X-Walkman-Token", token)
            }
        }
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun getLocalIpv4Address(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (!addr.isLoopbackAddress && addr is Inet4Address) {
                    val host = addr.hostAddress
                    if (!host.isNullOrBlank() && !host.startsWith("127.")) {
                        return host
                    }
                }
            }
        }
        null
    }.getOrNull()

    companion object {
        const val SERVICE_TYPE = "_walkman-nearby._tcp."
        const val UDP_DISCOVERY_PORT = 36319
    }
}
