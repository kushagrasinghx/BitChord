package com.music.bitchord.playback.split

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

enum class EarSide {
    LEFT,
    RIGHT,
    ;

    fun opposite(): EarSide = if (this == LEFT) RIGHT else LEFT
}

@Serializable
data class SplitTrack(
    val id: String,
    val title: String,
    val artist: String = "",
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
    val uri: String,
    val isLocal: Boolean = false,
) {
    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(artworkUrl?.takeIf { it.isNotBlank() }?.toUri())
                .build(),
        )
        .build()
}

data class SplitEarbudState(
    val enabled: Boolean = false,
    val hostSide: EarSide = EarSide.LEFT,
    val hostVolume: Float = 1.0f,
    val friendVolume: Float = 1.0f,
    val serverPort: Int = 0,
    val joinToken: String = "",
    val primaryUrl: String? = null,
    val alternateUrls: List<String> = emptyList(),
    val friendConnectedCount: Int = 0,
    val friendTrack: SplitTrack? = null,
    val friendQueue: List<SplitTrack> = emptyList(),
    val friendQueueIndex: Int = -1,
    val friendPlaying: Boolean = false,
    val friendBuffering: Boolean = false,
    val friendPositionMs: Long = 0L,
    val friendDurationMs: Long = 0L,
    val friendError: String? = null,
    val hostSongTitle: String? = null,
    val hostSongArtist: String? = null,
    val hostPlaying: Boolean = false,
) {
    val friendSide: EarSide get() = hostSide.opposite()
}

interface SplitPlaybackBridge {
    fun onSplitConfigChanged(
        enabled: Boolean,
        hostSide: EarSide,
        hostVolume: Float,
        friendVolume: Float,
    )

    fun playFriendQueue(tracks: List<SplitTrack>, startIndex: Int)

    fun appendFriendTrack(track: SplitTrack)

    fun sendFriendControl(action: String, positionMs: Long? = null, index: Int? = null)

    fun removeFriendTrack(index: Int)

    fun clearFriendQueue()
}

/**
 * Coordinates **Split Earbud Mode** (two-phone relay over local Wi-Fi / Hotspot).
 *
 * Host's audio plays strictly in one ear ([EarSide.LEFT] by default) via the normal
 * BitChord session players, while Friend's audio plays strictly in the opposite ear
 * via a dedicated non-focus-stealing player in `PlaybackService`, controlled from a
 * zero-install mobile web remote served by [SplitRelayServer].
 */
object SplitEarbudRelay {
    private const val TOKEN_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val TOKEN_LEN = 6
    private const val UPLOAD_SUBDIR = "split_relay"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val random = SecureRandom()

    private val _state = MutableStateFlow(SplitEarbudState())
    val state: StateFlow<SplitEarbudState> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var bridge: SplitPlaybackBridge? = null

    @Volatile
    private var server: SplitRelayServer? = null

    init {
        BitPerfectOutput.bypassForSplitEarbud = { _state.value.enabled }
    }

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun attachBridge(playbackBridge: SplitPlaybackBridge) {
        bridge = playbackBridge
        val s = _state.value
        main.post {
            bridge?.onSplitConfigChanged(s.enabled, s.hostSide, s.hostVolume, s.friendVolume)
        }
    }

    fun detachBridge(playbackBridge: SplitPlaybackBridge) {
        if (bridge === playbackBridge) {
            bridge = null
        }
    }

    fun uploadDir(context: Context): File =
        File(context.cacheDir, UPLOAD_SUBDIR).apply { mkdirs() }

    fun setEnabled(enabled: Boolean, context: Context? = null) {
        context?.applicationContext?.let { appContext = it }
        val app = appContext
        if (enabled) {
            if (_state.value.enabled && server != null) {
                refreshAddresses()
                return
            }
            val token = _state.value.joinToken.ifBlank { generateToken() }
            _state.update {
                it.copy(
                    enabled = true,
                    joinToken = token,
                    friendError = null,
                )
            }
            notifyConfigChanged()
            if (app != null) {
                startServer(app, token)
            }
        } else {
            val prev = _state.value
            if (!prev.enabled && server == null) return
            _state.update {
                SplitEarbudState(
                    enabled = false,
                    hostSide = it.hostSide,
                    hostVolume = it.hostVolume,
                    friendVolume = it.friendVolume,
                    hostSongTitle = it.hostSongTitle,
                    hostSongArtist = it.hostSongArtist,
                    hostPlaying = it.hostPlaying,
                )
            }
            notifyConfigChanged()
            stopServer()
            if (app != null) {
                scope.launch { cleanupUploadDir(app) }
            }
        }
    }

