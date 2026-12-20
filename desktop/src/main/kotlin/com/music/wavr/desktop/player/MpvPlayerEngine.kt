package com.music.wavr.desktop.player

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.QueueBuilder
import com.music.wavr.desktop.CrashLog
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
    /** Called once per upcoming track, well before the mix, so its cover and lyrics are ready at the swap. */
    private val onPrefetchNext: (Song) -> Unit = {},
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

    // --- Automix: real two-deck crossfade -----------------------------------
    // One standby mpv process preloads the next track; at the fade window both
    // decks' volumes are ramped over IPC and the standby becomes the primary.
    private var automixEnabled: Boolean = false
    private var automixFadeSeconds: Int = 10
    private var automixPerformanceMode: String = "BALANCED"
    private var standbyProcess: Process? = null
    private var standbyIpc: MpvIpcClient? = null
    private var standbyIpcFile: File? = null
    private var fadeJob: Job? = null
    private var lastPrefetchedId: String? = null
    @Volatile private var fading: Boolean = false

    // --- fix10: JavaFX fallback backend --------------------------------------
    // Engaged per play when mpv cannot start or its IPC pipe never connects;
    // released the moment mpv connects again. After a failure mpv is skipped
    // for 10 minutes so a broken machine does not pay the connect timeout on
    // every track.
    private var fallback: JfxFallbackEngine? = null
    @Volatile private var fallbackActive: Boolean = false
    @Volatile private var mpvFailedAt: Long = 0L

    private fun mpvRecentlyFailed(): Boolean =
        fallbackActive && System.currentTimeMillis() - mpvFailedAt < 10 * 60_000L

    private val playableLocalExtensions = setOf("m4a", "mp3", "aac", "mp4", "wav")

    /** m4a/AAC for [song]: a decodable local file when there is one, else an online resolve. */
    private suspend fun resolvePlayableFor(song: Song): String? {
        val local = (song.localPath ?: localPathFor(song.videoId))?.takeIf { File(it).isFile }
        if (local != null && local.substringAfterLast('.', "").lowercase() in playableLocalExtensions) return local
        return runCatching {
            StreamResolver.resolveForDownload(song.videoId, StreamResolver.maxKbps(), requireM4a = true).url
        }.onFailure { CrashLog.log("fallback: m4a resolve for ${song.videoId} failed: ${it.message}") }
            .getOrNull()
    }

    /**
     * Hands playback of [song] to the JavaFX fallback. True when the handoff ran; false
     * keeps the caller's original mpv error path (nothing got worse by trying).
     */
    private suspend fun engageFallback(song: Song, localFile: String?): Boolean {
        val engine = fallback ?: JfxFallbackEngine(scope).also { fb ->
            fb.peekNext = { peekNextIndex()?.let { i -> _state.value.queue.getOrNull(i)?.let { s -> i to s } } }
            fb.resolvePlayable = { s -> resolvePlayableFor(s) }
            fb.onState = { block -> _state.update { st -> block(st) } }
            fb.onHandoff = { _, s ->
                playbackPosition.seeks += 1
                playbackPosition.report(0L, System.nanoTime(), true)
                onTrackStarted(s)
            }
            fb.onEnded = { scope.launch { delay(120); next() } }
            fb.onMixing = { _mixing.value = it }
            fb.position = playbackPosition
            fallback = fb
        }
        if (!engine.isAvailable) {
            CrashLog.log("fallback: JavaFX media stack unavailable on this machine")
            return false
        }
        val url = localFile?.takeIf { it.substringAfterLast('.', "").lowercase() in playableLocalExtensions }
            ?: resolvePlayableFor(song)
            ?: return false
        mpvFailedAt = System.currentTimeMillis()
        fallbackActive = true
        engine.setAutomix(automixEnabled, automixFadeSeconds)
        engine.setVolume(_state.value.volume)
        engine.setMuted(_state.value.isMuted)
        if (fxSpeed != 1.0) engine.setRate(fxSpeed)
        engine.play(url)
        CrashLog.log("play: mpv unavailable, fallback engaged for ${song.videoId}")
        return true
    }

    // --- fix11: in-process FFmpeg backend (primary) --------------------------
    // FFmpeg decodes inside this process and plays through Java Sound: no mpv
    // process, no IPC pipe, so the build-28 failure class cannot occur. Tier
    // order per play: FFmpeg -> mpv -> JavaFX. A failure blacklists that backend
    // for 10 minutes in either direction, so a broken machine does not pay a
    // timeout on every track.
    private var ffmpegEngine: FfmpegAudioEngine? = null
    @Volatile private var ffmpegActive: Boolean = false
    @Volatile private var ffmpegFailedAt: Long = 0L

    private fun ffmpegRecentlyFailed(): Boolean =
        !ffmpegActive && ffmpegFailedAt > 0L && System.currentTimeMillis() - ffmpegFailedAt < 10 * 60_000L

    /** Best-quality source for [song]: any decodable local file, else the full-quality online resolve. */
    private suspend fun resolveFfmpegPlayable(song: Song): FfmpegAudioEngine.Playable? {
        val local = (song.localPath ?: localPathFor(song.videoId))?.takeIf { File(it).isFile }
        if (local != null) return FfmpegAudioEngine.Playable(local, isLocal = true)
        return runCatching {
            val url = StreamResolver.resolve(song.videoId)
            FfmpegAudioEngine.Playable(url, StreamResolver.mediaHeadersFor(url))
        }.onFailure { CrashLog.log("ffmpeg: resolve for ${song.videoId} failed: ${it.message}") }
            .getOrNull()
    }

    /**
     * Hands playback of [song] to the in-process FFmpeg backend. True when the handoff
     * ran; false keeps the caller's mpv path (nothing got worse by trying).
     */
    private suspend fun engageFfmpeg(song: Song, queueIndex: Int, resolvedUrl: String, localFile: String?): Boolean {
        val engine = ffmpegEngine ?: FfmpegAudioEngine(scope).also { fe ->
            fe.peekNext = { peekNextIndex()?.let { i -> _state.value.queue.getOrNull(i)?.let { s -> i to s } } }
            fe.resolvePlayable = { s -> resolveFfmpegPlayable(s) }
            fe.onState = { block -> _state.update { st -> block(st) } }
            fe.onHandoff = { _, s ->
                playbackPosition.seeks += 1
                playbackPosition.report(0L, System.nanoTime(), true)
                onTrackStarted(s)
            }
            fe.onEnded = { scope.launch { delay(120); next() } }
            fe.onMixing = { _mixing.value = it }
            fe.position = playbackPosition
            ffmpegEngine = fe
        }
        if (!engine.isAvailable) return false
        val playable = if (localFile != null) {
            FfmpegAudioEngine.Playable(localFile, isLocal = true)
        } else {
            FfmpegAudioEngine.Playable(resolvedUrl, StreamResolver.mediaHeadersFor(resolvedUrl))
        }
        engine.setAutomix(automixEnabled, automixFadeSeconds)
        engine.setAutomixPerformance(automixPerformanceMode)
        engine.setVolume(_state.value.volume)
        engine.setMuted(_state.value.isMuted)
        if (fxChain.isNotEmpty() || fxSpeed != 1.0) engine.setMpvAfChain(fxChain, fxSpeed)
        engine.play(song, queueIndex, playable)
        // The handoff only counts if the deck actually opened; play() reports the error state otherwise.
        if (_state.value.errorMessage == "FFmpeg player cannot open this stream") {
            ffmpegFailedAt = System.currentTimeMillis()
            CrashLog.log("play: ffmpeg backend could not open ${song.videoId}, falling through to mpv")
            return false
        }
        ffmpegActive = true
        CrashLog.log("play: ffmpeg backend engaged for ${song.videoId}")
        return true
    }

    /** Mirrored into :sharedUi ("Mixing" label) via DesktopPlayerHost. */
    private val _mixing = MutableStateFlow(false)
    val mixing: StateFlow<Boolean> = _mixing.asStateFlow()

    /** Test hook: receives one line per crossfade ramp step. Null in the app. */
    var debugListener: ((String) -> Unit)? = null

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
        automix: Boolean = false,
        automixFadeSeconds: Int = 10,
    ) {
        this.customMpvPath = customMpvPath
        this.gaplessEnabled = gapless
        this.autoplayEnabled = autoplay
        this.automixEnabled = automix
        this.automixFadeSeconds = automixFadeSeconds.coerceIn(3, 30)
        if (!automix) cancelCrossfade()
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

    /** Set by the app: a downloaded song's file, so it plays offline. */
    var localPathFor: (String) -> String? = { null }

    /** Automix's analysis CPU budget, forwarded to the in-process backend's analyser. */
    fun setAutomixPerformance(mode: String) {
        automixPerformanceMode = mode
        ffmpegEngine?.setAutomixPerformance(mode)
    }

    fun setAutomixFade(seconds: Int) {
        automixFadeSeconds = seconds.coerceIn(3, 30)
        fallback?.setAutomix(automixEnabled, automixFadeSeconds)
        ffmpegEngine?.setAutomix(automixEnabled, automixFadeSeconds)
    }

    private var fxChain: String = ""
    private var fxSpeed: Double = 1.0

    /** Equaliser / speed / normalise chain from the opt-in Audio settings; applied to both decks. */
    fun setAudioFx(chain: String, speed: Double) {
        fxChain = chain
        fxSpeed = speed.coerceIn(0.5, 2.0)
        applyFx(ipc)
        applyFx(standbyIpc)
        // The fallback backend has no filter API; speed maps to MediaPlayer.rate.
        fallback?.setRate(fxSpeed)
        // The FFmpeg backend parses the same deterministic chain itself (EQ + speed).
        ffmpegEngine?.setMpvAfChain(chain, fxSpeed)
    }

    private fun applyFx(c: MpvIpcClient?) {
        c ?: return
        runCatching {
            c.sendCommand("set_property", "af", fxChain)
            c.sendCommand("set_property", "speed", fxSpeed)
            c.sendCommand("set_property", "audio-pitch-correction", true)
        }
    }

    /** Live toggle for the Settings screen; mirrors [configure]'s automix. */
    fun setAutomix(enabled: Boolean) {
        automixEnabled = enabled
        if (!enabled) cancelCrossfade()
        fallback?.setAutomix(enabled, automixFadeSeconds)
        ffmpegEngine?.setAutomix(enabled, automixFadeSeconds)
    }

    fun playTracks(tracks: List<Song>, startIndex: Int = 0) {
        cancelCrossfade()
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

    /**
     * Shows a track in the player without touching mpv: the screenshot and
     * theme hooks use it so a verification run never starts the native
     * player (whose software-rendered video path can crash headless boxes).
     */
    fun stageSingle(song: Song) {
        cancelCrossfade()
        playbackPosition.seeks += 1
        playbackPosition.advancing = false
        // Demo captures sit mid-song so the active lyric line shows its
        // highlighted style; real playback is unaffected.
        val demoMs = System.getProperty("wavr.demoPositionMs")?.toLongOrNull() ?: 0L
        playbackPosition.report(demoMs, System.nanoTime(), false)
        _state.update {
            it.copy(
                queue = listOf(song),
                queueIndex = 0,
                currentTrack = song,
                isBuffering = false,
                isPlaying = false,
                positionMs = demoMs,
                durationMs = song.durationMillis(),
                statusMessage = null,
                errorMessage = null,
            )
        }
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
        cancelCrossfade()
        val s = _state.value
        if (s.currentTrack == null && s.queue.isNotEmpty()) {
            loadIndex(s.queueIndex.coerceAtLeast(0))
            return
        }
        if (ffmpegActive) {
            ffmpegEngine?.togglePlayPause()
            return
        }
        if (fallbackActive) {
            fallback?.togglePlayPause()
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
        cancelCrossfade()
        val clamped = positionMs.coerceAtLeast(0L)
        playbackPosition.seeks += 1
        playbackPosition.advancing = false
        playbackPosition.report(clamped, System.nanoTime(), _state.value.isPlaying)
        _state.update { it.copy(positionMs = clamped) }
        if (ffmpegActive) {
            ffmpegEngine?.seekTo(clamped)
            return
        }
        if (fallbackActive) {
            fallback?.seekTo(clamped)
            return
        }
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
        fallback?.setVolume(clamped)
        ffmpegEngine?.setVolume(clamped)
    }

    fun toggleMute() {
        val nextMuted = !_state.value.isMuted
        _state.update { it.copy(isMuted = nextMuted) }
        ipc?.sendCommand("set_property", "mute", nextMuted)
        fallback?.setMuted(nextMuted)
        ffmpegEngine?.setMuted(nextMuted)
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
        cancelCrossfade()
        loadJob?.cancel()
        fallback?.stopPlayback()
        ffmpegEngine?.stopPlayback()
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
        cancelCrossfade()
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

        loadJob = scope.launch {
          try {
            com.music.wavr.desktop.CrashLog.log("play: ${song.videoId} resolving mpv")
            val status = refreshMpvStatus()
            com.music.wavr.desktop.CrashLog.log("play: mpv available=${status.available} path=${status.executablePath}")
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
            val localFile = (song.localPath ?: localPathFor(song.videoId))?.takeIf { File(it).isFile }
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
            prewarmVideo(song)
            prefetchNextStream(index)
            // fix11: FFmpeg (in-process, no IPC) is the primary backend.
            if (!ffmpegRecentlyFailed()) {
                if (engageFfmpeg(song, index, resolvedUrl, localFile)) {
                    if (fallbackActive) {
                        fallbackActive = false
                        fallback?.releaseDecks()
                    }
                    return@launch
                }
            } else {
                com.music.wavr.desktop.CrashLog.log("play: ffmpeg blacklisted after a recent failure, using mpv")
            }
            if (ffmpegActive) {
                // mpv is taking over: hand playback off and drop the ffmpeg decks.
                ffmpegActive = false
                ffmpegEngine?.releaseDecks()
                com.music.wavr.desktop.CrashLog.log("play: ffmpeg released, mpv taking over")
            }
            com.music.wavr.desktop.CrashLog.log("play: stream resolved, starting mpv")
            if (mpvRecentlyFailed() || !ensureMpvRunning()) {
                com.music.wavr.desktop.CrashLog.log("play: mpv unavailable, trying fallback backend")
                if (engageFallback(song, localFile)) return@launch
                com.music.wavr.desktop.CrashLog.log("play: mpv IPC failed")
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
            if (fallbackActive) {
                // mpv connected again: hand playback back and drop the fallback decks.
                fallbackActive = false
                fallback?.releaseDecks()
                com.music.wavr.desktop.CrashLog.log("play: mpv recovered, fallback released")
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
            com.music.wavr.desktop.CrashLog.log("play: loadfile")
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
            com.music.wavr.desktop.CrashLog.log("play: started")
          } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
          } catch (t: Throwable) {
            com.music.wavr.desktop.CrashLog.error("play failed", t)
            _state.update { it.copy(isBuffering = false, isPlaying = false, statusMessage = null, errorMessage = "Playback error: ${t.message ?: t.javaClass.simpleName} (see %APPDATA%\\wavr\\logs\\wavr.log)") }
          }
        }
    }

    /**
     * fix11: resolves the next queued track's stream URL in the background so
     * pressing Next (or an Automix advance) starts decoding at once instead of
     * after a resolve round-trip. StreamResolver caches the minted URL, so the
     * real play reuses it. Never blocks playback; failures are logged only.
     */
    private var streamPrefetchJob: Job? = null

    private fun prefetchNextStream(index: Int) {
        streamPrefetchJob?.cancel()
        val next = _state.value.queue.getOrNull(index + 1) ?: return
        if ((next.localPath ?: localPathFor(next.videoId))?.let { File(it).isFile } == true) return
        streamPrefetchJob = scope.launch {
            runCatching { StreamResolver.resolve(next.videoId) }
                .onSuccess { com.music.wavr.desktop.CrashLog.log("play: prefetched stream for next track ${next.videoId}") }
                .onFailure { com.music.wavr.desktop.CrashLog.log("play: stream prefetch failed for ${next.videoId}: ${it.message}") }
        }
    }

    /**
     * fix11: pre-warms the muted video surface for a music-video track, so the
     * Audio -> Video toggle is near-instant (the resolve + loadfile happen at
     * track start; the toggle pays only a seek and a frame). Skipped when the
     * video is already on screen (the UI loads it visibly itself) or already warm.
     */
    private var videoPrewarmJob: Job? = null

    private fun prewarmVideo(song: Song) {
        videoPrewarmJob?.cancel()
        if (!song.isVideo || _state.value.videoMode) return
        videoPrewarmJob = scope.launch {
            runCatching {
                val core = MpvVideoCore.shared
                if (!MpvVideoCore.supported() || core.isLoaded(song.videoId)) return@launch
                val local = (song.localPath ?: localPathFor(song.videoId))?.takeIf { File(it).isFile }
                if (core.load(song.videoId, local)) {
                    core.setPaused(true)
                    com.music.wavr.desktop.CrashLog.log("video: prewarmed ${song.videoId} for instant toggle")
                }
            }.onFailure {
                com.music.wavr.desktop.CrashLog.log("video: prewarm failed for ${song.videoId}: ${it.message}")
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
            // One retry: the radio call fails now and then (network, rate limit), and a silent stop looks like a bug.
            var added: List<Song> = emptyList()
            for (attempt in 1..2) {
                val candidates = YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
                added = QueueBuilder.extend(_state.value.queue, candidates, limit = 15)
                if (added.isNotEmpty()) break
                if (attempt == 1) delay(1500)
            }
            if (added.isNotEmpty()) {
                val nextIndex = _state.value.queue.size
                _state.update { s -> s.copy(queue = s.queue + added) }
                loadIndex(nextIndex)
            } else {
                com.music.wavr.desktop.CrashLog.log("autoplay: radio returned nothing for ${seed.videoId}")
                _state.update { it.copy(isPlaying = false, errorMessage = "AutoPlay could not find similar songs. Pick a song to keep playing.") }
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
            runCatching { started.inputStream.bufferedReader().forEachLine { com.music.wavr.desktop.CrashLog.log("mpv: $it") } }
        }

        // Route events by CURRENT ownership: after a crossfade swaps decks,
        // the standby's client becomes the primary (ipc points at it) and its
        // events start counting; the retired deck's late events are dropped.
        var client: MpvIpcClient? = null
        val c = MpvIpcClient(ipcPath, scope) { obj ->
            if (client != null && ipc === client) handleMpvEvent(obj)
        }
        client = c
        if (!c.connectWithRetry()) {
            c.close()
            started.destroyForcibly()
            return false
        }
        ipc = c
        if (fxChain.isNotEmpty() || fxSpeed != 1.0) applyFx(c)

        // Observe live playback properties
        c.sendCommand("observe_property", 1, "time-pos")
        c.sendCommand("observe_property", 2, "duration")
        c.sendCommand("observe_property", 3, "pause")
        c.sendCommand("observe_property", 4, "paused-for-cache")
        c.sendCommand("observe_property", 5, "eof-reached")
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
                        maybeStartCrossfade(ms)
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
                        // A crossfade in flight owns the advance itself.
                        if (eof && !fading) {
                            scope.launch {
                                delay(120)
                                if (!fading) next()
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
                    if (fading) return
                    scope.launch {
                        delay(120)
                        if (!fading) next()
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

    // --- Automix internals ---------------------------------------------------

    /**
     * The queue advance that [next] would make, without executing it, so the
     * crossfade can commit to one specific track. Returns null for the cases
     * automix deliberately leaves on the plain end-of-file path: repeat-one
     * (fading a track into itself) and radio extension at the queue end
     * (nothing resolved to preload yet).
     */
    private fun peekNextIndex(): Int? {
        val s = _state.value
        if (s.queue.isEmpty() || s.repeatMode == DesktopRepeatMode.ONE) return null
        return when {
            s.shuffleEnabled && s.queue.size > 1 ->
                s.queue.indices.filter { it != s.queueIndex }.random()
            s.queueIndex + 1 < s.queue.size -> s.queueIndex + 1
            s.repeatMode == DesktopRepeatMode.ALL -> 0
            else -> null
        }
    }

    /**
     * Arms the crossfade once the playhead is close enough to the end that the
     * next track should start resolving. Resolution of a YouTube stream takes
     * seconds, so the preload lead is the fade plus slack; the actual volume
     * ramp waits for the fade window itself.
     */
    private fun maybeStartCrossfade(positionMs: Long) {
        if (!automixEnabled || fading || fadeJob != null) return
        run {
            val cur = _state.value
            val dur = cur.durationMs
            if (cur.isPlaying && dur > 0 && positionMs >= dur / 2) {
                val idx = peekNextIndex()
                val nxt = idx?.let { cur.queue.getOrNull(it) }
                if (nxt != null && nxt.videoId != lastPrefetchedId) {
                    lastPrefetchedId = nxt.videoId
                    runCatching { onPrefetchNext(nxt) }
                }
            }
        }
        val s = _state.value
        if (!s.isPlaying || s.isBuffering || s.currentTrack == null) return
        val duration = s.durationMs
        val fadeMs = automixFadeSeconds * 1000L
        if (duration <= 0 || duration < fadeMs * 3) return
        if (positionMs < duration - fadeMs - 4_000L) return
        val nextIdx = peekNextIndex() ?: return
        val nextSong = s.queue.getOrNull(nextIdx) ?: return
        fadeJob = scope.launch { runCrossfade(nextIdx, nextSong, fadeMs) }
    }

    /**
     * Preloads [nextSong] on the standby deck, waits for the fade window,
     * ramps both decks' volumes, then swaps decks so the standby becomes the
     * primary player. Any failure or interruption just leaves the plain
     * end-of-file advance in charge — a mix never breaks playback.
     */
    private suspend fun runCrossfade(nextIdx: Int, nextSong: Song, fadeMs: Long) {
        fading = true
        try {
            val localFile = nextSong.localPath?.takeIf { File(it).isFile }
            val url = localFile ?: runCatching { StreamResolver.resolve(nextSong.videoId) }
                .getOrNull() ?: return
            if (!ensureStandbyRunning()) return
            val deckB = standbyIpc ?: return

            deckB.sendCommand("set_property", "volume", 0)
            deckB.sendCommand("set_property", "mute", _state.value.isMuted)
            val headers = StreamResolver.mediaHeadersFor(url)
            headers["User-Agent"]?.let { ua -> deckB.sendCommand("set_property", "user-agent", ua) }
            val extraHeaders = headers.entries
                .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
                .map { "${it.key}: ${it.value}" }
            if (extraHeaders.isNotEmpty()) {
                deckB.sendCommand("set_property", "http-header-fields", extraHeaders)
            }
            deckB.sendCommand("loadfile", url, "replace")
            deckB.sendCommand("set_property", "pause", true)

            // Hold for the fade window; bail if playback was interrupted.
            while (true) {
                val st = _state.value
                if (!st.isPlaying || st.currentTrack == null) return
                val dur = st.durationMs
                if (dur <= 0 || st.positionMs >= dur - fadeMs) break
                delay(100)
            }

            _mixing.value = true
            deckB.sendCommand("set_property", "pause", false)
            val target = _state.value.volume
            val steps = (fadeMs / 100L).toInt().coerceAtLeast(10)
            val deckA = ipc
            var handedOff = false
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                // Equal-power curve, same law as the Android CrossfadeController (sin/cos): sin^2+cos^2=1,
                // so the blend holds constant power with no dip in the middle.
                val primaryVol = (kotlin.math.cos(t * Math.PI / 2).toFloat() * target).toInt().coerceIn(0, 100)
                val nextVol = (kotlin.math.sin(t * Math.PI / 2).toFloat() * target).toInt().coerceIn(0, 100)
                deckA?.sendCommand("set_property", "volume", primaryVol)
                deckB.sendCommand("set_property", "volume", nextVol)
                debugListener?.invoke("crossfade step $i/$steps: primary=$primaryVol incoming=$nextVol")

                // Android hands the session to the incoming track halfway through the blend (HANDOFF_AT = 0.5),
                // where both are equally loud: the UI, queue index and position clock flip there, not at the end.
                if (!handedOff && t >= 0.5f) {
                    handedOff = true
                    // No suspension points in here: the swap is atomic against cancel.
                    val oldProcess = process
                    val oldFile = ipcFile
                    process = standbyProcess
                    ipc = standbyIpc
                    ipcFile = standbyIpcFile
                    standbyProcess = oldProcess
                    standbyIpc = deckA
                    standbyIpcFile = oldFile
                    // Observations are per-connection; the new primary needs its own.
                    ipc?.let { c ->
                        c.sendCommand("observe_property", 1, "time-pos")
                        c.sendCommand("observe_property", 2, "duration")
                        c.sendCommand("observe_property", 3, "pause")
                        c.sendCommand("observe_property", 4, "paused-for-cache")
                        c.sendCommand("observe_property", 5, "eof-reached")
                    }
                    currentStreamUrl = url
                    _state.update {
                        it.copy(
                            currentTrack = nextSong,
                            queueIndex = nextIdx,
                            isPlaying = true,
                            isBuffering = false,
                            positionMs = 0L,
                            durationMs = nextSong.durationMillis(),
                            statusMessage = "Streaming via mpv",
                            errorMessage = null,
                            volume = target,
                        )
                    }
                    playbackPosition.seeks += 1
                    playbackPosition.report(0L, System.nanoTime(), true)
                    onTrackStarted(nextSong)
                }
                delay(fadeMs / steps)
            }
            // Fade done: the outgoing deck (now the standby) falls silent and stops; the incoming is full volume.
            deckA?.sendCommand("stop")
            ipc?.sendCommand("set_property", "volume", target)
        } finally {
            _mixing.value = false
            fading = false
            fadeJob = null
        }
    }

    /**
     * Aborts any crossfade in flight: stops the standby deck and puts the
     * primary's volume back where the listener set it. Safe to call anytime.
     */
    private fun cancelCrossfade() {
        fadeJob?.cancel()
        fadeJob = null
        if (fading) {
            runCatching { standbyIpc?.sendCommand("stop") }
            runCatching { ipc?.sendCommand("set_property", "volume", _state.value.volume) }
        }
        fading = false
        _mixing.value = false
        fallback?.cancelCrossfade()
    }

    /** The standby deck: a second mpv process mirroring the primary's launch. */
    private suspend fun ensureStandbyRunning(): Boolean {
        val alive = standbyProcess
        val conn = standbyIpc
        if (alive != null && alive.isAlive && conn != null && conn.connected) return true
        runCatching { standbyIpc?.close() }
        runCatching { standbyProcess?.destroy() }
        runCatching { standbyIpcFile?.delete() }
        standbyIpc = null
        standbyProcess = null
        standbyIpcFile = null

        val status = refreshMpvStatus()
        val exe = status.executablePath ?: return false
        val token = UUID.randomUUID().toString().take(8)
        val ipcPath = if (DesktopPaths.os == DesktopOs.WINDOWS) {
            "\\\\.\\pipe\\wavr-mpv-b-$token"
        } else {
            val sock = File(DesktopPaths.cacheDir, "wavr-mpv-b-$token.sock")
            sock.delete()
            standbyIpcFile = sock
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
            "--volume=0",
            "--no-video",
        )
        val started = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        }.getOrNull() ?: return false
        standbyProcess = started
        scope.launch(Dispatchers.IO) {
            runCatching { started.inputStream.bufferedReader().forEachLine { /* consume */ } }
        }
        var client: MpvIpcClient? = null
        val c = MpvIpcClient(ipcPath, scope) { obj ->
            if (client != null && ipc === client) handleMpvEvent(obj)
        }
        client = c
        if (!c.connectWithRetry()) {
            c.close()
            started.destroyForcibly()
            standbyProcess = null
            return false
        }
        standbyIpc = c
        if (fxChain.isNotEmpty() || fxSpeed != 1.0) applyFx(c)
        return true
    }

    override fun close() {
        fadeJob?.cancel()
        runCatching { standbyIpc?.sendCommand("quit") }
        runCatching { standbyIpc?.close() }
        standbyIpc = null
        runCatching { standbyProcess?.destroy() }
        standbyProcess = null
        runCatching { standbyIpcFile?.delete() }
        standbyIpcFile = null
        loadJob?.cancel()
        radioJob?.cancel()
        runCatching { fallback?.close() }
        runCatching { ffmpegEngine?.close() }
        restartMpvProcess()
        scope.cancel()
    }
}
