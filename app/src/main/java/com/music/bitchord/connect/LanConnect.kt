package com.music.bitchord.connect

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.lyrics.LyricAlignment
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackService
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.playback.cast.RemoteSpeaker
import com.music.bitchord.playback.playSongs
import com.music.bitchord.playback.toSong
import com.music.bitchord.playback.toggleAutoplay
import com.music.bitchord.playback.toggleShuffle
import com.music.bitchord.wear.WearBridge
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import java.security.interfaces.ECPublicKey
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * BitChord Connect on the phone: the desktop app on the same network, as a
 * speaker this phone can send its music to and as a remote that can send its
 * own here. See [ConnectProtocol] for the wire, [PcSpeaker] for the phone
 * driving the desktop.
 *
 * The phone is the side that listens. A WebSocket server runs while the app's
 * process does, advertised over mDNS as [ConnectProtocol.SERVICE_TYPE]; the
 * desktop finds it there, or on its default gateway when this phone *is* the
 * gateway (a hotspot, USB tethering), and dials in.
 *
 * Main thread for everything a listener can see; the sockets run on IO.
 */
object LanConnect {
    private const val TAG = "BitChordConnect"

    /** How often the playhead is compared with what the computer was last told. */
    private const val PUBLISH_TICK_MS = 250L

    /** How far the computer's idea of the playhead may stray before it is corrected. */
    private const val DRIFT_MS = 250L

    /** How long after a desktop is found playing before this phone follows it. */
    private const val FOLLOW_DELAY_MS = 400L

    /** A desktop that is connected right now. */
    data class Peer(
        val id: String,
        val name: String,
        val platform: String,
        val form: String,
        /** What it last said it is playing; null until it says. */
        val state: State? = null,
        /** elapsedRealtime when [state] arrived, to run its playhead on from. */
        val stateAt: Long = 0L,
        val queue: Queue? = null,
        val addons: List<ConnectAddon>? = null,
    ) {
        /** Its playhead now, run on from the last report. */
        fun positionNow(): Long {
            val s = state ?: return 0L
            if (!s.playing || s.buffering) return s.positionMs
            val ran = android.os.SystemClock.elapsedRealtime() - stateAt
            return (s.positionMs + ran).let { if (s.durationMs > 0) it.coerceAtMost(s.durationMs) else it }
        }
    }

    /** A desktop asking to pair; both screens show [code]. */
    data class PairingRequest(val name: String, val platform: String, val form: String, val code: String)

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _pairing = MutableStateFlow<PairingRequest?>(null)
    val pairing: StateFlow<PairingRequest?> = _pairing.asStateFlow()

    private val _paired = MutableStateFlow<List<PairedDevice>>(emptyList())
    val paired: StateFlow<List<PairedDevice>> = _paired.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    /** Whether this phone can be found at all: off, or no secure storage to keep keys in. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _name = MutableStateFlow("")
    val name: StateFlow<String> = _name.asStateFlow()

    /** The desktop the music is on, while this phone is its remote; null while it plays here. */
    private val _speakerPeer = MutableStateFlow<String?>(null)
    val speakerPeer: StateFlow<String?> = _speakerPeer.asStateFlow()

    private val _speakerVolume = MutableStateFlow<Float?>(null)
    /** That desktop's volume, 0..1, while it is the speaker. */
    val speakerVolume: StateFlow<Float?> = _speakerVolume.asStateFlow()

