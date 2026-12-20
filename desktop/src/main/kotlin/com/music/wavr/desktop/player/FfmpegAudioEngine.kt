package com.music.wavr.desktop.player

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AutomixPerformanceMode
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.TransitionFilter
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import com.music.bitchord.playback.smart.planTransition
import com.music.wavr.desktop.automix.AutomixModels
import com.music.wavr.desktop.automix.TrackAnalyzer
import com.music.wavr.desktop.automix.TransitionEcho
import com.music.wavr.desktop.automix.TransitionRide
import com.music.wavr.desktop.automix.transitionInfo
import com.music.wavr.desktop.automix.AnalyzerStream
import com.music.wavr.desktop.CrashLog
import com.music.wavr.desktop.audio.AudioFx
import com.music.wavr.desktop.audio.AudioSpeed
import com.music.wavr.desktop.audio.DecodeAhead
import com.music.wavr.desktop.audio.DecodeState
import com.music.wavr.desktop.audio.FfmpegDecoder
import com.music.wavr.desktop.audio.JavaSoundSink
import com.music.wavr.desktop.audio.PcmFormat
import com.music.wavr.desktop.audio.SvfEqualizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import kotlin.math.cos
import kotlin.math.sin

/**
 * Wavr's primary desktop audio backend: FFmpeg decoding inside the app process
 * (bytedeco bindings), played through Java Sound. No external player, no IPC pipe,
 * so the whole "could not connect to mpv IPC socket" failure class does not exist.
 * Architecture ported from BitChord-Desktop-Revived (GPL-3.0); see the audio package
 * for the per-file provenance.
 *
 * What it plays that mpv struggled with:
 *  - YouTube streams via 512 KiB range-window reads with the minting client's headers
 *    (googlevideo 403s a whole-file request, 206s a window — the layer that makes
 *    in-process FFmpeg viable at all).
 *  - Lossless and hi-res local files: FLAC, ALAC, WAV, AIFF, and also opus/webm
 *    downloads, which the JavaFX fallback could not decode. When a container offers
 *    several audio renditions the decoder picks lossless first, then highest bitrate.
 *
 * Kept at feature parity: play / pause / seek / volume / mute, the opt-in 10-band EQ
 * (as a float state-variable filter on the decoded stream), pitch-preserving speed
 * (WSOLA), and the Automix two-deck equal-power crossfade with the 50% handoff.
 *
 * Honest v1 limits under this backend:
 *  - With Skip-silence on, the rendered playhead drifts from the source timeline by the
 *    total removed silence, the same trade mpv makes for that opt-in.
 *  - The Windows WASAPI native output from the source repo is not ported (it needs a
 *    C library wavr does not build); output is Java Sound on the system default device.
 * UNTESTED on a real Windows machine (compile-verified only).
 */
