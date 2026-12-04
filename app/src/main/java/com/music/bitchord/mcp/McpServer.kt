package com.music.bitchord.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Host callbacks implemented by the Android playback layer so AI clients
 * speaking Model Context Protocol (MCP) over local HTTP can inspect and control Hemu.
 */
interface McpPlaybackHost {
    fun getNowPlaying(): NowPlayingSnapshot?
    fun getQueue(): List<QueueTrackSnapshot>
    fun playbackControl(action: String, positionMs: Long? = null): Boolean
    fun setVolume(levelPercent: Int): Boolean
    fun searchTracks(query: String): List<QueueTrackSnapshot>
}

data class NowPlayingSnapshot(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
)

data class QueueTrackSnapshot(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
)

/**
 * Lightweight local HTTP JSON-RPC 2.0 MCP server (`POST /mcp`, `GET /health`).
 * Binds strictly to `127.0.0.1` on [port] (default 47821).
 */
class HemuMcpServer(
    private val host: McpPlaybackHost,
    private val port: Int = DEFAULT_PORT,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    fun start() {
        if (isRunning) return
        val socket = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { handleClient(client) }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: return
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            while (true) {
                val header = reader.readLine() ?: break
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (method == "GET" && path == "/health") {
                writeHttpResponse(sock, 200, """{"status":"ok","server":"hemu-mcp"}""")
                return
            }

            if (method != "POST" || path != "/mcp") {
                writeHttpResponse(sock, 404, """{"error":"Not Found"}""")
                return
            }

            val bodyChars = CharArray(contentLength.coerceIn(0, 1_048_576))
            var read = 0
            while (read < bodyChars.size) {
                val n = reader.read(bodyChars, read, bodyChars.size - read)
                if (n <= 0) break
                read += n
            }
            val body = String(bodyChars, 0, read)
            val responseJson = handleJsonRpc(body)
            writeHttpResponse(sock, 200, responseJson)
        }
    }

    /** Pure JSON-RPC 2.0 MCP dispatcher; also directly unit-testable without sockets. */
    fun handleJsonRpc(rawBody: String): String {
        val req = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return errorJson(null, -32700, "Parse error")
        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.contentOrNull
            ?: return errorJson(id, -32600, "Invalid Request")
        val params = req["params"] as? JsonObject

        return when (method) {
            "initialize" -> resultJson(id, buildJsonObject {
                put("protocolVersion", "2024-11-05")
                put("serverInfo", buildJsonObject {
                    put("name", "hemu-android")
                    put("version", "1.0.0")
                })
                put("capabilities", buildJsonObject {
                    put("tools", buildJsonObject {})
                })
            })
            "tools/list" -> resultJson(id, buildJsonObject {
                put("tools", buildJsonArray {
                    add(toolDef("get_now_playing", "Get the currently playing track and playback state"))
                    add(toolDef("get_queue", "Get the current playback queue"))
                    add(toolDef(
                        "playback_control",
                        "Control playback: play, pause, toggle, next, previous, or seek",
                        listOf("action" to "string", "positionMs" to "integer"),
                        required = listOf("action"),
                    ))
                    add(toolDef(
                        "set_volume",
                        "Set player volume percentage (0-100)",
                        listOf("level" to "integer"),
                        required = listOf("level"),
                    ))
                    add(toolDef(
                        "search_tracks",
                        "Search tracks in Hemu",
                        listOf("query" to "string"),
                        required = listOf("query"),
                    ))
                })
            })
            "tools/call" -> handleToolCall(id, params)
            else -> errorJson(id, -32601, "Method not found: $method")
        }
    }

    private fun handleToolCall(id: JsonElement?, params: JsonObject?): String {
        val name = params?.get("name")?.jsonPrimitive?.contentOrNull
            ?: return errorJson(id, -32602, "Missing tool name")
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())

        val textPayload: String = when (name) {
            "get_now_playing" -> {
                val np = host.getNowPlaying()
                if (np == null) """{"playing":false}"""
                else buildJsonObject {
                    put("id", np.id)
                    put("title", np.title)
                    put("artist", np.artist)
                    put("album", np.album)
                    put("positionMs", np.positionMs)
                    put("durationMs", np.durationMs)
                    put("isPlaying", np.isPlaying)
                }.toString()
            }
            "get_queue" -> buildJsonArray {
                host.getQueue().forEach { t ->
                    add(buildJsonObject {
                        put("id", t.id)
                        put("title", t.title)
                        put("artist", t.artist)
                        put("durationMs", t.durationMs)
                    })
                }
            }.toString()
            "playback_control" -> {
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: return errorJson(id, -32602, "Missing action")
                val pos = args["positionMs"]?.jsonPrimitive?.longOrNull
                val ok = host.playbackControl(action, pos)
                """{"ok":$ok,"action":"$action"}"""
            }
            "set_volume" -> {
                val level = args["level"]?.jsonPrimitive?.intOrNull ?: return errorJson(id, -32602, "Missing level")
                val ok = host.setVolume(level.coerceIn(0, 100))
                """{"ok":$ok,"level":${level.coerceIn(0, 100)}}"""
            }
            "search_tracks" -> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull ?: return errorJson(id, -32602, "Missing query")
                buildJsonArray {
                    host.searchTracks(q).forEach { t ->
                        add(buildJsonObject {
                            put("id", t.id)
                            put("title", t.title)
                            put("artist", t.artist)
                            put("durationMs", t.durationMs)
                        })
                    }
                }.toString()
            }
            else -> return errorJson(id, -32602, "Unknown tool: $name")
        }

        return resultJson(id, buildJsonObject {
            put("content", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", textPayload)
                })
            })
        })
    }

    private fun toolDef(
        name: String,
        description: String,
        props: List<Pair<String, String>> = emptyList(),
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                props.forEach { (k, t) ->
                    put(k, buildJsonObject { put("type", t) })
                }
            })
            if (required.isNotEmpty()) {
                put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
            }
        })
    }

    private fun resultJson(id: JsonElement?, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }.toString()

    private fun errorJson(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }.toString()

    private fun writeHttpResponse(sock: Socket, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        sock.getOutputStream().apply {
            write(header.toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
    }

    companion object {
        const val DEFAULT_PORT = 47821
    }
}
