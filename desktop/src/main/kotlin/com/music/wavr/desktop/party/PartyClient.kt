package com.music.wavr.desktop.party

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * One socket and its party, ported from the web client's listenTogether.ts.
 *
 * The token travels in the WebSocket subprotocol list ("bitchord.v1",
 * "bitchord.token.<token>") exactly as the web client sends it; the server
 * also accepts an Authorization header on the REST calls.
 */
class PartyClient(
    private val scope: CoroutineScope,
    private val listener: Listener,
) {

    interface Listener {
        fun onWelcome(you: PartyMember?, party: PartySnapshot)
        fun onState(playback: PartyPlayback)
        fun onQueue(queue: PartyQueue)
        fun onMembers(members: List<PartyMember>, maxMembers: Int, hostOnlyControl: Boolean)
        /** A passthrough frame another member sent ({type:"relay", from, name, data}). */
        fun onRelay(from: String?, name: String?, data: kotlinx.serialization.json.JsonObject?)
        /** Terminal close from the server (bye) or the socket dying. */
        fun onClosed(reason: String)
        fun onError(message: String)
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // the socket lives as long as it lives
        .build()

    private var socket: WebSocket? = null
    private var pingJob: Job? = null
    var membership: PartyMembership? = null
        private set

    private fun wsBase(server: String): String =
        server.trimEnd('/').replaceFirst(Regex("^http"), "ws")

    private fun apiBase(server: String): String = server.trimEnd('/')

    /** POST /api/parties — create a party as host. */
    suspend fun create(server: String, identity: PartyIdentity, maxMembers: Int, autoplayEnabled: Boolean): PartyMembership =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("userId", identity.userId)
                put("deviceId", identity.deviceId)
                put("displayName", identity.displayName)
                put("avatarUrl", identity.avatarUrl)
                put("maxMembers", maxMembers)
                put("autoplayEnabled", autoplayEnabled)
            }
            val request = Request.Builder()
                .url("${apiBase(server)}/api/parties")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw PartyHttpException(response.code, text)
                partyJson.decodeFromString<PartyMembership>(text).also { membership = it }
            }
        }

    /** POST /api/parties/{code}/join — join an existing party. */
    suspend fun join(server: String, code: String, identity: PartyIdentity): PartyMembership =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("userId", identity.userId)
                put("deviceId", identity.deviceId)
                put("displayName", identity.displayName)
                put("avatarUrl", identity.avatarUrl)
            }
            val request = Request.Builder()
                .url("${apiBase(server)}/api/parties/${code.uppercase()}/join")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw PartyHttpException(response.code, text)
                partyJson.decodeFromString<PartyMembership>(text).also { membership = it }
            }
        }

    /** Open the party socket. The server sends `welcome` as its first frame. */
    fun connect(server: String) {
        val m = membership ?: throw IllegalStateException("create or join first")
        val request = Request.Builder()
            .url("${wsBase(server)}/ws/parties/${m.code}")
            .header("Sec-WebSocket-Protocol", "bitchord.v1, bitchord.token.${m.token}")
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                handleFrame(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                stopPing()
                listener.onClosed(reason.ifBlank { "socket closed ($code)" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                stopPing()
                listener.onClosed("socket failed: ${t.message}")
            }
        })
        startPing()
    }

    private fun handleFrame(text: String) {
        val frame = parseFrame(text) ?: return
        when (frame["type"]?.toString()?.trim('"')) {
            "welcome" -> {
                val you = frame["you"]?.let { runCatching { partyJson.decodeFromJsonElement<PartyMember>(it) }.getOrNull() }
                val party = frame["party"]?.let { runCatching { partyJson.decodeFromJsonElement<PartySnapshot>(it) }.getOrNull() }
                if (party != null) listener.onWelcome(you, party)
            }
            "state" -> frame["playback"]?.let { el ->
                runCatching { partyJson.decodeFromJsonElement<PartyPlayback>(el) }.getOrNull()?.let(listener::onState)
            }
            "queue" -> frame["queue"]?.let { el ->
                runCatching { partyJson.decodeFromJsonElement<PartyQueue>(el) }.getOrNull()?.let(listener::onQueue)
            }
            "members" -> {
                val members = frame["members"]?.let { el ->
                    runCatching {
                        partyJson.decodeFromJsonElement<List<PartyMember>>(el)
                    }.getOrNull()
                }.orEmpty()
                val max = frame["maxMembers"]?.toString()?.trim('"')?.toIntOrNull() ?: 5
                val hostOnly = frame["hostOnlyControl"]?.toString()?.trim('"')?.toBooleanStrictOrNull() ?: false
                listener.onMembers(members, max, hostOnly)
            }
            "relay" -> {
                val from = frame["from"]?.toString()?.trim('"')
                val name = frame["name"]?.toString()?.trim('"')
                val data = frame["data"] as? kotlinx.serialization.json.JsonObject
                listener.onRelay(from, name, data)
            }
            "bye" -> {
                val reason = frame["reason"]?.toString()?.trim('"').orEmpty()
                stopPing()
                listener.onClosed("server said bye: $reason")
            }
            "error" -> {
                val message = frame["message"]?.toString()?.trim('"').orEmpty()
                listener.onError(message.ifBlank { text })
            }
            else -> Unit // pong, activity — nothing to act on
        }
    }

    fun sendRaw(frame: kotlinx.serialization.json.JsonObject) {
        socket?.send(frame.toString())
    }

    /** A passthrough frame for the other member(s); the server broadcasts it verbatim. */
    fun sendRelay(name: String, data: kotlinx.serialization.json.JsonObject) {
        val from = membership?.you?.memberId
        sendRaw(buildJsonObject {
            put("type", "relay")
            if (from != null) put("from", from)
            put("name", name)
            put("data", data)
        })
    }

    /** "I'm here": where we are and whether we're playing. */
    fun sendReport(positionMs: Long, isPlaying: Boolean) {
        sendRaw(buildJsonObject {
            put("type", "report")
            put("positionMs", positionMs)
            put("isPlaying", isPlaying)
        })
    }

    suspend fun leave(server: String) {
        val m = membership ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url("${apiBase(server)}/api/parties/${m.code}/leave")
                    .header("Authorization", "Bearer ${m.token}")
                    .post(ByteArray(0).toRequestBody(null))
                    .build()
                http.newCall(request).execute().close()
            }
        }
        close()
    }

    fun close() {
        stopPing()
        runCatching { socket?.close(1000, "leaving") }
        socket = null
    }

    private fun startPing() {
        stopPing()
        pingJob = scope.launch {
            while (isActive) {
                delay(15_000)
                sendRaw(buildJsonObject {
                    put("type", "ping")
                    put("clientMs", System.currentTimeMillis())
                })
            }
        }
    }

    private fun stopPing() {
        pingJob?.cancel()
        pingJob = null
    }
}

class PartyHttpException(val status: Int, body: String) : Exception("HTTP $status: $body")
