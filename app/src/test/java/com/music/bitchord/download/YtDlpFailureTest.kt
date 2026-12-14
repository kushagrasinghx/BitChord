package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The format failure that started this work, and the policy that answers it.
 *
 * Both halves matter: the exact error has to be recognised as a format
 * failure (otherwise it is never retried), and the retry has to move to a
 * different client rather than asking the same one again. These tests pin the
 * policy without needing a device or a network.
 */
class YtDlpFailureTest {

    @Test
    fun `the reported failure is a format failure`() {
        val message = "ERROR: [youtube] dQw4w9WgXcQ: Requested format is not available. " +
            "Use --list-formats for a list of available formats"
        assertEquals(YtDlpFailureKind.FORMAT, classifyYtDlpFailure(message))
    }

    @Test
    fun `a video with no formats at all is a format failure`() {
        assertEquals(
            YtDlpFailureKind.FORMAT,
            classifyYtDlpFailure(
                "ERROR: [youtube] jNQXAC9IVRw: No video formats found!; please report this issue",
            ),
        )
    }

    @Test
    fun `ffmpeg postprocessing is not mistaken for a format failure`() {
        assertEquals(
            YtDlpFailureKind.FFMPEG,
            classifyYtDlpFailure(
                "ERROR: Postprocessing: ffmpeg not found. Please install or provide the path using --ffmpeg-location",
            ),
        )
    }

    @Test
    fun `transport failures are network failures`() {
        assertEquals(
            YtDlpFailureKind.NETWORK,
            classifyYtDlpFailure("ERROR: unable to download video data: HTTP Error 403: Forbidden"),
        )
        assertEquals(
            YtDlpFailureKind.NETWORK,
            classifyYtDlpFailure("ERROR: [youtube] x: Read timed out"),
        )
    }

    @Test
    fun `a refusal from the extractor stays an extractor failure`() {
        assertEquals(
            YtDlpFailureKind.EXTRACTOR,
            classifyYtDlpFailure("ERROR: [youtube] BaW_jenozKc: This video is unavailable"),
        )
    }

    @Test
    fun `the detail is the last useful line without its log prefix`() {
        val message = """
            WARNING: [youtube] falling back to another client
            ERROR: [youtube] x: This video is unavailable
        """.trimIndent()
        assertEquals("This video is unavailable", ytDlpDetail("ERROR: [youtube] x: This video is unavailable"))
        assertEquals("This video is unavailable", ytDlpDetail(message))
        assertNull(ytDlpDetail("WARNING: only a warning"))
    }

    @Test
    fun `each failure kind says something the listener can act on`() {
        assertEquals(
            "This video has no downloadable audio",
            YtDlpFailureKind.FORMAT.userMessage(null),
        )
        assertEquals(
            "Couldn't reach YouTube — check your connection",
            YtDlpFailureKind.NETWORK.userMessage(null),
        )
        assertEquals(
            "The audio stream broke off before it finished — try again",
            YtDlpFailureKind.INCOMPLETE.userMessage(null),
        )
        assertEquals(
            "YouTube could not provide this video",
            YtDlpFailureKind.EXTRACTOR.userMessage(null),
        )
        assertEquals(
            "YouTube asked for a sign-in before sending this audio",
            YtDlpFailureKind.SIGN_IN.userMessage(null),
        )
        assertEquals(
            "The audio could not be converted to MP3",
            YtDlpFailureKind.FFMPEG.userMessage(null),
        )
        assertEquals(
            "The download finished without an audio file",
            YtDlpFailureKind.OUTPUT.userMessage(null),
        )
        assertEquals(
            "The downloader could not start",
            YtDlpFailureKind.INIT.userMessage(null),
        )
        assertEquals(
            "This video is unavailable",
            YtDlpFailureKind.EXTRACTOR.userMessage("This video is unavailable"),
        )
    }

    @Test
    fun `the selector prefers HTTPS and still falls back to any audio`() {
        assertEquals(
            "bestaudio[protocol=https]/best[protocol=https]/bestaudio/best",
            YtDlpFormatSelection.SELECTOR,
        )
        assertTrue(YtDlpFormatSelection.SELECTOR.startsWith("bestaudio"))
        assertTrue(YtDlpFormatSelection.SELECTOR.endsWith("/best"))
        assertTrue(YtDlpFormatSelection.SELECTOR.contains("[protocol=https]"))
        // No hardcoded YouTube format id: the selector has to follow what the
        // extractor actually offers for each video.
        assertFalse(Regex("""\b\d{2,3}\b""").containsMatchIn(YtDlpFormatSelection.SELECTOR))
    }

    @Test
    fun `the first client is the no-JavaScript one and a different client follows`() {
        val clients = YtDlpFormatSelection.CLIENTS
        assertEquals("visionos,android", clients.first())
        assertEquals("android", clients[1])
        assertNull(clients[2])
        assertEquals("visionos,android", clients.last())
        assertEquals(3, clients.distinct().size)
        assertTrue(YtDlpFormatSelection.ATTEMPTS.last().hlsPreferFfmpeg)
        assertFalse(YtDlpFormatSelection.ATTEMPTS.first().hlsPreferFfmpeg)
    }

