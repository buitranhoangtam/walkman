package com.sonyericsson.music.nearby

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.sonyericsson.music.model.Track
import com.sonyericsson.sync.SonyAuthManager
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lightweight HTTP Range server running on Phone A (Controller) so Phone B (Speaker)
 * can stream audio with seeking support, load artwork, and download the original file.
 */
class NearbyMediaHostServer(private val context: Context) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val tracksById = ConcurrentHashMap<Long, Track>()

    @Volatile
    var port: Int = 0
        private set

    fun start(): Int {
        if (serverSocket != null && port > 0) return port
        val socket = ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"))
        serverSocket = socket
        port = socket.localPort
        acceptThread = Thread {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }.apply {
            isDaemon = true
            name = "WalkmanNearbyMediaHost"
            start()
        }
        return port
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
        tracksById.clear()
    }

    fun registerTrack(track: Track) {
        tracksById[track.id] = track
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            when {
                path.startsWith("/stream/") -> {
                    val id = path.removePrefix("/stream/").toLongOrNull()
                    val track = id?.let { tracksById[it] }
                    if (track == null) {
                        writeSimpleResponse(output, 404, "Not Found", "text/plain", "Track not found")
                    } else {
                        serveAudio(output, track, headers["range"], method == "HEAD", asDownload = false)
                    }
                }
                path.startsWith("/download/") -> {
                    val id = path.removePrefix("/download/").toLongOrNull()
                    val track = id?.let { tracksById[it] }
                    if (track == null) {
                        writeSimpleResponse(output, 404, "Not Found", "text/plain", "Track not found")
                    } else {
                        serveAudio(output, track, headers["range"], method == "HEAD", asDownload = true)
                    }
                }
                path.startsWith("/art/") -> {
                    val id = path.removePrefix("/art/").toLongOrNull()
                    val track = id?.let { tracksById[it] }
                    serveArtwork(output, track)
                }
                else -> writeSimpleResponse(output, 404, "Not Found", "text/plain", "Not Found")
            }
        }
    }

    private fun serveAudio(
        output: OutputStream,
        track: Track,
        rangeHeader: String?,
        headOnly: Boolean,
        asDownload: Boolean,
    ) {
        val scheme = track.contentUri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") {
            serveRemoteHttpAudio(output, track, rangeHeader, headOnly, asDownload)
            return
        }
        val resolver = context.contentResolver
        val mime = resolver.getType(track.contentUri) ?: "audio/mpeg"
        val totalSize = queryUriSize(track.contentUri)

        var start = 0L
        var end = if (totalSize > 0L) totalSize - 1L else -1L
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=") && totalSize > 0L) {
            val spec = rangeHeader.removePrefix("bytes=").trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startStr = spec.substring(0, dash).trim()
                val endStr = spec.substring(dash + 1).trim()
                start = startStr.toLongOrNull() ?: 0L
                end = endStr.toLongOrNull() ?: (totalSize - 1L)
                if (start < 0L) start = 0L
                if (end >= totalSize) end = totalSize - 1L
                if (start <= end) {
                    isPartial = true
                }
            }
        }

        val status = if (isPartial) "206 Partial Content" else "200 OK"
        val contentLength = if (totalSize > 0L && end >= start) (end - start + 1L) else totalSize

        val headerText = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $mime\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (contentLength > 0L) append("Content-Length: $contentLength\r\n")
            if (isPartial && totalSize > 0L) {
                append("Content-Range: bytes $start-$end/$totalSize\r\n")
            }
            if (asDownload) {
                val safeName = buildSafeFileName(track)
                append("Content-Disposition: attachment; filename=\"$safeName\"\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(headerText.toByteArray(StandardCharsets.US_ASCII))

        if (headOnly) {
            output.flush()
            return
        }

        resolver.openInputStream(track.contentUri)?.use { rawIn ->
            if (start > 0L) {
                skipFully(rawIn, start)
            }
            val buffer = ByteArray(32 * 1024)
            var remaining = if (contentLength > 0L) contentLength else Long.MAX_VALUE
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = rawIn.read(buffer, 0, toRead)
                if (read <= 0) break
                output.write(buffer, 0, read)
                if (contentLength > 0L) remaining -= read
            }
            output.flush()
        }
    }

    private fun serveRemoteHttpAudio(
        output: OutputStream,
        track: Track,
        rangeHeader: String?,
        headOnly: Boolean,
        asDownload: Boolean,
    ) {
        val urlStr = track.contentUri.toString()
        val token = if (urlStr.contains("googleapis.com")) fetchSyncTokenBlocking() else null
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = if (headOnly) "HEAD" else "GET"
            connectTimeout = 12_000
            readTimeout = 25_000
            instanceFollowRedirects = true
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (!rangeHeader.isNullOrBlank()) {
                setRequestProperty("Range", rangeHeader)
            }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                writeSimpleResponse(output, 502, "Bad Gateway", "text/plain", "Upstream HTTP $code")
                return
            }
            val reason = if (code == 206) "Partial Content" else "OK"
            val mime = conn.contentType ?: "audio/mpeg"
            val len = conn.contentLengthLong
            val contentRange = conn.getHeaderField("Content-Range")
            val headerText = buildString {
                append("HTTP/1.1 $code $reason\r\n")
                append("Content-Type: $mime\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (len > 0L) append("Content-Length: $len\r\n")
                if (!contentRange.isNullOrBlank()) append("Content-Range: $contentRange\r\n")
                if (asDownload) {
                    val safeName = buildSafeFileName(track)
                    append("Content-Disposition: attachment; filename=\"$safeName\"\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            output.write(headerText.toByteArray(StandardCharsets.US_ASCII))
            if (!headOnly) {
                conn.inputStream.use { rawIn ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = rawIn.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            output.flush()
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchSyncTokenBlocking(): String? {
        var token: String? = null
        val latch = CountDownLatch(1)
        SonyAuthManager.getInstance(context).getValidAccessToken(object : SonyAuthManager.TokenCallback {
            override fun onTokenReady(accessToken: String?) {
                token = accessToken
                latch.countDown()
            }

            override fun onError(error: String?) {
                latch.countDown()
            }
        })
        latch.await(5, TimeUnit.SECONDS)
        return token
    }

    private fun serveArtwork(output: OutputStream, track: Track?) {
        val artUri = track?.artworkUri
        val bytes = if (artUri != null) {
            runCatching {
                context.contentResolver.openInputStream(artUri)?.use { it.readBytes() }
            }.getOrNull()
        } else null

        if (bytes == null || bytes.isEmpty()) {
            writeSimpleResponse(output, 404, "Not Found", "text/plain", "No artwork")
            return
        }
        val header = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    fun queryUriSize(uri: Uri): Long {
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) return afd.length
            }
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0) {
                        val size = c.getLong(idx)
                        if (size > 0L) return size
                    }
                }
            }
        }
        return -1L
    }

    fun buildSafeFileName(track: Track): String {
        val base = "${track.artist} - ${track.title}"
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .ifEmpty { "Walkman_Track_${track.id}" }
        return "$base.mp3"
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val skipBuf = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }
}

