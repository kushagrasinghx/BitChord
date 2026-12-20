package com.music.wavr.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.player.DesktopCanvasRepository
import com.music.wavr.desktop.player.MpvPlayerEngine
import com.music.wavr.desktop.player.MpvVideoCore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import java.io.File

/**
 * FIX5 verification harness — not part of the app UI. Run with Gradle:
 *
 *   ./gradlew :desktop:fix5Harness -Pfix5args="canvas"
 *   ./gradlew :desktop:fix5Harness -Pfix5args="automix /path/a.mp3 /path/b.mp3"
 *
 * canvas:  looks up real animated artwork through DesktopCanvasRepository
 *          (Apple -> Tidal -> Community, the same providers Android runs) and
 *          decodes the clip through MpvVideoCore, the same core the Now
 *          Playing canvas surface uses. Prints the lookup result, the decode
 *          position advancing, and writes two frames a few seconds apart to
 *          /tmp/fix5_canvas_a.png and /tmp/fix5_canvas_b.png so motion can be
 *          eyeballed, not assumed.
 *
 * automix: runs the real MpvPlayerEngine on two local audio files with
 *          Automix on and a short fade, and logs the playhead, the "mixing"
 *          flag that drives the sharedUi "Mixing" label, every crossfade
 *          ramp step (both decks' volumes), and the queue advance.
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "automix" -> runAutomixHarness(args.drop(1))
        else -> runCanvasHarness()
    }
}

private fun runCanvasHarness() = runBlocking {
    val probes = listOf(
        Song(videoId = "harness-ghb", title = "get him back!", artist = "Olivia Rodrigo", thumbnailUrl = null),
        Song(videoId = "harness-birds", title = "birds of a feather", artist = "Billie Eilish", thumbnailUrl = null),
    )
    var artwork = DesktopCanvasRepository.canvasFor(probes[0])
    println("[canvas] '${probes[0].title}' by '${probes[0].artist}' -> $artwork")
    if (artwork == null) {
        artwork = DesktopCanvasRepository.canvasFor(probes[1])
        println("[canvas] '${probes[1].title}' by '${probes[1].artist}' -> $artwork")
    }
    if (artwork == null) {
        println("[canvas] FAIL: no canvas found from any provider")
        return@runBlocking
    }
    println("[canvas] clip: ${artwork.url} (source=${artwork.source}, matched title=${artwork.title})")

    val core = MpvVideoCore()
    core.setTargetSize(720, 720)
    if (!core.loadLooping(artwork.url)) {
        println("[canvas] FAIL: MpvVideoCore could not load the clip (libmpv present? set WAVR_MPV_LIB_DIR)")
        return@runBlocking
    }
    var savedA = false
    repeat(25) { i ->
        delay(1_000)
        val frame: ImageBitmap? = core.latestFrame.value
        println(
            "[canvas] t=${i + 1}s position=${"%.2f".format(core.positionSeconds())} " +
                "rendered=${core.renderedFrame} aspect=${core.streamAspect} frame=${frame != null}",
        )
        if (core.renderedFrame && frame != null && !savedA) {
            savePng(frame, "/tmp/fix5_canvas_a.png")
            savedA = true
            println("[canvas] wrote /tmp/fix5_canvas_a.png")
        }
        if (i == 22) {
            frame?.let { savePng(it, "/tmp/fix5_canvas_b.png"); println("[canvas] wrote /tmp/fix5_canvas_b.png") }
        }
    }
    core.close()
    println("[canvas] done")
}

private fun savePng(bitmap: ImageBitmap, path: String) {
    val skia = bitmap.asSkiaBitmap()
    val image = SkiaImage.makeFromBitmap(skia)
    val data = image.encodeToData(EncodedImageFormat.PNG) ?: return
    File(path).writeBytes(data.bytes)
}

private fun runAutomixHarness(args: List<String>) = runBlocking {
    val fileA = args.getOrNull(0)
    val fileB = args.getOrNull(1)
    if (fileA == null || fileB == null) {
        println("[automix] usage: automix /path/to/a.mp3 /path/to/b.mp3")
        return@runBlocking
    }
    val engine = MpvPlayerEngine(
        onTrackStarted = { song -> println("[automix] onTrackStarted: ${song.title}") },
    )
    engine.debugListener = { line -> println("[automix] $line") }
    engine.configure(
        customMpvPath = "",
        audioQualityKbps = Int.MAX_VALUE,
        gapless = false,
        autoplay = false,
        videoMode = false,
        volume = 80,
        automix = true,
        automixFadeSeconds = 6,
    )
    val trackA = Song(videoId = "local-a", title = "Tone A", artist = "Harness", thumbnailUrl = null, localPath = fileA, durationText = "0:45")
    val trackB = Song(videoId = "local-b", title = "Tone B", artist = "Harness", thumbnailUrl = null, localPath = fileB, durationText = "0:45")
    engine.playTracks(listOf(trackA, trackB), 0)
    repeat(60) {
        val st = engine.state.value
        println(
            "[state] idx=${st.queueIndex} track='${st.currentTrack?.title}' pos=${st.positionMs}ms " +
                "dur=${st.durationMs}ms playing=${st.isPlaying} mixing=${engine.mixing.value} " +
                "status='${st.statusMessage}' error='${st.errorMessage}'",
        )
        delay(1_000)
    }
    engine.close()
    println("[automix] done")
}
