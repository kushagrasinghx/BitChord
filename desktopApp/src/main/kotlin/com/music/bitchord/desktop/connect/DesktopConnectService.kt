package com.music.bitchord.desktop.connect

import com.music.bitchord.connect.DeviceType
import com.music.bitchord.connect.PairRequest
import com.music.bitchord.connect.PairResponse
import com.music.bitchord.connect.RemoteCommand
import com.music.bitchord.connect.RemotePlaybackState
import com.music.bitchord.connect.RemoteSong
import com.music.bitchord.data.model.Song
import com.music.bitchord.desktop.DesktopPersistence
import com.music.bitchord.desktop.DesktopQueue
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Desktop service for Remote Device Playback & Sync.
 * Enables Mobile devices to control Laptop playback (Spotify Connect style)
 * over both local Wi-Fi and cross-network relays.
 *
 * Uses standard java.net.ServerSocket from java.base to ensure 100% portability
 * and zero external or JDK-specific module dependencies.
 */
object DesktopConnectService {

    interface ActionHandler {
        fun play()
        fun pause()
        fun playPause()
        fun next()
        fun previous()
        fun seekTo(positionMs: Long)
        fun setVolume(volume: Float)
        fun playSong(song: RemoteSong)
        fun playQueue(songs: List<RemoteSong>, startIndex: Int = 0)
        fun enqueue(song: RemoteSong)
        fun playQueueIndex(index: Int)
        fun removeQueueIndex(index: Int)
        fun reorderQueue(fromIndex: Int, toIndex: Int)
    }

    private const val KEY_AUTH_TOKEN = "connect_auth_token"
    private const val KEY_DEVICE_ID = "connect_device_id"
    private const val KEY_PAIRED_CLIENT_NAME = "connect_paired_client_name"
    private const val DEFAULT_PORT = 8765

    private var actualPort: Int = DEFAULT_PORT
    val serverPort: Int get() = actualPort

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistence = DesktopPersistence()

    val deviceId: String by lazy {
        val existing = persistence.string(KEY_DEVICE_ID)
        if (existing.isNotBlank()) existing
        else {
            val generated = "hemu_laptop_" + UUID.randomUUID().toString().take(8)
            persistence.saveString(KEY_DEVICE_ID, generated)
            generated
        }
    }

    val deviceName: String = "Hemu Windows Laptop"

    private fun randomPin(): String = Random.nextInt(100000, 999999).toString()

    private val _currentPin = MutableStateFlow(randomPin())
    val currentPin: StateFlow<String> = _currentPin.asStateFlow()

    private val _authToken = MutableStateFlow(persistence.string(KEY_AUTH_TOKEN))
    val authToken: StateFlow<String> = _authToken.asStateFlow()

    private val _pairedClientName = MutableStateFlow(persistence.string(KEY_PAIRED_CLIENT_NAME))
    val pairedClientName: StateFlow<String> = _pairedClientName.asStateFlow()

    val isPaired: Boolean get() = _authToken.value.isNotBlank()

    private val _isClientConnected = MutableStateFlow(false)
    val isClientConnected: StateFlow<Boolean> = _isClientConnected.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var actionHandler: ActionHandler? = null

    private val sseClients = CopyOnWriteArrayList<OutputStream>()
    private var lastBroadcastState: RemotePlaybackState = RemotePlaybackState()

    fun init(actions: ActionHandler) {
        this.actionHandler = actions
        startLocalServer()
        startHeartbeat()
    }

    fun generateNewPin(): String {
        val pin = randomPin()
        _currentPin.value = pin
        return pin
    }

    fun unpair() {
        persistence.saveString(KEY_AUTH_TOKEN, "")
        persistence.saveString(KEY_PAIRED_CLIENT_NAME, "")
        _authToken.value = ""
        _pairedClientName.value = ""
        _isClientConnected.value = false
        generateNewPin()
    }

