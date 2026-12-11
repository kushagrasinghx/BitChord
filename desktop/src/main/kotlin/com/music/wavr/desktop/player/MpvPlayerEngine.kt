package com.music.wavr.desktop.player

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.QueueBuilder
import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong

enum class DesktopRepeatMode { OFF, ALL, ONE }

data class DesktopPlaybackState(
    val currentTrack: Song? = null,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 85,
    val isMuted: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: DesktopRepeatMode = DesktopRepeatMode.OFF,
    val videoMode: Boolean = false,
    val mpvStatus: MpvStatus = MpvStatus(false, null, null, "Checking mpv..."),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Desktop playback engine powered by `mpv` JSON IPC + `:shared`'s [StreamResolver] and [QueueBuilder].
 * Updates both [state] and `:sharedUi`'s [playbackPosition] so word-synced lyrics run smoothly at 60fps.
 */
class MpvPlayerEngine(
    private val onTrackStarted: (Song) -> Unit = {},
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(DesktopPlaybackState())
    val state: StateFlow<DesktopPlaybackState> = _state.asStateFlow()

    /** Shared playhead read by `:sharedUi`'s [com.music.bitchord.ui.player.SyncedLyricsPanel]. */
    val playbackPosition = PlaybackPosition()

    private var process: Process? = null
    private var ipc: MpvIpcClient? = null
    private var ipcFile: File? = null
    private var loadJob: Job? = null
    private var radioJob: Job? = null
    private var customMpvPath: String = ""
    private var autoplayEnabled: Boolean = true
    private var gaplessEnabled: Boolean = true
    private var currentStreamUrl: String? = null

    fun refreshMpvStatus(customPath: String = customMpvPath): MpvStatus {
        customMpvPath = customPath
        val status = MpvDiscovery.discover(customPath)
        _state.update { it.copy(mpvStatus = status) }
        return status
    }

    fun configure(
        customMpvPath: String,
        audioQualityKbps: Int,
        gapless: Boolean,
        autoplay: Boolean,
        videoMode: Boolean,
        volume: Int,
    ) {
        this.customMpvPath = customMpvPath
        this.gaplessEnabled = gapless
        this.autoplayEnabled = autoplay
        StreamResolver.maxKbps = { audioQualityKbps }
        val status = MpvDiscovery.discover(customMpvPath)
        _state.update {
            it.copy(
                mpvStatus = status,
                videoMode = videoMode,
                volume = volume.coerceIn(0, 100),
            )
        }
        ipc?.sendCommand("set_property", "volume", volume.coerceIn(0, 100))
    }

    fun playTracks(tracks: List<Song>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val idx = startIndex.coerceIn(0, tracks.lastIndex)
        _state.update {
            it.copy(
                queue = tracks,
                queueIndex = idx,
                errorMessage = null,
            )
        }
        loadIndex(idx)
    }

    fun playSingle(song: Song) {
        playTracks(listOf(song), 0)
    }

    fun addToQueue(song: Song) {
        _state.update { s ->
            if (s.queue.isEmpty()) {
                s.copy(queue = listOf(song), queueIndex = 0)
            } else {
                s.copy(queue = s.queue + song)
            }
        }
        if (_state.value.currentTrack == null) {
            loadIndex(0)
        }
    }

    fun playNext(song: Song) {
        _state.update { s ->
            if (s.queue.isEmpty() || s.queueIndex < 0) {
                s.copy(queue = listOf(song), queueIndex = 0)
            } else {
                val mutable = s.queue.toMutableList()
                mutable.add((s.queueIndex + 1).coerceAtMost(mutable.size), song)
                s.copy(queue = mutable)
            }
        }
        if (_state.value.currentTrack == null) {
            loadIndex(0)
        }
    }

    fun removeFromQueue(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices) return
        val nextQueue = current.queue.toMutableList().apply { removeAt(index) }
        val nextIdx = when {
            nextQueue.isEmpty() -> -1
            index < current.queueIndex -> current.queueIndex - 1
            index == current.queueIndex -> current.queueIndex.coerceAtMost(nextQueue.lastIndex)
            else -> current.queueIndex
        }
        _state.update { it.copy(queue = nextQueue, queueIndex = nextIdx) }
        if (index == current.queueIndex) {
            if (nextIdx >= 0) loadIndex(nextIdx) else stop()
        }
    }

    fun clearQueue() {
        stop()
        _state.update { it.copy(queue = emptyList(), queueIndex = -1, currentTrack = null) }
    }

    fun jumpToQueueIndex(index: Int) {
        if (index in _state.value.queue.indices) {
            loadIndex(index)
        }
    }

    fun togglePlayPause() {
        val s = _state.value
        if (s.currentTrack == null && s.queue.isNotEmpty()) {
            loadIndex(s.queueIndex.coerceAtLeast(0))
            return
        }
        val activeIpc = ipc
        if (activeIpc != null && activeIpc.connected) {
            val nextPause = s.isPlaying
            activeIpc.sendCommand("set_property", "pause", nextPause)
            _state.update { it.copy(isPlaying = !nextPause) }
            playbackPosition.report(_state.value.positionMs, System.nanoTime(), !nextPause)
        } else if (s.currentTrack != null) {
            loadIndex(s.queueIndex.coerceAtLeast(0))
        }
    }

    fun next() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val nextIdx = when {
            s.repeatMode == DesktopRepeatMode.ONE -> s.queueIndex.coerceAtLeast(0)
            s.shuffleEnabled && s.queue.size > 1 -> {
                val choices = s.queue.indices.filter { it != s.queueIndex }
                choices.random()
            }
            s.queueIndex + 1 < s.queue.size -> s.queueIndex + 1
            s.repeatMode == DesktopRepeatMode.ALL -> 0
            else -> {
                // Reached end of queue; try extending with YouTube Music radio if enabled
                val seed = s.currentTrack
                if (autoplayEnabled && seed != null) {
                    extendQueueWithRadioAndPlay(seed)
                } else {
                    _state.update { it.copy(isPlaying = false) }
                }
                return
            }
        }
        loadIndex(nextIdx)
    }

    fun previous() {
        val s = _state.value
        if (s.positionMs > 4_000L) {
            seekTo(0L)
            return
        }
        if (s.queue.isEmpty()) return
        val prevIdx = when {
            s.queueIndex > 0 -> s.queueIndex - 1
            s.repeatMode == DesktopRepeatMode.ALL -> s.queue.lastIndex
            else -> 0
        }
        loadIndex(prevIdx)
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        playbackPosition.seeks += 1
        playbackPosition.advancing = false
        playbackPosition.report(clamped, System.nanoTime(), _state.value.isPlaying)
        _state.update { it.copy(positionMs = clamped) }
        ipc?.sendCommand("seek", clamped / 1000.0, "absolute")
    }

    fun seekRelative(deltaMs: Long) {
        val target = (_state.value.positionMs + deltaMs).coerceIn(0L, _state.value.durationMs.coerceAtLeast(1L))
        seekTo(target)
    }

    fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        _state.update { it.copy(volume = clamped, isMuted = clamped == 0) }
        ipc?.sendCommand("set_property", "volume", clamped)
        ipc?.sendCommand("set_property", "mute", clamped == 0)
    }

    fun toggleMute() {
        val nextMuted = !_state.value.isMuted
        _state.update { it.copy(isMuted = nextMuted) }
        ipc?.sendCommand("set_property", "mute", nextMuted)
    }

    fun toggleShuffle() {
        _state.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }

    fun cycleRepeatMode() {
        _state.update { s ->
            val next = when (s.repeatMode) {
                DesktopRepeatMode.OFF -> DesktopRepeatMode.ALL
                DesktopRepeatMode.ALL -> DesktopRepeatMode.ONE
                DesktopRepeatMode.ONE -> DesktopRepeatMode.OFF
            }
            s.copy(repeatMode = next)
        }
    }

    fun toggleVideoMode() {
        // Flag only: the audio engine always stays audio-only (--no-video).
        // The flag drives the embedded libmpv video surface, which decodes
        // the matching video stream muted and follows the audio clock, the
        // same split the Android app uses.
        _state.update { it.copy(videoMode = !it.videoMode) }
    }

    fun stop() {
        loadJob?.cancel()
        ipc?.sendCommand("stop")
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
            )
        }
        playbackPosition.seeks += 1
        playbackPosition.report(0L, System.nanoTime(), false)
    }

    /** Directly play a raw audio URL or local file path (useful for smoke tests & local files). */
    fun loadDirectMedia(urlOrPath: String, title: String = "Stream"): Boolean {
        val status = refreshMpvStatus()
        if (!status.available) return false
        loadJob?.cancel()
        loadJob = scope.launch {
            if (ensureMpvRunning()) {
                ipc?.sendCommand("loadfile", urlOrPath, "replace")
                ipc?.sendCommand("set_property", "pause", false)
                _state.update { it.copy(isPlaying = true, statusMessage = "Playing $title", errorMessage = null) }
            }
        }
        return true
    }

    private fun loadIndex(index: Int) {
        val queue = _state.value.queue
        val song = queue.getOrNull(index) ?: return

        loadJob?.cancel()
        playbackPosition.seeks += 1
        playbackPosition.advancing = false
        playbackPosition.report(0L, System.nanoTime(), false)

        val fallbackDuration = song.durationMillis()
        _state.update {
            it.copy(
                currentTrack = song,
                queueIndex = index,
                isBuffering = true,
                isPlaying = false,
                positionMs = 0L,
                durationMs = fallbackDuration,
                statusMessage = "Resolving stream for ${song.title}…",
                errorMessage = null,
            )
        }
        onTrackStarted(song)
        // The track is playing, so its video stream can be resolved now rather
        // than on the switch tap: the picture is already in hand when the
        // listener asks for it. Local files resolve nothing, and without libmpv
        // there is no video surface at all.
        if (song.localPath == null && MpvVideoCore.supported()) {
            MpvVideoCore.prefetch(song.videoId)
        }

        loadJob = scope.launch {
            val status = refreshMpvStatus()
            if (!status.available) {
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        statusMessage = null,
                        errorMessage = status.installHint,
                    )
                }
                return@launch
            }

            // Local file fast path
            val localFile = song.localPath?.takeIf { File(it).isFile }
            val resolvedUrl = if (localFile != null) {
                localFile
            } else {
                runCatching { StreamResolver.resolve(song.videoId) }
                    .onFailure { err ->
                        _state.update {
                            it.copy(
                                isBuffering = false,
                                isPlaying = false,
                                statusMessage = null,
                                errorMessage = "Stream error: ${err.message ?: err.javaClass.simpleName}",

                            )
                        }
                    }
                    .getOrNull() ?: return@launch
            }

            currentStreamUrl = resolvedUrl
            if (!ensureMpvRunning()) {
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        statusMessage = null,
                        errorMessage = "Could not connect to mpv IPC socket.",
                    )
                }
                return@launch
            }

            // Forward InnerTubeX / NewPipe headers to mpv so YouTube CDN accepts the request
            val headers = StreamResolver.mediaHeadersFor(resolvedUrl)
            headers["User-Agent"]?.let { ua ->
                ipc?.sendCommand("set_property", "user-agent", ua)
            }
            val extraHeaders = headers.entries
                .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
                .map { "${it.key}: ${it.value}" }
            if (extraHeaders.isNotEmpty()) {
                ipc?.sendCommand("set_property", "http-header-fields", extraHeaders)
            }

            ipc?.sendCommand("set_property", "volume", _state.value.volume)
            ipc?.sendCommand("set_property", "mute", _state.value.isMuted)
            ipc?.sendCommand("loadfile", resolvedUrl, "replace")
            ipc?.sendCommand("set_property", "pause", false)

            _state.update {
                it.copy(
                    statusMessage = "Streaming via mpv",
                    errorMessage = null,
                )
            }

            // Pre-extend radio queue in the background if we are near the end
            if (autoplayEnabled && index >= queue.lastIndex - 1) {
                prefetchRadio(song)
            }
        }
    }

    private fun prefetchRadio(seed: Song) {
        radioJob?.cancel()
        radioJob = scope.launch {
            val candidates = YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
            if (candidates.isEmpty()) return@launch
            val added = QueueBuilder.extend(_state.value.queue, candidates, limit = 15)
            if (added.isNotEmpty()) {
                _state.update { s -> s.copy(queue = s.queue + added) }
            }
        }
    }

    private fun extendQueueWithRadioAndPlay(seed: Song) {
        scope.launch {
            val candidates = YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
            val added = QueueBuilder.extend(_state.value.queue, candidates, limit = 15)
            if (added.isNotEmpty()) {
                val nextIndex = _state.value.queue.size
                _state.update { s -> s.copy(queue = s.queue + added) }
                loadIndex(nextIndex)
            } else {
                _state.update { it.copy(isPlaying = false) }
            }
        }
    }

    private suspend fun ensureMpvRunning(): Boolean {
        val currentProc = process
        val currentIpc = ipc
        if (currentProc != null && currentProc.isAlive && currentIpc != null && currentIpc.connected) {
            return true
        }
        restartMpvProcess()

        val status = refreshMpvStatus()
        val exe = status.executablePath ?: return false

        val token = UUID.randomUUID().toString().take(8)
        val ipcPath = if (DesktopPaths.os == DesktopOs.WINDOWS) {
            "\\\\.\\pipe\\wavr-mpv-$token"
        } else {
            val sock = File(DesktopPaths.cacheDir, "wavr-mpv-$token.sock")
            sock.delete()
            ipcFile = sock
            sock.absolutePath
        }

        val cmd = mutableListOf(
            exe,
            "--idle=yes",
            "--force-window=no",
            "--audio-display=no",
            "--audio-fallback-to-null=yes",
            "--ytdl=no",
            "--cache=yes",
            "--demuxer-max-bytes=32MiB",
            "--input-ipc-server=$ipcPath",
            "--volume=${_state.value.volume}",
        )
        // The audio engine never decodes video; the video surface has its
        // own libmpv instance for that.
        cmd.add("--no-video")
        if (gaplessEnabled) {
            cmd.add("--gapless-audio=yes")
        }

        val started = runCatching {
            ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
        }.getOrNull() ?: return false

        process = started
        // Drain stdout/stderr so mpv never blocks on a full pipe buffer
        scope.launch(Dispatchers.IO) {
            runCatching { started.inputStream.bufferedReader().forEachLine { /* consume */ } }
        }

        val client = MpvIpcClient(ipcPath, scope, ::handleMpvEvent)
        if (!client.connectWithRetry()) {
            client.close()
            started.destroyForcibly()
            return false
        }
        ipc = client

        // Observe live playback properties
        client.sendCommand("observe_property", 1, "time-pos")
        client.sendCommand("observe_property", 2, "duration")
        client.sendCommand("observe_property", 3, "pause")
        client.sendCommand("observe_property", 4, "paused-for-cache")
        client.sendCommand("observe_property", 5, "eof-reached")
        return true
    }

    private fun handleMpvEvent(obj: JsonObject) {
        val eventName = obj["event"]?.jsonPrimitive?.content
        when (eventName) {
            "property-change" -> {
                val propName = obj["name"]?.jsonPrimitive?.content ?: return
                val data = obj["data"]
                when (propName) {
                    "time-pos" -> {
                        val secs = data?.jsonPrimitive?.doubleOrNull ?: return
                        val ms = (secs * 1000.0).roundToLong().coerceAtLeast(0L)
                        val playing = _state.value.isPlaying
                        playbackPosition.advancing = playing
                        playbackPosition.report(ms, System.nanoTime(), playing)
                        _state.update { it.copy(positionMs = ms, isBuffering = false) }
                    }
                    "duration" -> {
                        val secs = data?.jsonPrimitive?.doubleOrNull ?: return
                        val ms = (secs * 1000.0).roundToLong().coerceAtLeast(0L)
                        if (ms > 0L) {
                            _state.update { it.copy(durationMs = ms) }
                        }
                    }
                    "pause" -> {
                        val paused = data?.jsonPrimitive?.booleanOrNull ?: return
                        val playing = !paused
                        playbackPosition.advancing = playing
                        playbackPosition.report(_state.value.positionMs, System.nanoTime(), playing)
                        _state.update { it.copy(isPlaying = playing) }
                    }
                    "paused-for-cache" -> {
                        val buffering = data?.jsonPrimitive?.booleanOrNull ?: return
                        playbackPosition.advancing = !buffering && _state.value.isPlaying
                        _state.update { it.copy(isBuffering = buffering) }
                    }
                    "eof-reached" -> {
                        val eof = data?.jsonPrimitive?.booleanOrNull ?: return
                        if (eof) {
                            scope.launch {
                                delay(120)
                                next()
                            }
                        }
                    }
                }
            }
            "start-file" -> {
                _state.update { it.copy(isBuffering = true) }
            }
            "file-loaded" -> {
                _state.update { it.copy(isBuffering = false, isPlaying = true, statusMessage = null) }
            }
            "end-file" -> {
                val reason = obj["reason"]?.jsonPrimitive?.content
                if (reason == "eof") {
                    scope.launch {
                        delay(120)
                        next()
                    }
                } else if (reason == "error") {
                    val fileErr = obj["file_error"]?.jsonPrimitive?.content ?: "playback error"
                    currentStreamUrl?.let { StreamResolver.onPlaybackRefused(it, 403) }
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            errorMessage = "mpv: $fileErr",
                        )
                    }
                }
            }
        }
    }

    private fun restartMpvProcess() {
        runCatching { ipc?.sendCommand("quit") }
        runCatching { ipc?.close() }
        ipc = null
        runCatching { process?.destroy() }
        process = null
        runCatching { ipcFile?.delete() }
        ipcFile = null
    }

    override fun close() {
        loadJob?.cancel()
        radioJob?.cancel()
        restartMpvProcess()
        scope.cancel()
    }
}
