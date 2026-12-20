package com.music.wavr.desktop.services

import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.storage.ExtraSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Ported from ytm-rs lastfm.rs. Needs the user's own free API key + secret. */
class LastFm(private val http: HttpClient) {
    private val root = "https://ws.audioscrobbler.com/2.0/"

    private fun sign(params: Map<String, String>, secret: String): String {
        val raw = params.toSortedMap().entries.joinToString("") { it.key + it.value } + secret
        return MessageDigest.getInstance("MD5").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun call(method: String, params: Map<String, String>, key: String, secret: String, sk: String? = null, post: Boolean = true): JsonObject {
        val all = params.toMutableMap()
        all["method"] = method
        all["api_key"] = key
        if (sk != null) all["sk"] = sk
        val sig = sign(all, secret)
        all["api_sig"] = sig
        all["format"] = "json"
        val body = all.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
        val req = if (post) HttpRequest.newBuilder(URI(root)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        else HttpRequest.newBuilder(URI("$root?$body")).GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        val obj = Json.parseToJsonElement(resp.body()).jsonObject
        obj["error"]?.let { error("Last.fm: ${obj["message"]?.jsonPrimitive?.content ?: it}") }
        return obj
    }

    /** Step 1 of sign-in: returns (token, URL to open in the browser). */
    fun beginAuth(key: String, secret: String): Pair<String, String> {
        val token = call("auth.getToken", emptyMap(), key, secret, post = false)["token"]!!.jsonPrimitive.content
        return token to "https://www.last.fm/api/auth/?api_key=$key&token=$token"
    }

    /** Step 2, after the user approved in the browser: returns the session key. */
    fun finishAuth(key: String, secret: String, token: String): String =
        call("auth.getSession", mapOf("token" to token), key, secret, post = false)["session"]!!.jsonObject["key"]!!.jsonPrimitive.content

    fun nowPlaying(x: ExtraSettings, s: Song) {
        call("track.updateNowPlaying", mapOf("artist" to s.artist, "track" to s.title), x.lastfmApiKey, x.lastfmApiSecret, x.lastfmSession)
    }

    fun scrobble(x: ExtraSettings, s: Song, startedAtSec: Long) {
        call("track.scrobble", mapOf("artist[0]" to s.artist, "track[0]" to s.title, "timestamp[0]" to startedAtSec.toString()), x.lastfmApiKey, x.lastfmApiSecret, x.lastfmSession)
    }

    /** Public tag lookup (API key only), used by Taste Evaluation. */
    fun artistTags(key: String, artist: String): List<String> = runCatching {
        val u = root + "?method=artist.getTopTags&format=json&api_key=$key&artist=" + URLEncoder.encode(artist, "UTF-8")
        val resp = http.send(HttpRequest.newBuilder(URI(u)).GET().build(), HttpResponse.BodyHandlers.ofString())
        Json.parseToJsonElement(resp.body()).jsonObject["toptags"]!!.jsonObject["tag"]!!
            .let { it as kotlinx.serialization.json.JsonArray }.take(5).map { it.jsonObject["name"]!!.jsonPrimitive.content.lowercase() }
    }.getOrDefault(emptyList())
}

/** Ported from ytm-rs listenbrainz.rs. User token from listenbrainz.org/settings. */
class ListenBrainz(private val http: HttpClient) {
    private val root = "https://api.listenbrainz.org/1/"
    private fun post(token: String, body: JsonObject) {
        val req = HttpRequest.newBuilder(URI(root + "submit-listens"))
            .header("Authorization", "Token $token").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        require(r.statusCode() in 200..299) { "ListenBrainz HTTP ${r.statusCode()}" }
    }

    fun validate(token: String): String {
        val r = http.send(HttpRequest.newBuilder(URI(root + "validate-token")).header("Authorization", "Token $token").GET().build(), HttpResponse.BodyHandlers.ofString())
        val o = Json.parseToJsonElement(r.body()).jsonObject
        require(o["valid"]?.jsonPrimitive?.content == "true") { "ListenBrainz rejected that token" }
        return o["user_name"]?.jsonPrimitive?.content ?: ""
    }

    private fun meta(s: Song) = buildJsonObject {
        putJsonObject("track_metadata") {
            put("artist_name", s.artist); put("track_name", s.title)
            s.albumName?.let { put("release_name", it) }
            putJsonObject("additional_info") {
                put("media_player", "wavr"); put("submission_client", "wavr")
                put("origin_url", "https://music.youtube.com/watch?v=${s.videoId}")
            }
        }
    }

    fun nowPlaying(token: String, s: Song) = post(token, buildJsonObject {
        put("listen_type", "playing_now"); putJsonArray("payload") { add(meta(s)) }
    })

    fun listen(token: String, s: Song, startedAtSec: Long) = post(token, buildJsonObject {
        put("listen_type", "single")
        putJsonArray("payload") { add(buildJsonObject { put("listened_at", startedAtSec); put("track_metadata", meta(s)["track_metadata"]!!) }) }
    })
}

/** Discord Rich Presence over local IPC (ported from ytm-rs discord.rs). Windows pipe or unix socket. */
class DiscordPresence : Closeable {
    private var out: OutputStream? = null
    private var inp: InputStream? = null
    private var closer: Closeable? = null
    private var appId: String = ""

    private fun frame(op: Int, json: String) {
        val b = json.toByteArray()
        val buf = ByteBuffer.allocate(8 + b.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(op).putInt(b.size).put(b)
        out!!.write(buf.array()); out!!.flush()
    }

    private fun readFrame() {
        val h = ByteArray(8); var n = 0
        while (n < 8) { val r = inp!!.read(h, n, 8 - n); if (r < 0) error("closed"); n += r }
        val len = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        val body = ByteArray(len); n = 0
        while (n < len) { val r = inp!!.read(body, n, len - n); if (r < 0) error("closed"); n += r }
    }

    @Synchronized
    private fun connect(id: String): Boolean {
        if (out != null && appId == id) return true
        close()
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        for (i in 0..9) {
            try {
                if (isWin) {
                    val f = java.io.RandomAccessFile("\\\\.\\pipe\\discord-ipc-$i", "rw")
                    out = object : OutputStream() {
                        override fun write(b: Int) = f.write(b)
                        override fun write(b: ByteArray, o: Int, l: Int) = f.write(b, o, l)
                    }
                    inp = object : InputStream() {
                        override fun read(): Int = f.read()
                        override fun read(b: ByteArray, o: Int, l: Int): Int = f.read(b, o, l)
                    }
                    closer = f
                } else {
                    val dirs = listOfNotNull(System.getenv("XDG_RUNTIME_DIR"), System.getenv("TMPDIR"), "/tmp")
                    val path = dirs.map { java.io.File(it, "discord-ipc-$i") }.firstOrNull { it.exists() } ?: continue
                    val ch = java.nio.channels.SocketChannel.open(java.net.UnixDomainSocketAddress.of(path.toPath()))
                    out = java.nio.channels.Channels.newOutputStream(ch)
                    inp = java.nio.channels.Channels.newInputStream(ch)
                    closer = ch
                }
                frame(0, """{"v":1,"client_id":"$id"}""")
                readFrame()
                appId = id
                return true
            } catch (_: Throwable) { close() }
        }
        return false
    }

    fun update(id: String, state: DesktopPlaybackState) {
        val s = state.currentTrack
        try {
            if (!connect(id)) return
            val act = if (s == null || !state.isPlaying) "null" else buildJsonObject {
                put("type", 2)
                put("status_display_type", 2)
                put("details", s.title.take(120).padEnd(2))
                put("state", s.artist.take(120).padEnd(2))
                val now = System.currentTimeMillis()
                putJsonObject("timestamps") {
                    put("start", now - state.positionMs)
                    if (state.durationMs > 0) put("end", now - state.positionMs + state.durationMs)
                }
                putJsonArray("buttons") { add(buildJsonObject { put("label", "Visit wavr"); put("url", "https://github.com/flamex111/wavr") }) }
                s.thumbnailUrl?.takeIf { it.startsWith("http") }?.let { putJsonObject("assets") { put("large_image", it); put("large_text", s.albumName ?: s.title) } }
            }.toString()
            frame(1, """{"cmd":"SET_ACTIVITY","args":{"pid":${ProcessHandle.current().pid()},"activity":$act},"nonce":"${java.util.UUID.randomUUID()}"}""")
            readFrame()
        } catch (_: Throwable) { close() }
    }

    @Synchronized
    override fun close() {
        runCatching { closer?.close() }
        out = null; inp = null; closer = null; appId = ""
    }

    companion object {
        /** wavr's own Discord application (users can override the app id in Settings). */
        const val DEFAULT_APP_ID = "1579825880635670591"
    }
}

/**
 * Watches the player: now-playing pings, scrobbles at 50% / 4 min (min 30 s, same rule as Last.fm),
 * Discord presence, and the local play log used by Taste Evaluation. Everything is opt-in via [ExtraSettings].
 */
class ConnectionsService(
    private val state: StateFlow<DesktopPlaybackState>,
    private val settings: () -> ExtraSettings,
    private val playLog: PlayLog,
    private val onStatus: (String) -> Unit = {},
    private val seek: (Long) -> Unit = {},
) : Closeable {
    private val sponsor = SponsorBlock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http: HttpClient = HttpClient.newHttpClient()
    val lastfm = LastFm(http)
    val listenbrainz = ListenBrainz(http)
    private val discord = DiscordPresence()

    private var trackId: String? = null
    private var startedAtSec = 0L
    private var playedMs = 0L
    private var lastPos = 0L
    private var scrobbled = false
    private var lastDiscordKey = ""
    private var lastPresenceTrack: String? = null
    private var lastPlayingAt = 0L
    private var lastDiscordWall = 0L
    private var lastDiscordPos = 0L

    fun start() {
        scope.launch {
            while (true) {
                delay(1000)
                runCatching { tick(state.value) }
            }
        }
    }

    private fun tick(st: DesktopPlaybackState) {
        val x = settings()
        val s = st.currentTrack
        if (s?.videoId != trackId) {
            trackId = s?.videoId; playedMs = 0; scrobbled = false; lastPos = st.positionMs
            startedAtSec = System.currentTimeMillis() / 1000
            if (s != null && x.scrobbleEnabled) scope.launch { sendNowPlaying(x, s) }
        }
        if (s != null && st.isPlaying) {
            val d = st.positionMs - lastPos
            if (d in 0..3000) playedMs += d
        }
        lastPos = st.positionMs
        if (s != null && !scrobbled) {
            val need = minOf(240_000L, maxOf(30_000L, st.durationMs / 2))
            if (playedMs >= need) {
                scrobbled = true
                playLog.append(s, startedAtSec)
                if (x.scrobbleEnabled) scope.launch { sendScrobble(x, s, startedAtSec) }
            }
        }
        if (x.sponsorBlock && s != null && st.isPlaying) {
            sponsor.load(s.videoId)
            sponsor.skipTarget(st.positionMs)?.let { seek(it) }
        }
        if (x.discordEnabled) {
            val nowMs = System.currentTimeMillis()
            if (s?.videoId != lastPresenceTrack) { lastPresenceTrack = s?.videoId; lastPlayingAt = nowMs }
            if (st.isPlaying || st.isBuffering) lastPlayingAt = nowMs
            val live = s != null && nowMs - lastPlayingAt < 4000
            val k2 = "${s?.videoId}|$live|${st.durationMs > 0}"
            if (k2 != lastDiscordKey) { lastDiscordKey = k2; discord.update(x.discordAppId.ifBlank { DiscordPresence.DEFAULT_APP_ID }, st.copy(isPlaying = live)) }
        } else if (lastDiscordKey.isNotEmpty()) { lastDiscordKey = ""; discord.close() }
    }

    private fun sendNowPlaying(x: ExtraSettings, s: Song) {
        if (x.lastfmSession.isNotBlank()) runCatching { lastfm.nowPlaying(x, s) }.onFailure { onStatus("Last.fm: ${it.message}") }
        if (x.listenbrainzToken.isNotBlank()) runCatching { listenbrainz.nowPlaying(x.listenbrainzToken, s) }.onFailure { onStatus("ListenBrainz: ${it.message}") }
    }

    private fun sendScrobble(x: ExtraSettings, s: Song, at: Long) {
        if (x.lastfmSession.isNotBlank()) runCatching { lastfm.scrobble(x, s, at) }.onFailure { onStatus("Last.fm: ${it.message}") }
        if (x.listenbrainzToken.isNotBlank()) runCatching { listenbrainz.listen(x.listenbrainzToken, s, at) }.onFailure { onStatus("ListenBrainz: ${it.message}") }
    }

    override fun close() { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); discord.close() }
}
