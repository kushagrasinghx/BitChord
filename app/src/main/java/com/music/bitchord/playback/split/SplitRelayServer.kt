package com.music.bitchord.playback.split

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.music.bitchord.connect.parseDurationMs
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readAvailable
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.time.Duration.Companion.seconds

/**
 * Embedded local Ktor HTTP + WebSocket server powering the Friend browser remote
 * for Split Earbud Mode. Works offline over mobile hotspot or same Wi-Fi LAN.
 */
internal class SplitRelayServer(
    private val context: Context,
    private val token: String,
) {
    var port: Int = 0
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: EmbeddedServer<*, *>? = null
    private val clients = CopyOnWriteArraySet<ClientSession>()

    private val webHtml: String by lazy {
        runCatching {
            context.assets.open("split_remote.html").bufferedReader().use { it.readText() }
        }.getOrElse {
            "<html><body><h3>Split remote asset missing</h3></body></html>"
        }
    }

    suspend fun start(): Boolean {
        if (engine != null) return true
        val started = listOf(DEFAULT_PORT, 0).firstNotNullOfOrNull { candidate ->
            runCatching {
                embeddedServer(CIO, port = candidate, host = "0.0.0.0") {
                    install(WebSockets) {
                        pingPeriod = 10.seconds
                        timeout = 25.seconds
                        maxFrameSize = 1L * 1024 * 1024
                    }
                    routing {
                        get("/") {
                            val provided = call.request.queryParameters["t"]
                            if (SplitRelayProtocol.tokenMatches(token, provided)) {
                                call.respondText(webHtml, ContentType.Text.Html)
                            } else {
                                call.respondText(
                                    SplitRelayProtocol.pinGateHtml(badCode = !provided.isNullOrBlank()),
                                    ContentType.Text.Html,
                                )
                            }
                        }

                        get("/api/state") {
                            if (!call.requireToken()) return@get
                            val payload = SplitEarbudRelay.state.value.toRemotePayload()
                            call.respondText(
                                SplitRelayProtocol.json.encodeToString(RemoteStatePayload.serializer(), payload),
                                ContentType.Application.Json,
                            )
                        }

                        get("/api/search") {
                            if (!call.requireToken()) return@get
                            val query = call.request.queryParameters["q"]?.trim().orEmpty()
                            if (query.isBlank()) {
                                call.respondText(
                                    SplitRelayProtocol.json.encodeToString(SearchResponse.serializer(), SearchResponse(emptyList())),
                                    ContentType.Application.Json,
                                )
                                return@get
                            }
                            val result = YtMusicRepository.search(query, SearchFilter.SONGS)
                            val response = result.fold(
                                onSuccess = { rows ->
                                    val items = rows.mapNotNull { row ->
                                        val song = when (row) {
                                            is SearchResult.TopTrack -> row.song
                                            is SearchResult.Track -> row.song
                                            is SearchResult.Browse -> null
                                        } ?: return@mapNotNull null
                                        RemoteSearchItem(
                                            id = song.videoId,
                                            title = song.title,
                                            artist = song.artist,
                                            durationText = song.durationText.orEmpty(),
                                            durationMs = song.durationText?.let(::parseDurationMs) ?: 0L,
                                            thumbnailUrl = song.thumbnailUrl,
                                        )
                                    }
                                    SearchResponse(tracks = items)
                                },
                                onFailure = { err ->
                                    SearchResponse(
                                        tracks = emptyList(),
                                        error = err.message ?: "Search unavailable (host may be offline)",
                                    )
                                },
                            )
                            call.respondText(
                                SplitRelayProtocol.json.encodeToString(SearchResponse.serializer(), response),
                                ContentType.Application.Json,
                            )
                        }

                        post("/api/upload") {
                            if (!call.requireToken()) return@post
                            val rawName = call.request.queryParameters["filename"] ?: "track.mp3"
                            val mode = call.request.queryParameters["mode"] ?: "play"
                            val ext = sanitizeExtension(rawName)
                            val dir = SplitEarbudRelay.uploadDir(context)
                            val dest = File(dir, "friend_${UUID.randomUUID()}.$ext")

                            var totalBytes = 0L
                            var tooLarge = false
                            try {
                                val channel = call.receiveChannel()
                                val buffer = ByteArray(64 * 1024)
                                FileOutputStream(dest).use { out ->
                                    while (true) {
                                        val read = channel.readAvailable(buffer, 0, buffer.size)
                                        if (read < 0) break
                                        if (read == 0) continue
                                        totalBytes += read
                                        if (totalBytes > MAX_UPLOAD_BYTES) {
                                            tooLarge = true
                                            break
                                        }
                                        out.write(buffer, 0, read)
                                    }
                                }
                            } catch (e: Exception) {
                                dest.delete()
                                call.respondText(
                                    """{"ok":false,"error":"Upload interrupted"}""",
                                    ContentType.Application.Json,
                                    HttpStatusCode.BadRequest,
                                )
                                return@post
                            }

                            if (tooLarge || totalBytes == 0L) {
                                dest.delete()
                                val msg = if (tooLarge) "File exceeds 200 MB limit" else "Empty file"
                                call.respondText(
                                    """{"ok":false,"error":"$msg"}""",
                                    ContentType.Application.Json,
                                    HttpStatusCode.PayloadTooLarge,
                                )
                                return@post
                            }

                            val track = buildLocalTrack(dest, rawName)
                            if (mode == "queue") {
                                SplitEarbudRelay.enqueueTrack(track)
                            } else {
                                SplitEarbudRelay.playTrackNow(track)
                            }
                            call.respondText(
                                SplitRelayProtocol.json.encodeToString(
                                    UploadResponse.serializer(),
                                    UploadResponse(ok = true, track = track),
                                ),
                                ContentType.Application.Json,
                            )
                        }

                        webSocket("/ws") {
                            val provided = call.request.queryParameters["t"]
                            if (!SplitRelayProtocol.tokenMatches(token, provided)) {
                                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "invalid token"))
                                return@webSocket
                            }
                            handleSocket(this)
                        }
                    }
                }.also { it.start(wait = false) }
            }.onFailure {
                Log.w(TAG, "Split server port $candidate failed: ${it.message}")
            }.getOrNull()
        } ?: return false

        engine = started
        port = started.engine.resolvedConnectors().firstOrNull()?.port ?: DEFAULT_PORT
        Log.i(TAG, "SplitEarbud server listening on port $port")
        return true
    }

    suspend fun stop() {
        clients.forEach { it.close() }
        clients.clear()
        SplitEarbudRelay.updateRemoteClientsCount(0)
        val current = engine
        engine = null
        runCatching { current?.stop(300, 1000) }
        scope.cancel()
    }

    fun broadcastState(state: SplitEarbudState) {
        if (clients.isEmpty()) return
        val jsonText = SplitRelayProtocol.json.encodeToString(
            RemoteStatePayload.serializer(),
            state.toRemotePayload(),
        )
        clients.forEach { it.send(jsonText) }
    }

    private suspend fun ApplicationCall.requireToken(): Boolean {
        val provided = request.queryParameters["t"] ?: request.headers["X-Split-Token"]
        if (SplitRelayProtocol.tokenMatches(token, provided)) return true
        respondText(
            """{"ok":false,"error":"Invalid session token"}""",
            ContentType.Application.Json,
            HttpStatusCode.Unauthorized,
        )
        return false
    }

    private suspend fun handleSocket(ws: DefaultWebSocketServerSession) {
        val session = ClientSession(ws)
        clients.add(session)
        SplitEarbudRelay.updateRemoteClientsCount(clients.size)
        val initial = SplitRelayProtocol.json.encodeToString(
            RemoteStatePayload.serializer(),
            SplitEarbudRelay.state.value.toRemotePayload(),
        )
        session.send(initial)

        val writer = scope.launch {
            for (text in session.outbox) {
                runCatching { ws.send(Frame.Text(text)) }.onFailure { break }
            }
        }

        try {
            for (frame in ws.incoming) {
                if (frame !is Frame.Text) continue
                val cmd = runCatching {
                    SplitRelayProtocol.json.decodeFromString(RemoteCommand.serializer(), frame.readText())
                }.getOrNull() ?: continue
                handleCommand(cmd)
            }
        } finally {
            writer.cancel()
            session.outbox.close()
            clients.remove(session)
            SplitEarbudRelay.updateRemoteClientsCount(clients.size)
        }
    }

    private fun handleCommand(cmd: RemoteCommand) {
        when (cmd.action) {
            "play", "pause", "toggle", "next", "previous" ->
                SplitEarbudRelay.sendFriendControl(cmd.action)
            "seek" ->
                cmd.positionMs?.let { SplitEarbudRelay.sendFriendControl("seek", positionMs = it) }
            "jump" ->
                cmd.index?.let { SplitEarbudRelay.sendFriendControl("jump", index = it) }
            "volume" ->
                cmd.volume?.let { SplitEarbudRelay.setFriendVolume(it) }
            "remove" ->
                cmd.index?.let { SplitEarbudRelay.removeFromQueue(it) }
            "clear" ->
                SplitEarbudRelay.clearFriendQueue()
            "playYt", "queueYt" -> {
                val id = cmd.videoId?.takeIf { it.isNotBlank() } ?: return
                val track = SplitTrack(
                    id = id,
                    title = cmd.title?.takeIf { it.isNotBlank() } ?: "YouTube Track",
                    artist = cmd.artist.orEmpty(),
                    artworkUrl = cmd.thumbnailUrl,
                    durationMs = cmd.durationMs ?: 0L,
                    uri = "bitchord://watch?v=$id",
                    isLocal = false,
                )
                if (cmd.action == "queueYt") {
                    SplitEarbudRelay.enqueueTrack(track)
                } else {
                    SplitEarbudRelay.playTrackNow(track)
                }
            }
        }
    }

    private fun buildLocalTrack(file: File, originalFilename: String): SplitTrack {
        val fallbackTitle = originalFilename
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .ifBlank { "Shared Audio" }

        var title: String? = null
        var artist: String? = null
        var durationMs = 0L

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()?.takeIf { it.isNotEmpty() }
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()?.takeIf { it.isNotEmpty() }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }

        return SplitTrack(
            id = "split_local_${file.nameWithoutExtension}",
            title = title ?: fallbackTitle,
            artist = artist ?: "From your phone",
            artworkUrl = null,
            durationMs = durationMs,
            uri = Uri.fromFile(file).toString(),
            isLocal = true,
        )
    }

    private inner class ClientSession(private val ws: DefaultWebSocketServerSession) {
        val outbox = Channel<String>(Channel.CONFLATED)

        fun send(text: String) {
            outbox.trySend(text)
        }

        fun close() {
            scope.launch {
                runCatching { ws.close(CloseReason(CloseReason.Codes.NORMAL, "stopped")) }
            }
        }
    }

    companion object {
        private const val TAG = "SplitRelayServer"
        private const val DEFAULT_PORT = 47232
        private const val MAX_UPLOAD_BYTES = 200L * 1024L * 1024L

        internal fun sanitizeExtension(filename: String): String {
            val ext = filename.substringAfterLast('.', "").lowercase()
            return if (ext in ALLOWED_EXTENSIONS) ext else "mp3"
        }

        private val ALLOWED_EXTENSIONS = setOf(
            "mp3", "m4a", "mp4", "flac", "wav", "ogg", "opus", "aac", "webm", "3gp",
        )
    }
}