class FfmpegAudioEngine(
    private val scope: CoroutineScope,
) : Closeable {

    /** What to play: the resolved URL or local path, the headers the CDN expects, and whether it is a local file. */
    data class Playable(val url: String, val headers: Map<String, String> = emptyMap(), val isLocal: Boolean = false)

    // --- Delegates, supplied by MpvPlayerEngine when this backend engages -----------

    /** Next queue entry to fade into, mirroring the engine's peekNextIndex. Null = plain EOF advance. */
    var peekNext: () -> Pair<Int, Song>? = { null }

    /** Best-quality stream (or local file) for a track; null when unresolvable. */
    var resolvePlayable: suspend (Song) -> Playable? = { null }

    /** Pushes a state mutation into the engine's playback StateFlow. */
    var onState: ((DesktopPlaybackState) -> DesktopPlaybackState) -> Unit = {}

    /** Session handoff at the crossfade midpoint: lyrics clock + scrobble hooks. */
    var onHandoff: (Int, Song) -> Unit = { _, _ -> }

    /** Natural end of a track that was not crossfaded: advance the queue. */
    var onEnded: () -> Unit = {}

    /** Mirrors into the engine's `mixing` flow (the "Mixing" UI pill). */
    var onMixing: (Boolean) -> Unit = {}

    /** Shared playhead for the synced-lyrics panel. */
    var position: PlaybackPosition? = null

    // --- Settings mirrored from the engine -------------------------------------------

    @Volatile private var volumeFrac: Float = 0.85f
    @Volatile private var muted: Boolean = false
    @Volatile private var tempo: Double = 1.0
    @Volatile private var automix: Boolean = false
    @Volatile private var fadeSeconds: Int = 10
    @Volatile private var perfMode: AutomixPerformanceMode = AutomixPerformanceMode.BALANCED

    /** The Automix analyser, created on first use and only ever asked to work while Automix is on. */
    private var analyzer: TrackAnalyzer? = null

    private fun analyzer(): TrackAnalyzer = analyzer ?: TrackAnalyzer(
        performance = { perfMode },
        models = AutomixModels.manager,
        stopped = { !automix },
    ).also { analyzer = it }

    /** The Automix performance picker's CPU budget, live from Settings. */
    fun setAutomixPerformance(mode: String) {
        perfMode = runCatching { AutomixPerformanceMode.valueOf(mode) }.getOrDefault(AutomixPerformanceMode.BALANCED)
    }

    /** The analyser's stream for [song]: the local file when there is one, else its YouTube copy. */
    private fun streamFor(song: Song): AnalyzerStream? =
        song.localPath?.takeIf { java.io.File(it).isFile }?.let { AnalyzerStream(url = it) }

    /** The EQ curve the Audio settings last sent, replayed onto every deck that opens. */
    @Volatile private var eqEnabled: Boolean = false
    private var eqGains: FloatArray = FloatArray(AudioFx.BANDS.size)
    @Volatile private var eqPreampDb: Float = 0f

    /** Reported once per session, not per track, so the log is honest without spamming it. */
    @Volatile private var ffmpegGraphSpec: String = ""

    /** False when the FFmpeg natives cannot load on this machine; the caller falls through to mpv. */
    val isAvailable: Boolean by lazy {
        val loaded = runCatching {
            org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.global.avutil::class.java)
            org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.global.avcodec::class.java)
            org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.global.avformat::class.java)
            org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.global.swresample::class.java)
        }
        if (loaded.isFailure) {
            CrashLog.log("ffmpeg: natives unavailable: ${loaded.exceptionOrNull()?.javaClass?.simpleName}: ${loaded.exceptionOrNull()?.message}")
        }
        loaded.isSuccess
    }

    // --- Decks ------------------------------------------------------------------------

    private inner class Deck(val song: Song, val queueIndex: Int) {
        val decoder = FfmpegDecoder()
        var ahead: DecodeAhead? = null
        val sink = JavaSoundSink()
        val eq = SvfEqualizer()
        val speedFx = AudioSpeed()
        val transitionFilter = TransitionFilter()
        @Volatile var echo: TransitionEcho? = null
        @Volatile var echoSend: Float = 0f
        var pump: Thread? = null

        @Volatile var playingNow = false
        @Volatile var stopRequested = false
        @Volatile var fadeGain = 1f
        @Volatile var baseUs = 0L
        @Volatile var ended = false
        @Volatile var failed: String? = null

        private val seekLock = Any()
        private var pendingSeekUs: Long? = null

        fun requestSeek(us: Long) = synchronized(seekLock) { pendingSeekUs = us }

        fun takePendingSeek(): Long? = synchronized(seekLock) {
            val value = pendingSeekUs
            pendingSeekUs = null
            value
        }

        @Volatile var durationMs: Long = 0L
        var sampleRate: Int = 0

        /** Rendered playhead: base plus what the device has actually played, tempo-adjusted. */
        fun positionMs(): Long {
            val rate = sampleRate.takeIf { it > 0 } ?: return baseUs / 1_000L
            val renderedUs = sink.framesPlayed() * 1_000_000L / rate
            return baseUs / 1_000L + (renderedUs * tempo).toLong()
        }

        fun discard() {
            stopRequested = true
            runCatching { ahead?.close() }
            runCatching { sink.close() }
            runCatching { pump?.join(1_500) }
        }
    }

    private var deckA: Deck? = null
    private var deckB: Deck? = null
    private var pollJob: Job? = null
    private var fadeJob: Job? = null

    @Volatile private var fading: Boolean = false
    @Volatile private var playingNow: Boolean = false

    // --- Engine-facing controls ---------------------------------------------------------

    fun setAutomix(enabled: Boolean, fadeSecs: Int) {
        automix = enabled
        fadeSeconds = fadeSecs.coerceIn(3, 30)
        if (!enabled) {
            cancelCrossfade()
            analyzer?.focusOn(null, null)
        }
    }

    fun setVolume(volume0100: Int) {
        volumeFrac = volume0100.coerceIn(0, 100) / 100f
        updateGains(deckA)
        updateGains(deckB)
    }

    fun setMuted(m: Boolean) {
        muted = m
        updateGains(deckA)
        updateGains(deckB)
    }

    fun setTempo(value: Double) {
        tempo = value.coerceIn(0.25, 4.0)
        deckA?.speedFx?.setTempo(tempo.toFloat())
        deckB?.speedFx?.setTempo(tempo.toFloat())
    }

    /**
     * Parses the deterministic lavfi chain [AudioFx.filterChain] builds for mpv and applies
     * all of it: the 10-band EQ (with its anti-clip preamp) onto the SVF equaliser, speed
     * onto the WSOLA processor, and Normalize (dynaudnorm), Skip-silence and Mono onto an
     * in-process avfilter graph inside each deck's decoder — the identical filters, run by
     * the identical FFmpeg, that mpv would run.
     */
    fun setMpvAfChain(chain: String, speed: Double) {
        setTempo(speed)
        val gains = FloatArray(AudioFx.BANDS.size)
        var preamp = 0f
        var sawEq = false
        val graphFilters = mutableListOf<String>()
        if (chain.startsWith("lavfi=[") && chain.endsWith("]")) {
            for (filter in chain.removePrefix("lavfi=[").removeSuffix("]").split(',')) {
                when {
                    filter.startsWith("volume=") && filter.endsWith("dB") ->
                        preamp = filter.removePrefix("volume=").removeSuffix("dB").toFloatOrNull() ?: 0f
                    filter.startsWith("equalizer=") -> {
                        val freq = Regex("f=([0-9.]+)").find(filter)?.groupValues?.get(1)?.toDoubleOrNull()
                        val gain = Regex("g=(-?[0-9.]+)").find(filter)?.groupValues?.get(1)?.toFloatOrNull()
                        val index = AudioFx.BANDS.indexOfFirst { freq != null && kotlin.math.abs(it - freq) < 0.01 }
                        if (index >= 0 && gain != null) {
                            gains[index] = gain
                            sawEq = true
                        }
                    }
                    filter.startsWith("pan=mono") || filter.startsWith("dynaudnorm") || filter.startsWith("silenceremove") ->
                        graphFilters += filter
                }
            }
        }
        ffmpegGraphSpec = graphFilters.joinToString(",")
        deckA?.decoder?.requestFilterSpec(ffmpegGraphSpec)
        deckB?.decoder?.requestFilterSpec(ffmpegGraphSpec)
        eqEnabled = sawEq && gains.any { it != 0f }
        eqGains = gains
        eqPreampDb = preamp
        applyEq(deckA)
        applyEq(deckB)
    }

    private fun applyEq(deck: Deck?) {
        deck?.eq?.setTuning(eqEnabled, eqGains, eqPreampDb)
    }

    /** The crossfade ramp and the master volume meet at the sink's sample-time gain. */
    private fun updateGains(deck: Deck?) {
        deck?.sink?.gain = deck.fadeGain * volumeFrac * (if (muted) 0f else 1f)
    }

    fun play(song: Song, queueIndex: Int, playable: Playable) {
        stopDecks()
        playingNow = false
        onState { it.copy(isBuffering = true, isPlaying = false, statusMessage = "Starting FFmpeg player…", errorMessage = null) }
        val deck = openDeck(song, queueIndex, playable)
        if (deck == null) {
            onState { it.copy(isBuffering = false, errorMessage = "FFmpeg player cannot open this stream") }
            return
        }
        deckA = deck
        deck.playingNow = true
        playingNow = true
        updateGains(deck)
        if (automix) {
            analyzer().request(song, streamFor(song), deck.durationMs / 1_000.0)
            analyzer().focusOn(song.videoId, null)
        }
        startPolling()
        CrashLog.log("ffmpeg: playing ${song.videoId} (${deck.decoder.measuredFormat?.summary ?: "unknown format"})")
    }

    /** Opens a deck fully (decoder, sink, processors, pump thread). Null when the stream will not open. */
    private fun openDeck(song: Song, queueIndex: Int, playable: Playable, startGain: Float = 1f): Deck? {
        val deck = Deck(song, queueIndex)
        deck.fadeGain = startGain
        val opened = runCatching {
            deck.decoder.open(
                url = playable.url,
                headers = playable.headers,
                requested = PcmFormat(48_000, 2, 4, isFloat = true),
                windowed = !playable.isLocal,
                cacheIdentity = song.videoId,
            ).getOrThrow()
            deck.sink.open(deck.decoder.outputFormat).getOrThrow()
            deck.decoder.requestFilterSpec(ffmpegGraphSpec)
        }.onFailure {
            CrashLog.log("ffmpeg: cannot open ${song.videoId}: ${it.javaClass.simpleName}: ${it.message}")
            deck.discard()
        }
        if (opened.isFailure) return null

        val format = deck.decoder.outputFormat
        deck.sampleRate = format.sampleRate
        deck.durationMs = deck.decoder.durationUs?.let { it / 1_000L } ?: song.durationMillis()
        deck.eq.configure(format.channels, format.sampleRate)
        applyEq(deck)
        deck.speedFx.setLayout(format.channels, format.sampleRate)
        deck.speedFx.setTempo(tempo.toFloat())
        deck.transitionFilter.configure(format.channels, format.sampleRate)
        val ahead = DecodeAhead(
            source = deck.decoder,
            outputFormat = format,
            durationUs = deck.decoder.durationUs,
            measuredFormat = deck.decoder.measuredFormat,
            name = "wavr-decode-${song.videoId}",
        )
        deck.ahead = ahead
        deck.pump = Thread({ pumpLoop(deck) }, "wavr-pcm-${song.videoId}").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
        updateGains(deck)
        return deck
    }

    fun togglePlayPause() {
        val deck = deckA ?: return
        playingNow = !playingNow
        deck.playingNow = playingNow
        if (playingNow) deck.sink.resume() else deck.sink.pause()
        onState { it.copy(isPlaying = playingNow) }
        position?.report(deck.positionMs(), System.nanoTime(), playingNow)
    }

    fun seekTo(positionMs: Long) {
        val deck = deckA ?: return
        deck.requestSeek(positionMs * 1_000L)
        deck.baseUs = positionMs * 1_000L
        deck.ended = false
        onState { it.copy(positionMs = positionMs) }
        position?.report(positionMs, System.nanoTime(), playingNow)
    }

    fun stopPlayback() {
        cancelCrossfade()
        playingNow = false
        stopDecks()
    }

    /** Another backend took over: drop every deck so the next entry here starts clean. */
    fun releaseDecks() {
        cancelCrossfade()
        playingNow = false
        stopDecks()
        pollJob?.cancel()
        pollJob = null
    }

    fun cancelCrossfade() {
        fadeJob?.cancel()
        fadeJob = null
        listOfNotNull(deckA, deckB).forEach {
            it.echo = null
            it.echoSend = 0f
            it.transitionFilter.open()
            it.transitionFilter.flush()
        }
        if (fading) {
            val b = deckB
            deckB = null
            b?.discard()
            deckA?.let { it.fadeGain = 1f; updateGains(it) }
        }
        fading = false
        onMixing(false)
    }

    private fun stopDecks() {
        val a = deckA
        val b = deckB
        deckA = null
        deckB = null
        a?.discard()
        b?.discard()
    }

    // --- Pump: decode -> EQ -> speed -> speakers -------------------------------------------

    private fun pumpLoop(deck: Deck) {
        val scratch = FloatArray(32_768)
        try {
            while (!deck.stopRequested) {
                val seek = deck.takePendingSeek()
                if (seek != null) {
                    deck.ahead?.seek(seek)
                    deck.sink.flush()
                    deck.eq.reset()
                    deck.speedFx.reset()
                    continue
                }
                val ahead = deck.ahead ?: break
                val block = ahead.readSamples(250L)
                if (block == null) {
                    when (ahead.state) {
                        DecodeState.EOF -> {
                            drainSpeed(deck, scratch)
                            if (deck.playingNow) deck.sink.drain()
                            deck.ended = true
                            return
                        }
                        DecodeState.FAILED -> {
                            deck.failed = ahead.failureCause?.message ?: "decoder failed"
                            return
                        }
                        else -> drainSpeed(deck, scratch)
                    }
                    continue
                }
                val count = ahead.sampleCount
                deck.eq.process(block, count)
                processTransitionFx(deck, block, count)
                if (tempo == 1.0) {
                    deck.sink.write(block, count)
                } else {
                    deck.speedFx.process(block, count)
                    drainSpeed(deck, scratch)
                }
            }
        } catch (t: Throwable) {
            if (!deck.stopRequested) {
                deck.failed = t.message ?: t.javaClass.simpleName
                CrashLog.log("ffmpeg: pump failed for ${deck.song.videoId}: ${deck.failed}")
            }
        }
    }

    /**
     * The Automix transition's per-deck tone shaping, after the EQ and before the sink's gain.
     * The ride aims the filter from the fade coroutine; here it glides one sub-block at a time.
     */
    private fun processTransitionFx(deck: Deck, block: FloatArray, count: Int) {
        val filter = deck.transitionFilter
        val echoFx = deck.echo
        if (!filter.active && echoFx == null) return
        val channels = deck.sink.format.channels.coerceAtLeast(1)
        var i = 0
        while (i < count) {
            filter.advance()
            val end = minOf(i + TransitionFilter.GLIDE_FRAMES * channels, count)
            var j = i
            while (j < end) {
                var ch = 0
                while (ch < channels) {
                    var sample = filter.filter(ch, block[j + ch])
                    if (echoFx != null) sample = echoFx.process(sample, deck.echoSend, 1f)
                    block[j + ch] = sample
                    ch++
                }
                j += channels
            }
            i = end
        }
    }

    private fun drainSpeed(deck: Deck, scratch: FloatArray) {
        while (deck.speedFx.pending() > 0) {
            val wrote = deck.speedFx.drain(scratch, minOf(scratch.size, deck.speedFx.pending()))
            if (wrote <= 0) return
            deck.sink.write(scratch, wrote)
        }
    }

    // --- Clock + Automix -------------------------------------------------------------------

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(200)
                val deck = deckA ?: continue
                val err = deck.failed
                if (err != null) {
                    CrashLog.log("ffmpeg: deck failed: $err")
                    playingNow = false
                    onState {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            statusMessage = null,
                            errorMessage = "FFmpeg player: $err",
                        )
                    }
                    continue
                }
                if (deck.durationMs > 0) {
                    val positionMs = deck.positionMs()
                    onState {
                        if (it.isBuffering || it.durationMs <= 0L) {
                            it.copy(
                                isBuffering = false,
                                isPlaying = playingNow,
                                positionMs = positionMs,
                                durationMs = deck.durationMs,
                                statusMessage = "Streaming via FFmpeg (in-process)",
                                errorMessage = null,
                            )
                        } else {
                            it.copy(positionMs = positionMs)
                        }
                    }
                    position?.advancing = playingNow
                    position?.report(positionMs, System.nanoTime(), playingNow)
                    maybeStartCrossfade(deck)
                }
                if (deck.ended && !fading) {
                    playingNow = false
                    onEnded()
                }
            }
        }
    }

    /** Same arming rule as the mpv engine: resolve ahead of the window, ramp inside it. */
    private fun maybeStartCrossfade(deck: Deck) {
        if (!automix || fading || fadeJob != null || !playingNow || deckB != null) return
        val duration = deck.durationMs
        val fadeMs = fadeSeconds * 1000L
        if (duration <= 0 || duration < fadeMs * 3) return
        // Planning needs the analyses, which need minutes of runway; only look near the window.
        if (deck.positionMs() < duration - 34_000L) return
        val (nextIdx, nextSong) = peekNext() ?: return
        analyzer().request(nextSong, streamFor(nextSong), nextSong.durationMillis() / 1_000.0)
        analyzer().focusOn(deck.song.videoId, nextSong.videoId)
        val plan = smartPlan(deck, nextSong)
        // An album played through asks for no edit at all.
        if (plan?.transitionStyle == TransitionStyle.GAPLESS) return
        val windowMs = ((plan?.fadeSeconds ?: fadeSeconds.toDouble()) * 1000).toLong()
        if (duration < windowMs * 3) return
        if (deck.positionMs() < duration - windowMs - 4_000L) return
        fadeJob = scope.launch { runCrossfade(nextIdx, nextSong, windowMs, plan) }
    }

    /**
     * The analysed transition plan for this pair, or null for the fixed equal-power fade:
     * anything missing (models absent, either track unmeasured, a blocked plan) falls back to
     * the same ramp the engine has always run.
     */
    private fun smartPlan(deck: Deck, nextSong: Song): TransitionPlan? {
        if (!automix || tempo != 1.0) return null
        val analysis = analyzer().playbackAnalysisFor(deck.song.videoId)
        val nextAnalysis = analyzer().playbackAnalysisFor(nextSong.videoId)
        if (!analysis.isUsable || !nextAnalysis.isUsable) return null
        val plan = planTransition(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            currentTrack = deck.song.transitionInfo(deck.durationMs),
            nextTrack = nextSong.transitionInfo(nextSong.durationMillis()),
            currentTime = deck.positionMs() / 1_000.0,
            duration = deck.durationMs / 1_000.0,
            fadeSeconds = fadeSeconds.toDouble(),
            mode = CrossfadeMode.SMART,
            advanced = true,
        )
        if (plan.blocked || plan.fadeSeconds <= 0) return null
        CrashLog.log("automix: planned ${plan.transitionStyle} over ${"%.1f".format(plan.fadeSeconds)}s into '${nextSong.title}'")
        return plan
    }

    /**
     * Two-deck blend mirroring the mpv path: the standby decodes at gain 0, waits for the
     * fade window, then both decks ramp on the equal-power law (sin/cos, so constant power
     * with no dip) and the session flips to the incoming track at 50%, Android's HANDOFF_AT.
     */
    private suspend fun runCrossfade(nextIdx: Int, nextSong: Song, fadeMs: Long, plan: TransitionPlan? = null) {
        fading = true
        onMixing(true)
        try {
            val playable = resolvePlayable(nextSong) ?: return
            val standby = openDeck(nextSong, nextIdx, playable, startGain = 0f) ?: return
            standby.playingNow = true
            deckB = standby
            if (plan != null) {
                deckA?.transitionFilter?.flush()
                standby.transitionFilter.flush()
                if (plan.echoSeconds > 0.0) {
                    val echo = TransitionEcho(standby.sink.format.sampleRate, standby.sink.format.channels)
                    echo.configure(plan.echoSeconds)
                    deckA?.echo = echo
                }
            }

            // Hold for the fade window; bail if playback was interrupted.
            while (true) {
                val a = deckA ?: return
                if (!playingNow) return
                val dur = a.durationMs
                if (dur <= 0 || a.positionMs() >= dur - fadeMs) break
                delay(100)
            }

            val steps = (fadeMs / 100L).toInt().coerceAtLeast(10)
            var handedOff = false
            val rideGains = FloatArray(2)
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                if (plan != null) {
                    val outgoing = deckA
                    if (outgoing != null) TransitionRide.aim(plan, t, outgoing.transitionFilter, standby.transitionFilter)
                    TransitionRide.gains(plan, t, rideGains)
                    outgoing?.echoSend = TransitionRide.echoLevel(plan, t)
                } else {
                    rideGains[0] = cos(t * Math.PI / 2).toFloat().coerceIn(0f, 1f)
                    rideGains[1] = sin(t * Math.PI / 2).toFloat().coerceIn(0f, 1f)
                }
                deckA?.let {
                    it.fadeGain = rideGains[0]
                    updateGains(it)
                }
                standby.fadeGain = rideGains[1]
                updateGains(standby)
                val handoffAt = plan?.let { TransitionRide.handoffAt(it) } ?: 0.5f
                if (!handedOff && t >= handoffAt) {
                    handedOff = true
                    val old = deckA
                    deckA = standby
                    deckB = old
                    onState {
                        it.copy(
                            currentTrack = nextSong,
                            queueIndex = nextIdx,
                            isPlaying = true,
                            isBuffering = false,
                            positionMs = 0L,
                            durationMs = standby.durationMs,
                            statusMessage = "Streaming via FFmpeg (in-process)",
                            errorMessage = null,
                        )
                    }
                    onHandoff(nextIdx, nextSong)
                }
                delay(fadeMs / steps)
            }
            // Fade done: the outgoing deck (now deckB) falls silent and is discarded.
            val out = deckB
            deckB = null
            out?.discard()
            deckA?.let {
                it.fadeGain = 1f
                updateGains(it)
                it.echo = null
                // Glide the tone filter back to open rather than snapping it.
                it.transitionFilter.open()
            }
        } finally {
            fading = false
            onMixing(false)
            fadeJob = null
        }
    }

    override fun close() {
        releaseDecks()
        analyzer?.release()
        analyzer = null
    }
}