    private lateinit var app: Context
    private var store: ConnectStore? = null
    // Logged rather than thrown: nothing Connect does is worth the app.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.w(TAG, "connect: ${e.message}", e) },
    )
    private val main = Handler(Looper.getMainLooper())

    private var server: EmbeddedServer<*, *>? = null
    private var port = 0
    private var nsdListener: NsdManager.RegistrationListener? = null
    private val sessions = ConcurrentHashMap<String, Session>()
    private var pairingDecision: CompletableDeferred<Boolean>? = null

    private var speaker: PcSpeaker? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = ConnectStore.open(app)
        val s = store
        if (s == null) {
            Log.w(TAG, "no secure storage for pairing keys; Connect stays off")
            return
        }
        _name.value = s.customName ?: ConnectStore.systemName(app)
        _paired.value = s.paired()
        if (s.enabled) start()
    }

    // ---- Settings ---------------------------------------------------------------

    fun setEnabled(on: Boolean) {
        val s = store ?: return
        s.enabled = on
        if (on) start() else stop()
    }

    fun rename(name: String?) {
        val s = store ?: return
        s.customName = name
        _name.value = s.customName ?: ConnectStore.systemName(app)
        sessions.values.forEach { it.send(DeviceInfo(_name.value)) }
        // The advertised name follows: the desktop lists phones by it before pairing.
        if (_enabled.value) {
            unregisterNsd()
            registerNsd()
        }
    }

    fun forget(id: String) {
        val s = store ?: return
        s.forget(id)
        _paired.value = s.paired()
        sessions[id]?.close("forgotten")
    }

    fun acceptPairing() = decidePairing(true)

    fun declinePairing() = decidePairing(false)

    private fun decidePairing(accept: Boolean) {
        pairingDecision?.complete(accept)
    }

    // ---- The speaker: this phone driving a desktop ---------------------------------

    /** Built by the playback service alongside the Cast and watch speakers. */
    fun createSpeaker(
        localPlayer: () -> ExoPlayer?,
        onChanged: () -> Unit,
    ): RemoteSpeaker = PcSpeaker(
        localPlayer = localPlayer,
        send = { peer, message -> sessions[peer]?.send(message) != null },
        notPortable = { peer ->
            val name = _peers.value.firstOrNull { it.id == peer }?.name ?: "PC"
            toast(app.getString(R.string.connect_track_not_portable, name))
        },
        onChanged = {
            val active = speaker?.takeIf { it.active }
            _speakerPeer.value = active?.peerId
            _speakerVolume.value = active?.let { it.deviceVolume / 100f }
            onChanged()
        },
    ).also { speaker = it }

    fun releaseSpeaker() {
        speaker?.takeIf { it.active }?.stop(resumeHere = false)
        speaker = null
        _speakerPeer.value = null
        _speakerVolume.value = null
    }

    /** The output drawer's row for a desktop. Main thread. */
    fun selectPeer(id: String) {
        if (speaker?.peerId == id && speaker?.active == true) return
        // One speaker at a time: a receiver lets go first, and the desktop
        // picks the queue up from where the phone's player is.
        if (CastController.state.value.casting) CastController.disconnect(resumeHere = false)
        com.music.bitchord.playback.dlna.DlnaOutput.leave(resumeHere = true)
        if (WearBridge.watchOutput.value.active) WearBridge.leaveWatchOutput()
        val s = speaker
        if (s == null) {
            // The playback service isn't up (nothing has played yet): wake it
            // and try again once its speaker exists.
            withController { main.post { speaker?.start(id) } }
            return
        }
        s.start(id)
    }

    /**
     * A desktop playing music of its own while this phone is idle: the phone
     * becomes its remote by itself, showing the desktop's track and queue,
     * with nothing sent to it. A moment late, so the queue that follows the
     * report has arrived too.
     */
    private fun followPeerSoon(id: String) {
        main.postDelayed({ followPeer(id) }, FOLLOW_DELAY_MS)
    }

    private fun followPeer(id: String) {
        val peer = _peers.value.firstOrNull { it.id == id } ?: return
        val state = peer.state?.takeIf { it.active && it.playing } ?: return
        if (speaker?.active == true) return
        if (CastController.state.value.casting || WearBridge.watchOutput.value.active) return
        if (com.music.bitchord.data.listentogether.ListenTogether.state.value.inParty) return
        val s = speaker
        if (s == null) {
            // Nothing has played here yet: wake the playback service, and
            // follow once its speaker exists, if the desktop still plays.
            withController {
                main.post {
                    val now = _peers.value.firstOrNull { it.id == id }
                    val st = now?.state?.takeIf { it.active && it.playing } ?: return@post
                    if (speaker?.active != true) speaker?.attach(id, st, now.queue)
                }
            }
            return
        }
        s.attach(id, state, peer.queue)
    }

    /** Take the music back from the desktop onto this phone. */
    fun leavePeer(resumeHere: Boolean = true) {
        speaker?.takeIf { it.active }?.stop(resumeHere)
    }

    fun setPeerVolume(fraction: Float) {
        speaker?.takeIf { it.active }?.setVolume(fraction)
    }

    // ---- Addons --------------------------------------------------------------------

    /** Ask a desktop for its addons; the answer lands on its [Peer.addons]. */
    /**
     * A computer's request for lyrics, answered from this phone's own lookup
     * of the track where there is one (finished, or joined mid-flight) and
     * from a lookup made now, with this phone's sources, where there isn't —
     * either way, one device asks the lyrics servers, not two. Its own later
     * lookup of the same song is then the only repeat, and that is local.
     */
    private suspend fun answerLyrics(from: String, request: LyricsRequest) {
        if (!isPortable(request.id)) return
        val result = runCatching {
            LyricsRepository.recent(request.id)?.let { pending -> runCatching { pending.await() }.getOrNull() }
                ?: LyricsRepository.lyrics(
                    videoId = request.id,
                    title = request.title,
                    artist = request.artist,
                    durationMs = request.durationMs,
                    album = request.album,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
        }.getOrNull()
        val answer = if (result == null || result.lines.isEmpty()) {
            LyricsAnswer(request.id, found = false)
        } else {
            LyricsAnswer(
                id = request.id,
                found = true,
                source = DESKTOP_SOURCE_IDS[result.source],
                label = result.source.label,
                lines = result.lines.map { it.toWire() },
            )
        }
        sessions[from]?.send(answer)
    }

    /** This phone's lyrics sources by the desktop's ids; the two it lacks go by label alone. */
    private val DESKTOP_SOURCE_IDS = mapOf(
        LyricsSource.LRC_RED to "lrc-red",
        LyricsSource.BINI_LYRICS to "bini",
        LyricsSource.BETTER_LYRICS to "better-lyrics",
        LyricsSource.BETTER_LYRICS_PORTATO to "better-lyrics-portato",
        LyricsSource.LYRICS_PLUS to "lyrics-plus",
        LyricsSource.UNISON to "unison",
        LyricsSource.YOUTUBE_TRANSCRIPT to "youtube-captions",
        LyricsSource.YOUTUBE_MUSIC to "youtube-music",
        LyricsSource.KUGOU to "kugou",
        LyricsSource.LRCLIB to "lrclib",
        LyricsSource.GENIUS to "genius",
    )

    private fun LyricLine.toWire(): WireLyricLine = WireLyricLine(
        timeMs = timeMs,
        text = text,
        words = words.map { word ->
            WireLyricWord(
                word.startMs,
                word.endMs,
                word.text,
                word.syllables.map { WireSyllable(it.startMs, it.endMs, it.startChar, it.endChar) },
            )
        },
        sungUntilMs = sungUntilMs,
        background = background?.toWire(),
        alignment = if (alignment == LyricAlignment.End) "end" else "start",
    )

    /**
     * Tells every connected PC that [videoId] was rated here, so its star
     * follows without waiting for a refetch. Called by the places that rate
     * (the player and the notification), never by seeding, so a library load
     * doesn't flood the link; a rollback after YouTube refuses calls it again.
     */
    fun announceLike(videoId: String, status: LikeStatus) {
        if (!isPortable(videoId)) return
        val message = Favorite(videoId, status == LikeStatus.LIKE)
        sessions.values.forEach { it.send(message) }
    }

    fun requestAddons(peerId: String) {
        sessions[peerId]?.send(AddonsRequest)
    }

    /** The phone's own, for a desktop that asks: addons by URL, and modules (which only the phone runs). */
    private fun localAddons(): List<ConnectAddon> =
        com.music.bitchord.data.sources.SourceRegistry.configs.value
            .filter { it.baseUrl.isNotBlank() }
            .mapNotNull { config ->
                val kind = when (config.kind) {
                    com.music.bitchord.data.sources.SourceKind.ADDON -> "addon"
                    com.music.bitchord.data.sources.SourceKind.CUSTOM_MODULE,
                    com.music.bitchord.data.sources.SourceKind.MODULE -> "module"
                    else -> return@mapNotNull null
                }
                val name = config.label.ifBlank { runCatching { java.net.URI(config.baseUrl).host }.getOrNull().orEmpty() }
                ConnectAddon(url = config.baseUrl, name = name.ifBlank { config.kind.label }, kind = kind)
            }

    /** Whether this phone already has the addon at [url]. */
    fun hasAddon(url: String): Boolean = com.music.bitchord.data.sources.SourceRegistry.duplicateOf(url) != null

    /** Adds a desktop's addon here; the auth service gives this phone a token of its own. */
    fun installAddon(addon: ConnectAddon) {
        scope.launch {
            val registry = com.music.bitchord.data.sources.SourceRegistry
            if (registry.duplicateOf(addon.url) != null) return@launch toast(app.getString(R.string.connect_addon_already, addon.name))
            registry.identify(addon.url)
                .onSuccess { config ->
                    withContext(Dispatchers.Main) { registry.add(config) }
                    toast(app.getString(R.string.connect_addon_added, addon.name))
                }
                .onFailure { toast(app.getString(R.string.connect_addon_failed, addon.name)) }
        }
    }

    // ---- Server ---------------------------------------------------------------------

    private fun start() {
        if (server != null) return
        _enabled.value = true
        scope.launch {
            // The default port only if nothing holds it — another BitChord on
            // this phone, say the installed build beside a dev one. CIO binds
            // in a coroutine of its own after start() returns, so a taken port
            // never reaches the runCatching below: it crashed the app instead
            // of falling back to a port of the system's choosing.
            val candidates = listOf(ConnectProtocol.DEFAULT_PORT).filter(::portFree) + 0
            val started = candidates.firstNotNullOfOrNull { candidate ->
                runCatching {
                    embeddedServer(CIO, port = candidate, host = "0.0.0.0") {
                        install(WebSockets) {
                            pingPeriod = 10.seconds
                            timeout = 25.seconds
                            maxFrameSize = 2L * 1024 * 1024
                        }
                        routing {
                            webSocket(ConnectProtocol.PATH) {
                                // A desktop scanning the network says hello and hangs up;
                                // a dropped link mid-handshake is not worth a stack trace.
                                runCatching { handle(this) }
                                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Log.d(TAG, "session ended: ${it.message}") }
                            }
                        }
                    }.also { it.start(wait = false) }
                }.onFailure { Log.w(TAG, "port $candidate: ${it.message}") }.getOrNull()
            }
            if (started == null) {
                _enabled.value = false
                return@launch
            }
            server = started
            port = started.engine.resolvedConnectors().firstOrNull()?.port ?: ConnectProtocol.DEFAULT_PORT
            Log.i(TAG, "listening on $port")
            withContext(Dispatchers.Main) { registerNsd() }
        }
    }

    /** Whether [port] can be listened on right now. */
    private fun portFree(port: Int): Boolean = runCatching {
        java.net.ServerSocket().use { it.bind(java.net.InetSocketAddress(port)) }
    }.isSuccess

    private fun stop() {
        _enabled.value = false
        unregisterNsd()
        sessions.values.forEach { it.close("off") }
        val s = server
        server = null
        scope.launch { s?.stop(500, 1500) }
        main.post { leavePeer(resumeHere = false) }
    }

    private fun registerNsd() {
        if (nsdListener != null || port == 0) return
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = _name.value.ifBlank { "BitChord" }
            serviceType = ConnectProtocol.SERVICE_TYPE
            setPort(this@LanConnect.port)
            setAttribute("id", store?.deviceId)
            setAttribute("v", ConnectProtocol.VERSION.toString())
            setAttribute("platform", "android")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "advertised as ${info.serviceName}")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "mDNS registration failed: $error")
                if (nsdListener === this) nsdListener = null
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        nsdListener = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { nsdListener = null; Log.w(TAG, "mDNS: ${it.message}") }
    }

    private fun unregisterNsd() {
        val listener = nsdListener ?: return
        nsdListener = null
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        runCatching { nsd.unregisterService(listener) }
    }

    // ---- One connection ---------------------------------------------------------------

    private suspend fun handle(ws: DefaultWebSocketServerSession) {
        val s = store ?: return ws.close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "off"))
        val hello = (ws.incoming.receive() as? Frame.Text)?.let { decode(it.readText()) } as? Hello
            ?: return ws.close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "hello"))
        if (hello.v != ConnectProtocol.VERSION) {
            ws.sendText(ConnectError("version", "BitChord ${BuildConfig.VERSION_NAME} speaks Connect v${ConnectProtocol.VERSION}"))
            return ws.close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "version"))
        }
        val clientNonce = Base64.decode(hello.nonce, Base64.NO_WRAP)
        val serverNonce = ConnectCrypto.nonce()
        val known = s.keyOf(hello.id)
        ws.sendText(
            Hello(
                id = s.deviceId,
                name = _name.value,
                platform = "android",
                form = form(),
                app = BuildConfig.VERSION_NAME,
                nonce = Base64.encodeToString(serverNonce, Base64.NO_WRAP),
                known = known != null,
            ),
        )

        // A paired dialler opens with its sealed Ready, which proves it holds
        // the key; a new one opens with a PairOffer, and says Ready (sealed)
        // only after this phone's listener accepted and this side said it first.
        when (val next = ws.incoming.receive()) {
            is Frame.Binary -> {
                val key = known ?: run {
                    ws.sendText(ConnectError("unpaired"))
                    return ws.close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "unpaired"))
                }
                val channel = channelFor(key, clientNonce, serverNonce)
                val ready = channel.open(next.readBytes())?.let { decode(it.decodeToString()) } as? Ready
                if (ready == null) {
                    // The dialler's key isn't ours any more (it forgot us, or we it).
                    ws.sendText(ConnectError("unpaired"))
                    return ws.close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "unpaired"))
                }
                val session = Session(hello, ws, channel)
                session.send(Ready(_name.value))
                session.run(ready = true)
            }
            is Frame.Text -> {
                val offer = decode(next.readText()) as? PairOffer
                    ?: return ws.close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "pair"))
                val key = pair(ws, s, hello, clientNonce, serverNonce, offer) ?: return
                val session = Session(hello, ws, channelFor(key, clientNonce, serverNonce))
                session.send(Ready(_name.value))
                session.run(ready = false)
            }
            else -> Unit
        }
    }

    private fun channelFor(key: ByteArray, clientNonce: ByteArray, serverNonce: ByteArray): ConnectCrypto.Channel {
        val (c2s, s2c) = ConnectCrypto.sessionKeys(key, clientNonce, serverNonce)
        return ConnectCrypto.Channel(sendKey = s2c, receiveKey = c2s)
    }

    /** Runs the code comparison; the key on acceptance, null (and closed) otherwise. */
    private suspend fun pair(
        ws: DefaultWebSocketServerSession,
        s: ConnectStore,
        hello: Hello,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        offer: PairOffer,
    ): ByteArray? {
        if (pairingDecision != null) {
            ws.sendText(ConnectError("busy"))
            ws.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "busy"))
            return null
        }
        val decision = CompletableDeferred<Boolean>()
        pairingDecision = decision
        try {
            val own = ConnectCrypto.generateKeyPair()
            val ownPub = ConnectCrypto.encodePublic(own.public as ECPublicKey)
            val clientPub = Base64.decode(offer.pub, Base64.NO_WRAP)
            val peer = runCatching { ConnectCrypto.decodePublic(clientPub, own.public as ECPublicKey) }.getOrNull()
                ?: run { ws.close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "key")); return null }
            ws.sendText(PairOffer(Base64.encodeToString(ownPub, Base64.NO_WRAP)))
            val shared = ConnectCrypto.agree(own, peer)
            val transcript = ConnectCrypto.transcript(hello.id, s.deviceId, clientNonce, serverNonce, clientPub, ownPub)
            _pairing.value = PairingRequest(hello.name, hello.platform, hello.form, ConnectCrypto.pairingCode(shared, transcript))
            val accepted = withTimeoutOrNull(90_000) { decision.await() } == true
            if (!accepted) {
                ws.sendText(ConnectError("declined"))
                ws.close(CloseReason(CloseReason.Codes.NORMAL, "declined"))
                return null
            }
            val key = ConnectCrypto.pairingKey(shared, transcript)
            s.remember(
                PairedDevice(
                    id = hello.id,
                    name = hello.name,
                    platform = hello.platform,
                    form = hello.form,
                    key = Base64.encodeToString(key, Base64.NO_WRAP),
                    pairedAt = System.currentTimeMillis(),
                ),
            )
            _paired.value = s.paired()
            return key
        } finally {
            _pairing.value = null
            pairingDecision = null
        }
    }

    private class Session(
        val hello: Hello,
        val ws: DefaultWebSocketServerSession,
        private val channel: ConnectCrypto.Channel,
    ) {
        val id: String get() = hello.id
        private val outbox = Channel<ConnectMessage>(Channel.UNLIMITED)
        private var writer: Job? = null

        fun send(message: ConnectMessage) {
            outbox.trySend(message)
        }

        fun close(reason: String) {
            scope.launch { runCatching { ws.close(CloseReason(CloseReason.Codes.NORMAL, reason)) } }
        }

        /** [ready]: the dialler has proven its key already; otherwise its first sealed frame must be [Ready]. */
        suspend fun run(ready: Boolean) {
            writer = scope.launch {
                for (message in outbox) {
                    val plain = ConnectProtocol.json.encodeToString(ConnectMessage.serializer(), message).toByteArray()
                    runCatching { ws.send(Frame.Binary(true, channel.seal(plain))) }.onFailure { return@launch }
                }
            }
            var registered = false
            if (ready) {
                registered = true
                sessions.put(id, this)?.takeIf { it !== this }?.close("replaced")
                onMain { addPeer(hello) }
            }
            try {
                for (frame in ws.incoming) {
                    if (frame !is Frame.Binary) continue
                    val plain = channel.open(frame.readBytes()) ?: run {
                        // A key that doesn't open this is a key the dialler no
                        // longer has: the pairing is gone on its side.
                        if (!registered) ws.sendText(ConnectError("unpaired"))
                        return
                    }
                    val message = decode(plain.decodeToString()) ?: continue
                    if (!registered) {
                        if (message !is Ready) continue
                        registered = true
                        sessions.put(id, this)?.takeIf { it !== this }?.close("replaced")
                        onMain { addPeer(hello) }
                        continue
                    }
                    onMain { dispatch(id, message) }
                }
            } finally {
                writer?.cancel()
                outbox.close()
                if (registered && sessions.remove(id, this)) onMain { removePeer(id) }
            }
        }
    }

    // ---- Messages --------------------------------------------------------------------

    private fun addPeer(hello: Hello) {
        val name = store?.find(hello.id)?.name ?: hello.name
        _peers.update { list -> list.filterNot { it.id == hello.id } + Peer(hello.id, name, hello.platform, hello.form) }
        sessions[hello.id]?.send(AddonsRequest)
        // The desktop reports its state only when it changes (or every 15 s),
        // and its queue only when that changes: asked now, so a phone that
        // just connected can follow what plays there straight away.
        sessions[hello.id]?.send(Control("sync"))
        startPublishing()
    }

    private fun removePeer(id: String) {
        _peers.update { list -> list.filterNot { it.id == id } }
        if (speaker?.peerId == id && speaker?.active == true) speaker?.onPeerGone()
        if (_peers.value.isEmpty()) stopPublishing()
    }

    private fun updatePeer(id: String, change: (Peer) -> Peer) {
        _peers.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    private fun dispatch(from: String, message: ConnectMessage) {
        when (message) {
            is State -> {
                val before = _peers.value.firstOrNull { it.id == from }?.state
                updatePeer(from) { it.copy(state = message, stateAt = android.os.SystemClock.elapsedRealtime()) }
                speaker?.takeIf { it.peerId == from }?.onState(message)
                // Just found playing, or just started: follow it. Only on the
                // change, so taking the music back here isn't undone by the
                // desktop's next report.
                val wasPlaying = before?.active == true && before.playing
                if (message.active && message.playing && !wasPlaying) followPeerSoon(from)
            }
            is Queue -> {
                updatePeer(from) { it.copy(queue = message) }
                speaker?.takeIf { it.peerId == from }?.onQueue(message)
            }
            is Load -> receiveLoad(from, message)
            is Control -> receiveControl(message)
            is Release -> {
                // The desktop took the music back from this phone.
                if (speaker?.peerId != from || speaker?.active != true) withController { it.pause() }
            }
            is DeviceInfo -> {
                store?.rename(from, message.name)
                _paired.value = store?.paired().orEmpty()
                updatePeer(from) { it.copy(name = message.name) }
            }
            AddonsRequest -> sessions[from]?.send(Addons(localAddons()))
            is Addons -> updatePeer(from) { it.copy(addons = message.addons) }
            is ConnectError -> speaker?.takeIf { it.peerId == from }?.onError(message)
            is Ping -> sessions[from]?.send(Pong(message.at))
            is LyricsRequest -> scope.launch { answerLyrics(from, message) }
            // The other device already told YouTube; this only repaints.
            is Favorite -> if (isPortable(message.id)) {
                LikeState.set(message.id, if (message.liked) LikeStatus.LIKE else LikeStatus.INDIFFERENT)
            }
            else -> Unit
        }
    }

    /** A desktop handing its music to this phone. */
    private fun receiveLoad(from: String, load: Load) {
        if (speaker?.active == true) speaker?.stop(resumeHere = false)
        if (CastController.state.value.casting) CastController.disconnect(resumeHere = false)
        com.music.bitchord.playback.dlna.DlnaOutput.leave(resumeHere = true)
        if (WearBridge.watchOutput.value.active) WearBridge.leaveWatchOutput()
        val songs = load.tracks.map { it.toSong() }
        if (songs.isEmpty()) return
        val name = _peers.value.firstOrNull { it.id == from }?.name
        withController { c ->
            scope.launch(Dispatchers.Main) {
                c.repeatMode = Repeat.toPlayer(load.repeat)
                c.playSongs(songs, load.index.coerceIn(songs.indices))
                c.seekTo(c.currentMediaItemIndex, load.positionMs.coerceAtLeast(0L))
                if (!load.playing) c.pause()
                publishNow()
                if (name != null) toast(app.getString(R.string.connect_now_playing_here, name))
            }
        }
    }

    /** A desktop acting as this phone's remote. */
    private fun receiveControl(control: Control) {
        if (control.action == "volume") {
            control.volume?.let(::setLocalVolume)
            publishNow()
            return
        }
        if (control.action == "autoplay") {
            // Through the service, as the phone's own toggle goes: it adds or
            // drops the suggested tracks along with the setting.
            val on = control.autoplay ?: return
            if (AppSettings.autoplay.value != on) withController { it.toggleAutoplay() }
            return
        }
        withController { c ->
            when (control.action) {
                "play" -> {
                    if (c.playbackState == Player.STATE_IDLE) c.prepare()
                    if (c.playbackState == Player.STATE_ENDED) c.seekTo(0L)
                    c.play()
                }
                "pause" -> c.pause()
                "stop" -> c.pause()
                "seek" -> control.positionMs?.let { c.seekTo(it.coerceAtLeast(0L)) }
                "next" -> c.seekToNextMediaItem()
                "previous" -> c.seekToPrevious()
                "repeat" -> c.repeatMode = Repeat.toPlayer(control.repeat)
                "shuffle" -> control.shuffle?.let { on ->
                    if (QueueShuffle.enabled.value != on) c.toggleShuffle()
                }
                "jump" -> {
                    val wanted = control.index?.let { windowStart + it }
                    val at = when {
                        wanted != null && wanted in 0 until c.mediaItemCount &&
                            c.getMediaItemAt(wanted).mediaId == control.id -> wanted
                        else -> (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == control.id }
                    }
                    if (at != null) {
                        c.seekTo(at, 0L)
                        c.play()
                    }
                }
            }
            main.postDelayed(::publishNow, 150)
        }
    }

    // ---- Publishing this phone's playback -------------------------------------------------

    private var controller: MediaController? = null
    private var connecting = false
    private val waiting = mutableListOf<(MediaController) -> Unit>()
    private var publisher: Job? = null
    private var lastSent: State? = null
    private var lastSentAt = 0L
    private var lastQueueIds: List<String>? = null
    /** Where the last [Queue] sent starts in the player's queue. */
    private var windowStart = 0

    /** The session's own controller, connecting (and so starting the service) if it has to. Main thread. */
    private fun withController(block: (MediaController) -> Unit) {
        controller?.takeIf { it.isConnected }?.let { return block(it) }
        waiting += block
        if (connecting) return
        connecting = true
        scope.launch(Dispatchers.Main) {
            val c = runCatching {
                MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
                    .setApplicationLooper(Looper.getMainLooper())
                    .buildAsync()
                    .await()
            }.getOrNull()
            connecting = false
            controller = c
            c?.addListener(playerEvents)
            val pending = waiting.toList()
            waiting.clear()
            if (c != null) pending.forEach { it(c) }
        }
    }

    /**
     * Anything that moves the playhead other than time passing — a seek, a
     * track change, an automix or crossfade handing over to the next track
     * part-way in, a mix position jump — is sent the moment it happens, so the
     * other device's bar jumps with this one's instead of a tick later.
     */
    private val playerEvents = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = publishSoon()

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = publishSoon()
        override fun onIsPlayingChanged(isPlaying: Boolean) = publishSoon()
        override fun onPlaybackStateChanged(playbackState: Int) = publishSoon()
    }

    private var publishQueued = false

    /** Coalesces a burst of player events (a transition fires several) into one frame. */
    private fun publishSoon() {
        if (publishQueued || sessions.isEmpty()) return
        publishQueued = true
        main.postDelayed({
            publishQueued = false
            publish(force = true)
        }, 40)
    }

    private fun startPublishing() {
        if (publisher?.isActive == true) return
        lastSent = null
        lastQueueIds = null
        withController { }
        publisher = scope.launch(Dispatchers.Main) {
            var tick = 0
            while (isActive) {
                // The playhead is checked four times a second; the queue,
                // which only changes on an event, once a second.
                publish(force = false, queue = tick++ % 4 == 0)
                delay(PUBLISH_TICK_MS)
            }
        }
        autoplayWatch?.cancel()
        autoplayWatch = scope.launch(Dispatchers.Main) {
            // Changed here (the player, the notification, a setting): the
            // computer follows. The first value is where things stand, not a change.
            var first = true
            AppSettings.autoplay.collect { on ->
                if (first) {
                    first = false
                } else {
                    sessions.values.forEach { it.send(Control("autoplay", autoplay = on)) }
                }
            }
        }
    }

    private var autoplayWatch: Job? = null

    private fun stopPublishing() {
        publisher?.cancel()
        publisher = null
        autoplayWatch?.cancel()
        autoplayWatch = null
        if (speaker?.active != true) {
            controller?.removeListener(playerEvents)
            controller?.release()
            controller = null
        }
    }

    private fun publishNow() = publish(force = true)

    private fun publish(force: Boolean, queue: Boolean = true) {
        val c = controller?.takeIf { it.isConnected } ?: return
        if (sessions.isEmpty()) return
        val remote = speaker?.active == true || CastController.state.value.casting || WearBridge.watchOutput.value.active
        val item = c.currentMediaItem
        val now = android.os.SystemClock.elapsedRealtime()
        val state = State(
            active = !remote && item != null,
            playing = !remote && c.playWhenReady && c.playbackState != Player.STATE_ENDED,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            ended = c.playbackState == Player.STATE_ENDED,
            track = item?.toSong()?.toConnect(),
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = c.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L,
            volume = localVolume(),
            repeat = Repeat.fromPlayer(c.repeatMode),
            shuffle = QueueShuffle.enabled.value,
            rate = c.playbackParameters.speed,
        )
        val previous = lastSent
        val expected = previous?.let {
            if (it.playing && !it.buffering) it.positionMs + ((now - lastSentAt) * it.rate).toLong() else it.positionMs
        }
        val changed = previous == null ||
            previous.copy(positionMs = 0, durationMs = 0) != state.copy(positionMs = 0, durationMs = 0) ||
            kotlin.math.abs((expected ?: 0) - state.positionMs) > DRIFT_MS ||
            previous.durationMs != state.durationMs ||
            now - lastSentAt > 15_000
        if (force || changed) {
            lastSent = state
            lastSentAt = now
            sessions.values.forEach { it.send(state) }
        }

        // The queue, when its window moved or changed.
        if (!queue && !force) return
        val count = c.mediaItemCount
        val current = c.currentMediaItemIndex
        if (count == 0 || current < 0 || remote) {
            if (lastQueueIds != emptyList<String>() && !remote) {
                lastQueueIds = emptyList()
                sessions.values.forEach { it.send(Queue(emptyList(), 0)) }
            }
            return
        }
        val start = (current - ConnectProtocol.QUEUE_BEHIND).coerceAtLeast(0)
        val end = (current + ConnectProtocol.QUEUE_AHEAD).coerceAtMost(count - 1)
        val items = (start..end).map { c.getMediaItemAt(it) }
        val ids = items.map { it.mediaId } + "@${current - start}"
        if (ids != lastQueueIds || force) {
            lastQueueIds = ids
            windowStart = start
            val queue = Queue(items.map { it.toSong().toConnect() }, current - start)
            sessions.values.forEach { it.send(queue) }
        }
    }

    private fun localVolume(): Float {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 1f
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }

    private fun setLocalVolume(fraction: Float) {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (fraction.coerceIn(0f, 1f) * max).let(Math::round), 0)
    }

    // ---- Helpers -------------------------------------------------------------------------

    private fun form(): String =
        if (app.resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"

    private fun decode(text: String): ConnectMessage? =
        runCatching { ConnectProtocol.json.decodeFromString(ConnectMessage.serializer(), text) }
            .onFailure { Log.d(TAG, "unreadable frame: ${it.message}") }
            .getOrNull()

    private suspend fun DefaultWebSocketServerSession.sendText(message: ConnectMessage) {
        send(Frame.Text(ConnectProtocol.json.encodeToString(ConnectMessage.serializer(), message)))
    }

    private fun onMain(block: () -> Unit) {
        main.post(block)
    }

    internal fun toast(message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }
}

/** What a desktop needs to find and show one of this phone's tracks. */
internal fun Song.toConnect() = ConnectTrack(
    id = videoId,
    title = title,
    artist = artist,
    artistId = artistId,
    album = albumName,
    albumId = albumId,
    durationMs = durationText?.let(::parseDurationMs),
    thumbnail = thumbnailUrl,
    explicit = isExplicit == true,
    video = isVideo,
)

internal fun ConnectTrack.toSong() = Song(
    videoId = id,
    title = title,
    artist = artist,
    thumbnailUrl = thumbnail,
    durationText = durationMs?.let(::formatDuration),
    artistId = artistId,
    albumId = albumId,
    albumName = album,
    isVideo = video,
    isExplicit = explicit,
)

/** "3:45" or "1:02:03" to milliseconds. */
internal fun parseDurationMs(text: String): Long? {
    val parts = text.trim().split(':').map { it.toLongOrNull() ?: return null }
    if (parts.isEmpty() || parts.size > 3) return null
    return parts.fold(0L) { acc, n -> acc * 60 + n } * 1000
}

internal fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** A YouTube video id: the only kind of track the desktop app can play by itself. */
internal fun isPortable(id: String): Boolean = Regex("^[A-Za-z0-9_-]{11}$").matches(id)