/**
 * Lightweight HTTP JSON command server running on Phone B (Speaker).
 */
class NearbyReceiverHttpServer(
    private val expectedPinProvider: () -> String,
    private val onPaired: (peerName: String, token: String) -> Unit,
    private val onPlayCommand: (NearbyTrackPayload) -> Unit,
    private val onControlCommand: (action: String, positionMs: Long) -> Unit,
    private val onDisconnectCommand: () -> Unit,
) {
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    private var activeToken: String? = null

    fun start(): Int {
        if (serverSocket != null && port > 0) return port
        val socket = runCatching {
            ServerSocket(DEFAULT_RECEIVER_PORT, 16, InetAddress.getByName("0.0.0.0"))
        }.getOrElse {
            ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"))
        }
        serverSocket = socket
        port = socket.localPort
        acceptThread = Thread {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }.apply {
            isDaemon = true
            name = "WalkmanNearbyReceiver"
            start()
        }
        return port
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
        activeToken = null
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 0
            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
            val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)

            when {
                method == "GET" && path == "/ping" -> {
                    val resp = JSONObject().apply {
                        put("device", Build.MODEL ?: "Walkman")
                        put("paired", activeToken != null)
                    }
                    writeSimpleResponse(output, 200, "OK", "application/json", resp.toString())
                }
                method == "POST" && path == "/pair" -> {
                    val req = runCatching { JSONObject(bodyStr) }.getOrNull()
                    val pin = req?.optString("pin").orEmpty().trim()
                    val peer = req?.optString("deviceName").orEmpty().ifBlank { "Walkman Controller" }
                    if (pin.isNotEmpty() && pin == expectedPinProvider()) {
                        val token = java.util.UUID.randomUUID().toString()
                        activeToken = token
                        onPaired(peer, token)
                        val resp = JSONObject().apply {
                            put("token", token)
                            put("device", Build.MODEL ?: "Walkman Speaker")
                        }
                        writeSimpleResponse(output, 200, "OK", "application/json", resp.toString())
                    } else {
                        writeSimpleResponse(output, 403, "Forbidden", "application/json", """{"error":"Invalid PIN"}""")
                    }
                }
                method == "POST" && path == "/play" -> {
                    if (!isAuthorized(headers)) {
                        writeSimpleResponse(output, 401, "Unauthorized", "text/plain", "Unauthorized")
                        return
                    }
                    val req = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return
                    val payload = NearbyTrackPayload(
                        trackId = req.optLong("trackId"),
                        title = req.optString("title", "Unknown Track"),
                        artist = req.optString("artist", "Unknown Artist"),
                        album = req.optString("album", "Nearby Playing"),
                        durationMs = req.optLong("durationMs"),
                        streamUrl = req.optString("streamUrl"),
                        artworkUrl = req.optString("artworkUrl"),
                        downloadUrl = req.optString("downloadUrl"),
                        fileName = req.optString("fileName", "Walkman_Track.mp3"),
                        mimeType = req.optString("mimeType", "audio/mpeg"),
                    )
                    onPlayCommand(payload)
                    writeSimpleResponse(output, 200, "OK", "application/json", """{"ok":true}""")
                }
                method == "POST" && path == "/control" -> {
                    if (!isAuthorized(headers)) {
                        writeSimpleResponse(output, 401, "Unauthorized", "text/plain", "Unauthorized")
                        return
                    }
                    val req = runCatching { JSONObject(bodyStr) }.getOrNull() ?: return
                    val action = req.optString("action")
                    val pos = req.optLong("positionMs", 0L)
                    onControlCommand(action, pos)
                    writeSimpleResponse(output, 200, "OK", "application/json", """{"ok":true}""")
                }
                method == "POST" && path == "/disconnect" -> {
                    if (isAuthorized(headers)) {
                        activeToken = null
                        onDisconnectCommand()
                    }
                    writeSimpleResponse(output, 200, "OK", "application/json", """{"ok":true}""")
                }
                else -> writeSimpleResponse(output, 404, "Not Found", "text/plain", "Not Found")
            }
        }
    }

    private fun isAuthorized(headers: Map<String, String>): Boolean {
        val token = headers["x-walkman-token"]
        return !token.isNullOrBlank() && token == activeToken
    }

    companion object {
        const val DEFAULT_RECEIVER_PORT = 36311
    }
}

private fun readLine(input: InputStream): String? {
    val baos = ByteArrayOutputStream()
    var prev = -1
    while (true) {
        val b = input.read()
        if (b == -1) {
            return if (baos.size() == 0) null else baos.toString(StandardCharsets.US_ASCII.name())
        }
        if (b == '\n'.code) {
            val bytes = baos.toByteArray()
            val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
            return String(bytes, 0, len, StandardCharsets.US_ASCII)
        }
        baos.write(b)
        prev = b
    }
}

private fun readExact(input: InputStream, length: Int): ByteArray {
    val buf = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val read = input.read(buf, offset, length - offset)
        if (read <= 0) break
        offset += read
    }
    return if (offset == length) buf else buf.copyOf(offset)
}

private fun writeSimpleResponse(
    output: OutputStream,
    code: Int,
    reason: String,
    contentType: String,
    body: String,
) {
    val bytes = body.toByteArray(StandardCharsets.UTF_8)
    val header = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
    output.write(header.toByteArray(StandardCharsets.US_ASCII))
    output.write(bytes)
    output.flush()
}
