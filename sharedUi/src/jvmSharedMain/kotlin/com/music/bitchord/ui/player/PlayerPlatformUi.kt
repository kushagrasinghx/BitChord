package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.drawscope.DrawScope

/** Milliseconds on the clock `SystemClock.uptimeMillis` reads on the phone. */
internal expect fun uptimeMillis(): Long

/** Whether `Modifier.blur` actually blurs here, rather than being a no-op. */
internal expect val renderEffectBlurSupported: Boolean

/** Holds off the display's idle timeout for as long as [enabled]. */
@Composable
internal expect fun KeepScreenOn(enabled: Boolean)

/** The app's language, as a BCP 47 tag. */
@Composable
internal expect fun appLanguageTag(): String

/**
 * Back, for one of the player's own layers. Call order is priority order: a
 * later call is the one back reaches first while both are enabled. On the
 * desktop, back is Escape.
 */
@Composable
expect fun PlayerBackHandler(enabled: Boolean, onBack: () -> Unit)

/**
 * Whether a scroll that runs out inside a [PlayerDrawer] should drag the drawer
 * with it.
 *
 * True only where scrolling *is* dragging. On the phone a finger both scrolls
 * the list and moves the drawer, so a pull down past the top of the list has to
 * carry the drawer — the way a sheet with a list in it behaves. On the desktop
 * the list is scrolled by the wheel, which is not a drag at all, and by the time
 * it arrives as a nested scroll the two are indistinguishable: a drawer that
 * took its leftover would slide out from under a reader who was only scrolling.
 * There it keeps to its own gesture, a held drag.
 */
internal expect val drawerFollowsListScroll: Boolean

/**
 * Draws [block] clipped to the rectangle given, moved down by [dy] pixels.
 *
 * On the phone this is a plain clip and translate. Skia on the desktop places
 * glyphs at sub-pixel precision across a line but snaps them to whole pixels
 * down it, so a lyric lifted by a fraction of a pixel stays put and then jumps
 * a whole one — a two-pixel rise becomes three steps. The desktop's version
 * moves the fractional part through a filtered layer instead.
 */
internal expect fun DrawScope.clipShiftedDown(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    dy: Float,
    block: DrawScope.() -> Unit,
)

/**
 * Returns a launcher that opens the platform file picker for `.lrc` / `.txt`
 * files and delivers the decoded text to [onLoaded], or invokes [onError] if
 * the chosen file cannot be read or is not valid text. Null on targets where
 * file picking is unsupported.
 */
@Composable
internal expect fun rememberLyricsFilePicker(
    onLoaded: (String) -> Unit,
    onError: () -> Unit,
): (() -> Unit)?

internal fun readLyricsStream(stream: java.io.InputStream, maxBytes: Int): String? {
    val buffer = ByteArray(8 * 1024)
    val out = java.io.ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return decodeLyricsBytes(out.toByteArray())
}

internal fun decodeLyricsBytes(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    val hasUtf16LeBom = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()
    val hasUtf16BeBom = bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()
    val text = when {
        hasUtf16LeBom -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        hasUtf16BeBom -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> {
            // Reject obvious binary files (audio, images, archives) picked by mistake.
            if (bytes.any { it == 0.toByte() }) return null
            String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }
    return text.takeIf { it.isNotBlank() }
}