    fun getLocalIpAddress(): String {
        return try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            var fallback = "127.0.0.1"
            for (iface in interfaces) {
                if (iface.isLoopback || !iface.isUp) continue
                for (addr in iface.inetAddresses) {
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress
                        if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                            return host
                        }
                        fallback = host
                    }
                }
            }
            fallback
        } catch (e: Exception) {
            "127.0.0.1"
        }
    }

    private fun startLocalServer() {
        if (serverSocket != null && serverSocket?.isClosed == false) return
        try {
            val ss = runCatching {
                ServerSocket(DEFAULT_PORT, 50, InetAddress.getByName("0.0.0.0")).also { actualPort = DEFAULT_PORT }
            }.getOrElse {
                runCatching {
                    ServerSocket(DEFAULT_PORT + 1, 50, InetAddress.getByName("0.0.0.0")).also { actualPort = DEFAULT_PORT + 1 }
                }.getOrNull()
            } ?: return

            serverSocket = ss
            serverJob = scope.launch(Dispatchers.IO) {
                while (isActive && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        scope.launch(Dispatchers.IO) {
                            handleClient(client)
                        }
                    } catch (e: Exception) {
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            // Defensive: ensure server initialization never fails the app startup
        }
    }

    private fun handleClient(socket: Socket) {
        var keepOpen = false
        try {
            val input: InputStream = socket.getInputStream()
            val output: OutputStream = socket.getOutputStream()
            val reader = input.bufferedReader(Charsets.UTF_8)

            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0].uppercase()
            val uri = parts[1]
            val path = uri.substringBefore("?")
            val query = if (uri.contains("?")) uri.substringAfter("?") else ""

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val body = if (contentLength > 0) {
                val chars = CharArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val count = reader.read(chars, readTotal, contentLength - readTotal)
                    if (count == -1) break
                    readTotal += count
                }
                String(chars, 0, readTotal)
            } else {
                ""
            }

            when (path) {
                "/connect/pair" -> {
                    if (method != "POST") {
                        sendResponse(output, 405, "Method Not Allowed")
                    } else {
                        try {
                            val req = json.decodeFromString<PairRequest>(body)
                            if (req.pin == _currentPin.value) {
                                val token = "token_" + UUID.randomUUID().toString()
                                persistence.saveString(KEY_AUTH_TOKEN, token)
                                persistence.saveString(KEY_PAIRED_CLIENT_NAME, req.clientDeviceName)
                                _authToken.value = token
                                _pairedClientName.value = req.clientDeviceName
                                _isClientConnected.value = true

                                val resp = PairResponse(
                                    success = true,
                                    authToken = token,
                                    hostDeviceName = deviceName
                                )
                                sendResponse(output, 200, json.encodeToString(resp))
                            } else {
                                val resp = PairResponse(
                                    success = false,
                                    error = "Invalid 6-digit PIN"
                                )
                                sendResponse(output, 401, json.encodeToString(resp))
                            }
                        } catch (e: Exception) {
                            sendResponse(output, 400, "Bad Request: ${e.message}")
                        }
                    }
                }
                "/connect/state" -> {
                    val token = query.substringAfter("token=").substringBefore("&")
                    if (token.isBlank() || token != _authToken.value) {
                        sendResponse(output, 401, "Unauthorized")
                    } else {
                        sendResponse(output, 200, json.encodeToString(lastBroadcastState))
                    }
                }
                "/connect/command" -> {
                    if (method != "POST") {
                        sendResponse(output, 405, "Method Not Allowed")
                    } else {
                        val token = query.substringAfter("token=").substringBefore("&")
                        if (token.isBlank() || token != _authToken.value) {
                            sendResponse(output, 401, "Unauthorized")
                        } else {
                            try {
                                val cmd = json.decodeFromString<RemoteCommand>(body)
                                handleIncomingCommand(cmd)
                                _isClientConnected.value = true
                                sendResponse(output, 200, """{"success":true}""")
                            } catch (e: Exception) {
                                sendResponse(output, 400, "Bad Request: ${e.message}")
                            }
                        }
                    }
                }
                "/connect/stream" -> {
                    val token = query.substringAfter("token=").substringBefore("&")
                    if (token.isBlank() || token != _authToken.value) {
                        sendResponse(output, 401, "Unauthorized")
                    } else {
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Cache-Control: no-cache\r\n" +
                            "Connection: keep-alive\r\n" +
                            "Access-Control-Allow-Origin: *\r\n\r\n"
                        output.write(header.toByteArray(Charsets.UTF_8))
                        output.flush()

                        // Send initial state event immediately
                        val initial = "data: ${json.encodeToString(lastBroadcastState)}\n\n"
                        output.write(initial.toByteArray(Charsets.UTF_8))
                        output.flush()

                        sseClients.add(output)
                        _isClientConnected.value = true
                        keepOpen = true
                    }
                }
                else -> {
                    sendResponse(output, 404, "Not Found")
                }
            }
        } catch (e: Exception) {
            // Socket error or connection aborted
        } finally {
            if (!keepOpen) {
                try {
                    socket.close()
                } catch (e: Exception) {}
            }
        }
    }

    private fun sendResponse(output: OutputStream, statusCode: Int, body: String) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun startHeartbeat() {
        scope.launch {
            while (isActive) {
                delay(3000)
                if (sseClients.isNotEmpty()) {
                    broadcastState(lastBroadcastState)
                }
            }
        }
    }

    fun broadcastState(state: RemotePlaybackState) {
        lastBroadcastState = state
        val jsonString = json.encodeToString(state)
        val sseData = "data: $jsonString\n\n".toByteArray(Charsets.UTF_8)

        val deadClients = mutableListOf<OutputStream>()
        for (client in sseClients) {
            try {
                client.write(sseData)
                client.flush()
            } catch (e: Exception) {
                deadClients.add(client)
            }
        }
        if (deadClients.isNotEmpty()) {
            sseClients.removeAll(deadClients)
            if (sseClients.isEmpty()) {
                _isClientConnected.value = false
            }
        }
    }

    internal fun updatePlayback(
        currentSong: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        volume: Float,
        queue: DesktopQueue
    ) {
        val remoteSong = currentSong?.let {
            RemoteSong(
                id = it.videoId,
                title = it.title,
                artist = it.artist,
                album = "",
                artworkUrl = it.thumbnailUrl,
                durationMs = durationMs
            )
        }

        val remoteQueue = queue.songs.map { s ->
            RemoteSong(
                id = s.videoId,
                title = s.title,
                artist = s.artist,
                album = "",
                artworkUrl = s.thumbnailUrl,
                durationMs = 0L
            )
        }

        val state = RemotePlaybackState(
            currentSong = remoteSong,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            volume = volume,
            queue = remoteQueue,
            queueIndex = queue.index,
            timestamp = System.currentTimeMillis()
        )
        broadcastState(state)
    }

    fun handleIncomingCommand(cmd: RemoteCommand) {
        val handler = actionHandler ?: return
        when (cmd) {
            is RemoteCommand.Play -> handler.play()
            is RemoteCommand.Pause -> handler.pause()
            is RemoteCommand.PlayPause -> handler.playPause()
            is RemoteCommand.Next -> handler.next()
            is RemoteCommand.Previous -> handler.previous()
            is RemoteCommand.Seek -> handler.seekTo(cmd.positionMs)
            is RemoteCommand.SetVolume -> handler.setVolume(cmd.volume)
            is RemoteCommand.PlaySong -> handler.playSong(cmd.song)
            is RemoteCommand.PlayQueue -> handler.playQueue(cmd.songs, cmd.startIndex)
            is RemoteCommand.Enqueue -> handler.enqueue(cmd.song)
            is RemoteCommand.PlayQueueIndex -> handler.playQueueIndex(cmd.index)
            is RemoteCommand.RemoveQueueIndex -> handler.removeQueueIndex(cmd.index)
            is RemoteCommand.ReorderQueue -> handler.reorderQueue(cmd.fromIndex, cmd.toIndex)
            is RemoteCommand.RequestSync -> broadcastState(lastBroadcastState)
        }
    }
}
