package com.music.wavr.desktop.player

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.playback.PlaybackPosition
import com.music.wavr.desktop.CrashLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

/**
 * Emergency audio backend for when mpv cannot start or its IPC pipe never connects
 * (the Windows build-28 failure: "Could not connect to mpv IPC socket"). Plays an
 * AAC/m4a copy of the same stream through JavaFX's MediaPlayer, which is pure Java +
 * bundled natives: nothing to install, no pipe, no external process.
 *
 * Kept at feature parity where the platform allows it: play / pause / seek / volume /
 * mute and the Automix two-deck crossfade with the same equal-power (sin/cos) law and
 * the same 50% session handoff as the mpv path and Android's CrossfadeController.
 *
 * Honest platform limits (JavaFX media has no API for these):
 *  - No equalizer / audio-filter chain. The opt-in Audio EQ does nothing here.
 *  - Speed maps to MediaPlayer.rate, which shifts pitch (mpv's audio-pitch-correction
 *    keeps pitch). Approximation only.
 *  - No gapless flag; crossfade is the only transition.
 *  - JavaFX's HTTP client cannot send the User-Agent/header set a minted stream URL
 *    sometimes demands, so a URL that plays in mpv can still refuse here.
 *  - Local files only when the container is one JavaFX decodes (m4a/mp3/aac/mp4/wav);
 *    a downloaded opus/webm file is skipped in favour of resolving m4a online.
 *
 * Every track play tries mpv first; this engine takes over only after an mpv failure
 * and is released the moment mpv connects again. UNTESTED on a real Windows machine
 * (compile-verified only).
 */
