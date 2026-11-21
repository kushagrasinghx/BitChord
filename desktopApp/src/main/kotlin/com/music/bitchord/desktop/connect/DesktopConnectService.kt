package com.music.bitchord.desktop.connect

import com.music.bitchord.connect.ConnectPacket
import com.music.bitchord.connect.DeviceType
import com.music.bitchord.connect.PairRequest
import com.music.bitchord.connect.PairResponse
import com.music.bitchord.connect.RemoteCommand
import com.music.bitchord.connect.RemotePlaybackState
import com.music.bitchord.connect.RemoteSong
import com.music.bitchord.data.model.Song
import com.music.bitchord.desktop.DesktopPersistence
import com.music.bitchord.desktop.DesktopPlaybackEngine
import com.music.bitchord.desktop.DesktopQueue
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import java.io.OutputStream
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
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
        fun enqueue(song: RemoteSong)
        fun playQueueIndex(index: Int)
        fun removeQueueIndex(index: Int)
        fun reorderQueue(fromIndex: Int, toIndex: Int)
    }

    private const val KEY_AUTH_TOKEN = "connect_auth_token"
    private const val KEY_DEVICE_ID = "connect_device_id"
    private const val KEY_PAIRED_CLIENT_NAME = "connect_paired_client_name"
    private const val DEFAULT_PORT = 8765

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

    private var localHttpServer: HttpServer? = null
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

    private fun startLocalServer() {
        if (localHttpServer != null) return
        try {
            val server = HttpServer.create(InetSocketAddress(DEFAULT_PORT), 0)
            server.createContext("/connect/pair", PairHandler())
            server.createContext("/connect/state", StateHandler())
            server.createContext("/connect/command", CommandHandler())
            server.createContext("/connect/stream", SseStreamHandler())
            server.executor = Executors.newCachedThreadPool()
            server.start()
            localHttpServer = server
        } catch (e: Exception) {
            try {
                val server = HttpServer.create(InetSocketAddress(DEFAULT_PORT + 1), 0)
                server.createContext("/connect/pair", PairHandler())
                server.createContext("/connect/state", StateHandler())
                server.createContext("/connect/command", CommandHandler())
                server.createContext("/connect/stream", SseStreamHandler())
                server.executor = Executors.newCachedThreadPool()
                server.start()
                localHttpServer = server
            } catch (t: Throwable) {
                // Ignore port conflicts
            }
        }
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
            is RemoteCommand.Enqueue -> handler.enqueue(cmd.song)
            is RemoteCommand.PlayQueueIndex -> handler.playQueueIndex(cmd.index)
            is RemoteCommand.RemoveQueueIndex -> handler.removeQueueIndex(cmd.index)
            is RemoteCommand.ReorderQueue -> handler.reorderQueue(cmd.fromIndex, cmd.toIndex)
            is RemoteCommand.RequestSync -> broadcastState(lastBroadcastState)
        }
    }

    private class PairHandler : HttpHandler {
        override fun handle(exchange: HttpExchange) {
            if (exchange.requestMethod != "POST") {
                sendResponse(exchange, 405, "Method Not Allowed")
                return
            }
            try {
                val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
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
                    sendResponse(exchange, 200, json.encodeToString(resp))
                } else {
                    val resp = PairResponse(
                        success = false,
                        error = "Invalid 6-digit PIN"
                    )
                    sendResponse(exchange, 401, json.encodeToString(resp))
                }
            } catch (e: Exception) {
                sendResponse(exchange, 400, "Bad Request: ${e.message}")
            }
        }
    }

    private class StateHandler : HttpHandler {
        override fun handle(exchange: HttpExchange) {
            val token = exchange.requestURI.query?.substringAfter("token=")?.substringBefore("&")
            if (token.isNullOrBlank() || token != _authToken.value) {
                sendResponse(exchange, 401, "Unauthorized")
                return
            }
            sendResponse(exchange, 200, json.encodeToString(lastBroadcastState))
        }
    }

    private class CommandHandler : HttpHandler {
        override fun handle(exchange: HttpExchange) {
            if (exchange.requestMethod != "POST") {
                sendResponse(exchange, 405, "Method Not Allowed")
                return
            }
            val token = exchange.requestURI.query?.substringAfter("token=")?.substringBefore("&")
            if (token.isNullOrBlank() || token != _authToken.value) {
                sendResponse(exchange, 401, "Unauthorized")
                return
            }
            try {
                val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
                val cmd = json.decodeFromString<RemoteCommand>(body)
                handleIncomingCommand(cmd)
                _isClientConnected.value = true
                sendResponse(exchange, 200, """{"success":true}""")
            } catch (e: Exception) {
                sendResponse(exchange, 400, "Bad Request: ${e.message}")
            }
        }
    }

    private class SseStreamHandler : HttpHandler {
        override fun handle(exchange: HttpExchange) {
            val token = exchange.requestURI.query?.substringAfter("token=")?.substringBefore("&")
            if (token.isNullOrBlank() || token != _authToken.value) {
                sendResponse(exchange, 401, "Unauthorized")
                return
            }

            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.responseHeaders.set("Cache-Control", "no-cache")
            exchange.responseHeaders.set("Connection", "keep-alive")
            exchange.sendResponseHeaders(200, 0)

            val os = exchange.responseBody
            sseClients.add(os)
            _isClientConnected.value = true

            // Send initial state immediately
            val initial = "data: ${json.encodeToString(lastBroadcastState)}\n\n"
            os.write(initial.toByteArray(Charsets.UTF_8))
            os.flush()
        }
    }

    private fun sendResponse(exchange: HttpExchange, statusCode: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