    fun swapSides() {
        _state.update { it.copy(hostSide = it.hostSide.opposite()) }
        notifyConfigChanged()
        broadcastRemoteState()
    }

    fun setHostSide(side: EarSide) {
        if (_state.value.hostSide == side) return
        _state.update { it.copy(hostSide = side) }
        notifyConfigChanged()
        broadcastRemoteState()
    }

    fun setHostVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { it.copy(hostVolume = clamped) }
        notifyConfigChanged()
    }

    fun setFriendVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { it.copy(friendVolume = clamped) }
        notifyConfigChanged()
        broadcastRemoteState()
    }

    fun refreshAddresses() {
        val port = server?.port ?: _state.value.serverPort
        val token = _state.value.joinToken
        if (port <= 0 || token.isBlank()) return
        scope.launch {
            val urls = buildJoinUrls(port, token)
            _state.update {
                it.copy(
                    serverPort = port,
                    primaryUrl = urls.firstOrNull(),
                    alternateUrls = urls.drop(1),
                )
            }
        }
    }

    fun playTrackNow(track: SplitTrack) {
        if (!_state.value.enabled) return
        val updated = _state.value.friendQueue.toMutableList()
        val existingIdx = updated.indexOfFirst { it.id == track.id && it.uri == track.uri }
        val targetIndex = if (existingIdx >= 0) {
            updated[existingIdx] = track
            existingIdx
        } else {
            val insertAt = (_state.value.friendQueueIndex + 1).coerceIn(0, updated.size)
            updated.add(insertAt, track)
            insertAt
        }
        _state.update {
            it.copy(
                friendQueue = updated,
                friendQueueIndex = targetIndex,
                friendTrack = track,
                friendError = null,
            )
        }
        main.post { bridge?.playFriendQueue(updated, targetIndex) }
        broadcastRemoteState()
    }

    fun enqueueTrack(track: SplitTrack) {
        if (!_state.value.enabled) return
        val current = _state.value.friendQueue
        if (current.isEmpty()) {
            playTrackNow(track)
            return
        }
        val updated = current + track
        _state.update { it.copy(friendQueue = updated, friendError = null) }
        main.post { bridge?.appendFriendTrack(track) }
        broadcastRemoteState()
    }

    fun removeFromQueue(index: Int) {
        val current = _state.value.friendQueue
        if (index !in current.indices) return
        val removed = current[index]
        val updated = current.toMutableList().apply { removeAt(index) }
        val prevIdx = _state.value.friendQueueIndex
        val nextIdx = when {
            updated.isEmpty() -> -1
            index < prevIdx -> prevIdx - 1
            index == prevIdx -> prevIdx.coerceAtMost(updated.lastIndex)
            else -> prevIdx
        }
        _state.update {
            it.copy(
                friendQueue = updated,
                friendQueueIndex = nextIdx,
                friendTrack = updated.getOrNull(nextIdx),
            )
        }
        main.post { bridge?.removeFriendTrack(index) }
        if (removed.isLocal && updated.none { it.uri == removed.uri }) {
            deleteLocalUri(removed.uri)
        }
        broadcastRemoteState()
    }

    fun clearFriendQueue() {
        val previous = _state.value.friendQueue
        _state.update {
            it.copy(
                friendQueue = emptyList(),
                friendQueueIndex = -1,
                friendTrack = null,
                friendPlaying = false,
                friendBuffering = false,
                friendPositionMs = 0L,
                friendDurationMs = 0L,
                friendError = null,
            )
        }
        main.post { bridge?.clearFriendQueue() }
        previous.filter { it.isLocal }.forEach { deleteLocalUri(it.uri) }
        broadcastRemoteState()
    }

    fun toggleFriendPlayPause() = sendFriendControl("toggle")

    fun sendFriendControl(action: String, positionMs: Long? = null, index: Int? = null) {
        if (!_state.value.enabled) return
        main.post { bridge?.sendFriendControl(action, positionMs, index) }
    }

    // ---- Updates from PlaybackService ----------------------------------------------------

    fun updateHostPlayback(title: String?, artist: String?, playing: Boolean) {
        val prev = _state.value
        if (prev.hostSongTitle == title && prev.hostSongArtist == artist && prev.hostPlaying == playing) {
            return
        }
        _state.update {
            it.copy(
                hostSongTitle = title,
                hostSongArtist = artist,
                hostPlaying = playing,
            )
        }
        if (prev.enabled) broadcastRemoteState()
    }

    fun updateFriendPlayback(
        queueIndex: Int,
        playing: Boolean,
        buffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        error: String?,
    ) {
        _state.update { current ->
            val track = current.friendQueue.getOrNull(queueIndex) ?: current.friendTrack
            current.copy(
                friendQueueIndex = if (queueIndex >= 0) queueIndex else current.friendQueueIndex,
                friendTrack = track,
                friendPlaying = playing,
                friendBuffering = buffering,
                friendPositionMs = positionMs.coerceAtLeast(0L),
                friendDurationMs = durationMs.coerceAtLeast(0L),
                friendError = error,
            )
        }
        broadcastRemoteState()
    }

    internal fun updateRemoteClientsCount(count: Int) {
        _state.update { it.copy(friendConnectedCount = count.coerceAtLeast(0)) }
    }

    private fun notifyConfigChanged() {
        val s = _state.value
        main.post {
            bridge?.onSplitConfigChanged(s.enabled, s.hostSide, s.hostVolume, s.friendVolume)
        }
    }

    private fun startServer(context: Context, token: String) {
        scope.launch {
            if (server != null) return@launch
            val created = SplitRelayServer(context, token)
            if (created.start()) {
                server = created
                val urls = buildJoinUrls(created.port, token)
                _state.update {
                    it.copy(
                        serverPort = created.port,
                        primaryUrl = urls.firstOrNull(),
                        alternateUrls = urls.drop(1),
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        enabled = false,
                        friendError = "Could not start local relay server",
                    )
                }
                notifyConfigChanged()
            }
        }
    }

    private fun stopServer() {
        val current = server ?: return
        server = null
        scope.launch { current.stop() }
    }

    private fun broadcastRemoteState() {
        server?.broadcastState(_state.value)
    }

    private fun cleanupUploadDir(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, UPLOAD_SUBDIR)
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    private fun deleteLocalUri(uri: String) {
        scope.launch {
            runCatching {
                val parsed = Uri.parse(uri)
                if (parsed.scheme == "file") {
                    parsed.path?.let { File(it).delete() }
                }
            }
        }
    }

    private fun generateToken(): String =
        buildString(TOKEN_LEN) {
            repeat(TOKEN_LEN) {
                append(TOKEN_CHARS[random.nextInt(TOKEN_CHARS.length)])
            }
        }

    /**
     * Collects candidate local IPv4 HTTP URLs for the phone, prioritizing Wi-Fi
     * hotspot AP interfaces (`ap*`, `swlan*`, `192.168.43.1`, `192.168.*.*`) over
     * cellular or loopback interfaces.
     */
    internal fun buildJoinUrls(port: Int, token: String): List<String> {
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val ifaceName = iface.name.lowercase()
                // Skip cellular rmnet/ccmni/tun/vpn interfaces that aren't reachable on LAN/hotspot.
                if (ifaceName.startsWith("rmnet") ||
                    ifaceName.startsWith("ccmni") ||
                    ifaceName.startsWith("pdp") ||
                    ifaceName.startsWith("tun") ||
                    ifaceName.startsWith("ppp")
                ) {
                    continue
                }
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            ip == "192.168.43.1" -> 0 // Classic Android hotspot gateway
                            ifaceName.startsWith("ap") || ifaceName.startsWith("swlan") -> 1
                            ifaceName.startsWith("wlan") -> 2
                            ip.startsWith("192.168.") -> 3
                            else -> 4
                        }
                        candidates += priority to "http://$ip:$port/?t=$token"
                    }
                }
            }
        }
        return candidates
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
    }
}