class JfxFallbackEngine(
    private val scope: CoroutineScope,
) : Closeable {

    // --- Delegates, supplied by MpvPlayerEngine when the fallback engages ---------

    /** Next queue entry to fade into, mirroring the engine's peekNextIndex. Null = plain EOF advance. */
    var peekNext: () -> Pair<Int, Song>? = { null }

    /** m4a/AAC URL (or playable local file) for a track; null when unresolvable. */
    var resolvePlayable: suspend (Song) -> String? = { null }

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

    // --- Settings mirrored from the engine ----------------------------------------

    @Volatile private var volumeFrac: Double = 0.85
    @Volatile private var muted: Boolean = false
    @Volatile private var rate: Double = 1.0
    @Volatile private var automix: Boolean = false
    @Volatile private var fadeSeconds: Int = 10

    // --- Decks ---------------------------------------------------------------------

    private class Deck(url: String) {
        val player: javafx.scene.media.MediaPlayer = javafx.scene.media.MediaPlayer(javafx.scene.media.Media(url))

        @Volatile var positionMs: Long = 0L
        @Volatile var durationMs: Long = 0L
        @Volatile var ended: Boolean = false
        @Volatile var failed: String? = null
    }

    private var deckA: Deck? = null // audible primary
    private var deckB: Deck? = null // standby during a crossfade
    private var pollJob: Job? = null
    private var fadeJob: Job? = null

    @Volatile private var fading: Boolean = false
    @Volatile private var playingNow: Boolean = false

    /** False when the JavaFX media stack cannot start on this machine; the caller keeps the old error path. */
    val isAvailable: Boolean by lazy {
        runCatching {
            Class.forName("javafx.scene.media.MediaPlayer")
            startToolkit()
        }.onFailure { CrashLog.log("fallback: JavaFX media unavailable: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(false)
    }

    private fun startToolkit(): Boolean {
        val latch = CountDownLatch(1)
        runCatching { javafx.application.Platform.startup { latch.countDown() } }
            .onFailure {
                // "Toolkit already initialized" is success by another name.
                if (it.message?.contains("already", ignoreCase = true) == true) latch.countDown()
            }
        return latch.await(15, TimeUnit.SECONDS)
    }

    /** Run [block] on the JavaFX thread and wait for it. Every deck touch goes through here. */
    private fun <T> fxCall(block: () -> T): T {
        if (javafx.application.Platform.isFxApplicationThread()) return block()
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        javafx.application.Platform.runLater {
            result = runCatching(block)
            latch.countDown()
        }
        if (!latch.await(15, TimeUnit.SECONDS)) error("JavaFX thread did not answer")
        return result!!.getOrThrow()
    }

    private fun mediaUri(urlOrPath: String): String =
        if (urlOrPath.startsWith("http://") || urlOrPath.startsWith("https://")) urlOrPath
        else File(urlOrPath).toURI().toString()

    private fun newDeck(urlOrPath: String, volume: Double): Deck = fxCall {
        val d = Deck(mediaUri(urlOrPath))
        d.player.volume = volume.coerceIn(0.0, 1.0)
        d.player.isMute = muted
        if (rate != 1.0) d.player.rate = rate
        d.player.setOnReady { d.durationMs = d.player.media.duration.toMillis().toLong() }
        d.player.currentTimeProperty().addListener { _, _, t -> d.positionMs = t.toMillis().toLong() }
        d.player.setOnEndOfMedia { d.ended = true }
        d.player.setOnError { d.failed = d.player.error?.message ?: "media error" }
        d
    }

    // --- Engine-facing controls ----------------------------------------------------

    fun setAutomix(enabled: Boolean, fadeSecs: Int) {
        automix = enabled
        fadeSeconds = fadeSecs.coerceIn(3, 30)
        if (!enabled) cancelCrossfade()
    }

    fun setVolume(volume0100: Int) {
        volumeFrac = volume0100.coerceIn(0, 100) / 100.0
        runCatching { fxCall { deckA?.player?.volume = volumeFrac } }
    }

    fun setMuted(m: Boolean) {
        muted = m
        runCatching { fxCall { deckA?.player?.isMute = m; deckB?.player?.isMute = m } }
    }

    fun setRate(r: Double) {
        rate = r.coerceIn(0.5, 2.0)
        runCatching { fxCall { deckA?.player?.rate = rate; deckB?.player?.rate = rate } }
    }

    fun play(urlOrPath: String) {
        stopDecks()
        playingNow = false
        onState { it.copy(isBuffering = true, isPlaying = false, statusMessage = "Starting fallback player…", errorMessage = null) }
        val deck = runCatching { newDeck(urlOrPath, volumeFrac) }
            .onFailure { CrashLog.log("fallback: cannot open media: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
        if (deck == null) {
            onState { it.copy(isBuffering = false, errorMessage = "Fallback player cannot open this stream") }
            return
        }
        deckA = deck
        runCatching { fxCall { deck.player.play() } }
        playingNow = true
        startPolling()
        CrashLog.log("fallback: playing")
    }

    fun togglePlayPause() {
        val deck = deckA ?: return
        playingNow = !playingNow
        runCatching { fxCall { if (playingNow) deck.player.play() else deck.player.pause() } }
        onState { it.copy(isPlaying = playingNow) }
        position?.report(deck.positionMs, System.nanoTime(), playingNow)
    }

    fun seekTo(positionMs: Long) {
        val deck = deckA ?: return
        runCatching {
            fxCall { deck.player.seek(javafx.util.Duration.millis(positionMs.toDouble())) }
        }
        deck.positionMs = positionMs
        onState { it.copy(positionMs = positionMs) }
        position?.report(positionMs, System.nanoTime(), playingNow)
    }

    fun stopPlayback() {
        cancelCrossfade()
        playingNow = false
        stopDecks()
    }

    /** mpv recovered: drop every deck so the next fallback entry starts clean. */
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
        if (fading) {
            val b = deckB
            deckB = null
            runCatching { fxCall { b?.player?.stop(); b?.player?.dispose() } }
            runCatching { fxCall { deckA?.player?.volume = volumeFrac } }
        }
        fading = false
        onMixing(false)
    }

    private fun stopDecks() {
        val a = deckA
        val b = deckB
        deckA = null
        deckB = null
        runCatching {
            fxCall {
                a?.player?.stop(); a?.player?.dispose()
                b?.player?.stop(); b?.player?.dispose()
            }
        }
    }

    // --- Clock + Automix -------------------------------------------------------------

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(200)
                val deck = deckA ?: continue
                val err = deck.failed
                if (err != null) {
                    CrashLog.log("fallback: media error: $err")
                    playingNow = false
                    onState {
                        it.copy(
                            isBuffering = false,
                            isPlaying = false,
                            statusMessage = null,
                            errorMessage = "Fallback player: $err",
                        )
                    }
                    continue
                }
                if (deck.durationMs > 0) {
                    onState {
                        if (it.isBuffering || it.durationMs <= 0L) {
                            it.copy(isBuffering = false, isPlaying = playingNow, durationMs = deck.durationMs, statusMessage = "Streaming via fallback player (JavaFX)", errorMessage = null)
                        } else {
                            it.copy(positionMs = deck.positionMs)
                        }
                    }
                    position?.advancing = playingNow
                    position?.report(deck.positionMs, System.nanoTime(), playingNow)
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
        if (deck.positionMs < duration - fadeMs - 4_000L) return
        val (nextIdx, nextSong) = peekNext() ?: return
        fadeJob = scope.launch { runCrossfade(nextIdx, nextSong, fadeMs) }
    }

    /**
     * Two-deck blend mirroring the mpv path: standby preloads paused at volume 0, waits
     * for the fade window, then both decks ramp on the equal-power law (sin/cos, so
     * sin^2+cos^2=1 holds constant power with no dip) and the session flips to the
     * incoming track at 50%, Android's HANDOFF_AT.
     */
    private suspend fun runCrossfade(nextIdx: Int, nextSong: Song, fadeMs: Long) {
        fading = true
        onMixing(true)
        try {
            val url = resolvePlayable(nextSong) ?: return
            val standby = runCatching { newDeck(url, 0.0) }
                .onFailure { CrashLog.log("fallback: crossfade preload failed: ${it.message}") }
                .getOrNull() ?: return
            deckB = standby

            // Hold for the fade window; bail if playback was interrupted.
            while (true) {
                val a = deckA ?: return
                if (!playingNow) return
                val dur = a.durationMs
                if (dur <= 0 || a.positionMs >= dur - fadeMs) break
                delay(100)
            }

            runCatching { fxCall { standby.player.play() } }
            val target = volumeFrac
            val steps = (fadeMs / 100L).toInt().coerceAtLeast(10)
            var handedOff = false
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val primaryVol = (cos(t * Math.PI / 2) * target).coerceIn(0.0, 1.0)
                val nextVol = (sin(t * Math.PI / 2) * target).coerceIn(0.0, 1.0)
                runCatching {
                    fxCall {
                        deckA?.player?.volume = primaryVol
                        standby.player.volume = nextVol
                    }
                }
                if (!handedOff && t >= 0.5f) {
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
                            durationMs = nextSong.durationMillis(),
                            statusMessage = "Streaming via fallback player (JavaFX)",
                            errorMessage = null,
                        )
                    }
                    onHandoff(nextIdx, nextSong)
                }
                delay(fadeMs / steps)
            }
            // Fade done: the outgoing deck (now deckB) falls silent and is disposed.
            val out = deckB
            deckB = null
            runCatching { fxCall { out?.player?.stop(); out?.player?.dispose() } }
            runCatching { fxCall { deckA?.player?.volume = volumeFrac } }
        } finally {
            fading = false
            onMixing(false)
            fadeJob = null
        }
    }

    override fun close() {
        releaseDecks()
    }
}