    @Test
    fun `only plausibly recoverable failures try the next strategy`() {
        assertTrue(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.FORMAT, 0))
        assertTrue(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.EXTRACTOR, 0))
        assertTrue(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.INCOMPLETE, 0))
        assertTrue(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.SIGN_IN, 0))
        assertTrue(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.FORMAT, 1))

        assertFalse(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.NETWORK, 0))
        assertFalse(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.FFMPEG, 0))
        assertFalse(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.OUTPUT, 0))
        assertFalse(YtDlpFormatSelection.shouldTryNext(YtDlpFailureKind.INIT, 0))

        // The last attempt has no successor, so even a format failure stops
        // there instead of looping on the same request.
        assertFalse(
            YtDlpFormatSelection.shouldTryNext(
                YtDlpFailureKind.FORMAT,
                YtDlpFormatSelection.ATTEMPTS.lastIndex,
            ),
        )
    }

    @Test
    fun `cookie-less clients do not receive cookies`() {
        assertFalse(YtDlpFormatSelection.supportsCookies("visionos,android"))
        assertFalse(YtDlpFormatSelection.supportsCookies("android"))
        assertTrue(YtDlpFormatSelection.supportsCookies(null))
    }

    @Test
    fun `sign-in and incomplete stream failures are not format failures`() {
        assertEquals(
            YtDlpFailureKind.SIGN_IN,
            classifyYtDlpFailure("ERROR: [youtube] x: Sign in to confirm you're not a bot"),
        )
        assertEquals(
            YtDlpFailureKind.SIGN_IN,
            classifyYtDlpFailure("ERROR: [youtube] x: LOGIN_REQUIRED: Please sign in"),
        )
        assertEquals(
            YtDlpFailureKind.INCOMPLETE,
            classifyYtDlpFailure("ERROR: [download] Did not get any data blocks"),
        )
        assertEquals(
            YtDlpFailureKind.INCOMPLETE,
            classifyYtDlpFailure("[download] fragment not found; Skipping fragment 46"),
        )
    }

    @Test
    fun `the detail prefers the error over the progress lines after it`() {
        val message = """
            ERROR: [download] Did not get any data blocks
            [download] fragment not found; Skipping fragment 46 ...
            [download] 100% of   13.47MiB in 00:00:01
            [ExtractAudio] Destination: song.mp3
        """.trimIndent()
        assertEquals("Did not get any data blocks", ytDlpDetail(message))
    }

    @Test
    fun `a complete MP3 left after an HLS warning is kept, a short one is not`() {
        assertTrue(acceptSalvagedMp3(228_000L, 228_763L, 6_631_035L, sawExtraction = true))
        assertFalse(acceptSalvagedMp3(228_000L, 70_000L, 2_000_000L, sawExtraction = true))
        assertFalse(acceptSalvagedMp3(228_000L, null, 6_631_035L, sawExtraction = true))
        assertFalse(acceptSalvagedMp3(null, 200_000L, 6_631_035L, sawExtraction = false))
        assertTrue(acceptSalvagedMp3(null, 200_000L, 6_631_035L, sawExtraction = true))
    }

    @Test
    fun `the bundled extractor only replaces an older installed one`() {
        assertTrue(ytDlpVersionIsNewer("2026.12.13.232732", "2026.11.19.232656"))
        assertFalse(ytDlpVersionIsNewer("2026.11.19.232656", "2026.12.13.232732"))
        assertFalse(ytDlpVersionIsNewer("2026.12.13.232732", "2026.12.13.232732"))
        assertTrue(ytDlpVersionIsNewer("2026.12.13", "2026.12.2"))
    }

    @Test
    fun `http 403 and sabr client rejections fall back to the next download strategy`() {
        val sabr403 = YtDlpFailure(
            kind = YtDlpFailureKind.NETWORK,
            message = YtDlpFailureKind.NETWORK.userMessage(null),
            rawOutput = "WARNING: [youtube] x: YouTube may have enabled the SABR-only streaming experiment\n" +
                "ERROR: unable to download video data: HTTP Error 403: Forbidden",
        )
        assertTrue(YtDlpFormatSelection.shouldTryNext(sabr403, 0))
        assertFalse(
            YtDlpFormatSelection.shouldTryNext(
                sabr403,
                YtDlpFormatSelection.ATTEMPTS.lastIndex,
            ),
        )

        val offline = YtDlpFailure(
            kind = YtDlpFailureKind.NETWORK,
            message = YtDlpFailureKind.NETWORK.userMessage(null),
            rawOutput = "ERROR: [youtube] x: Read timed out",
        )
        assertFalse(YtDlpFormatSelection.shouldTryNext(offline, 0))
    }
}