internal object SplitRelayProtocol {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun tokenMatches(expected: String, provided: String?): Boolean {
        if (expected.isBlank() || provided.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expected.trim().uppercase().toByteArray(Charsets.UTF_8),
            provided.trim().uppercase().toByteArray(Charsets.UTF_8),
        )
    }

    fun pinGateHtml(badCode: Boolean): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1" />
          <title>BitChord Split Earbud</title>
          <style>
            body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0b0c12;color:#f4f5f9;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;padding:24px;}
            .card{width:100%;max-width:360px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:24px;box-sizing:border-box;text-align:center;}
            h1{font-size:20px;margin:0 0 8px;}
            p{font-size:13px;color:rgba(244,245,249,.7);margin:0 0 18px;}
            input{width:100%;box-sizing:border-box;padding:14px;border-radius:12px;border:1px solid rgba(255,255,255,.18);background:rgba(0,0,0,.35);color:#fff;font-size:18px;letter-spacing:4px;text-align:center;text-transform:uppercase;outline:none;}
            button{width:100%;margin-top:12px;padding:14px;border:0;border-radius:12px;background:#fa2d48;color:#fff;font-size:15px;font-weight:600;cursor:pointer;}
            .err{color:#ff6b7d;font-size:13px;margin-top:10px;}
          </style>
        </head>
        <body>
          <form class="card" method="get" action="/">
            <h1>Join Split Earbud</h1>
            <p>Enter the 6-character code shown on your friend's BitChord screen.</p>
            <input name="t" maxlength="6" autocomplete="off" placeholder="CODE" required />
            <button type="submit">Connect</button>
            ${if (badCode) """<div class="err">Code didn't match. Try again.</div>""" else ""}
          </form>
        </body>
        </html>
    """.trimIndent()
}

@Serializable
internal data class RemoteStatePayload(
    val earSide: String,
    val hostSide: String,
    val playing: Boolean,
    val buffering: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val volume: Float,
    val currentIndex: Int,
    val track: SplitTrack? = null,
    val queue: List<SplitTrack> = emptyList(),
    val hostSongTitle: String? = null,
    val hostPlaying: Boolean = false,
    val error: String? = null,
)

@Serializable
internal data class RemoteSearchItem(
    val id: String,
    val title: String,
    val artist: String,
    val durationText: String = "",
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null,
)

@Serializable
internal data class SearchResponse(
    val tracks: List<RemoteSearchItem>,
    val error: String? = null,
)

@Serializable
internal data class UploadResponse(
    val ok: Boolean,
    val track: SplitTrack? = null,
    val error: String? = null,
)

@Serializable
internal data class RemoteCommand(
    val action: String,
    val positionMs: Long? = null,
    val index: Int? = null,
    val volume: Float? = null,
    val videoId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val thumbnailUrl: String? = null,
    val durationMs: Long? = null,
)

internal fun SplitEarbudState.toRemotePayload(): RemoteStatePayload = RemoteStatePayload(
    earSide = if (friendSide == EarSide.LEFT) "Left" else "Right",
    hostSide = if (hostSide == EarSide.LEFT) "Left" else "Right",
    playing = friendPlaying,
    buffering = friendBuffering,
    positionMs = friendPositionMs,
    durationMs = friendDurationMs,
    volume = friendVolume,
    currentIndex = friendQueueIndex,
    track = friendTrack,
    queue = friendQueue,
    hostSongTitle = hostSongTitle,
    hostPlaying = hostPlaying,
    error = friendError,
)
