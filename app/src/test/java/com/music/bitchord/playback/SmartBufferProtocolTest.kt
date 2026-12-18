package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decisions Smart Track Buffering makes, without a player or a network.
 */
class SmartBufferProtocolTest {

    @Test
    fun `content length comes from clen and ignores other parameters`() {
        assertEquals(
            4_194_304L,
            SmartBufferProtocol.contentLengthFromQuery(
                "https://rr1.googlevideo.com/videoplayback?expire=1&clen=4194304&mime=audio%2Fwebm",
            ),
        )
    }

    @Test
    fun `a url without clen states no length`() {
        assertNull(SmartBufferProtocol.contentLengthFromQuery("https://cdn.example/audio.flac"))
        assertNull(SmartBufferProtocol.contentLengthFromQuery("https://cdn.example/a?clen=x"))
        assertNull(SmartBufferProtocol.contentLengthFromQuery("https://cdn.example/a?clen=0"))
    }

    @Test
    fun `a content range is read as start end and total`() {
        val range = SmartBufferProtocol.parseContentRange("bytes 1048576-2097151/4194304")
        assertEquals(1_048_576L, range?.start)
        assertEquals(2_097_151L, range?.end)
        assertEquals(4_194_304L, range?.total)
    }

    @Test
    fun `a malformed content range is refused rather than guessed at`() {
        assertNull(SmartBufferProtocol.parseContentRange(null))
        assertNull(SmartBufferProtocol.parseContentRange("items 0-1/2"))
        assertNull(SmartBufferProtocol.parseContentRange("bytes 5-2/10"))
        assertNull(SmartBufferProtocol.parseContentRange("bytes 0-1/*"))
        // The last byte is total - 1; a range ending at or past the total
        // cannot be appended.
        assertEquals(
            SmartBufferProtocol.ContentRange(0, 9, 10),
            SmartBufferProtocol.parseContentRange("bytes 0-9/10"),
        )
        assertNull(SmartBufferProtocol.parseContentRange("bytes 0-10/10"))
        assertNull(SmartBufferProtocol.parseContentRange("bytes 0-99/10"))
        assertNull(SmartBufferProtocol.parseContentRange("bytes -1-1/10"))
    }

    @Test
    fun `byte counts map onto the four states`() {
        assertEquals(SmartTrackBuffer.State.BUFFERING, SmartBufferProtocol.stateOf(0, 100))
        assertEquals(SmartTrackBuffer.State.PARTIALLY_BUFFERED, SmartBufferProtocol.stateOf(40, 100))
        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartBufferProtocol.stateOf(100, 100))
        // A provider that stated no total can never be called complete.
        assertEquals(SmartTrackBuffer.State.PARTIALLY_BUFFERED, SmartBufferProtocol.stateOf(40, 0))
    }

    @Test
    fun `the next range never runs past the end of the track`() {
        assertEquals(1_000L, SmartBufferProtocol.nextChunk(0, 1_000, 2_000))
        assertEquals(400L, SmartBufferProtocol.nextChunk(600, 1_000, 2_000))
        assertEquals(0L, SmartBufferProtocol.nextChunk(1_000, 1_000, 2_000))
    }

    @Test
    fun `a window grows while throughput keeps up and collapses when it drops`() {
        // First measurement sets the bar.
        assertEquals(1, SmartBufferProtocol.nextWindow(1, 100.0, 0.0, max = 4))
        // Keeping up with the best grows it, one at a time, up to the ceiling.
        assertEquals(2, SmartBufferProtocol.nextWindow(1, 100.0, 100.0, max = 4))
        assertEquals(4, SmartBufferProtocol.nextWindow(3, 90.0, 100.0, max = 4))
        assertEquals(4, SmartBufferProtocol.nextWindow(4, 90.0, 100.0, max = 4))
        // A rate that has fallen well behind is a fluctuating connection: back
        // to one request so playback keeps the bandwidth.
        assertEquals(1, SmartBufferProtocol.nextWindow(4, 20.0, 100.0, max = 4))
        // In between: hold.
        assertEquals(2, SmartBufferProtocol.nextWindow(2, 60.0, 100.0, max = 4))
        // Never below one.
        assertEquals(1, SmartBufferProtocol.nextWindow(1, 1.0, 100.0, max = 4))
    }

    @Test
    fun `a swap is refused during a crossfade and near the end of a track`() {
        assertFalse(SmartBufferProtocol.swapSafe(120_000, 15_000, crossfading = true))
        assertFalse(SmartBufferProtocol.swapSafe(10_000, 15_000, crossfading = false))
        assertTrue(SmartBufferProtocol.swapSafe(120_000, 15_000, crossfading = false))
        // An unknown duration is not a reason to withhold a copy already on disk.
        assertTrue(SmartBufferProtocol.swapSafe(-1, 15_000, crossfading = false))
    }

    @Test
    fun `recognised containers are named and anything else is refused`() {
        assertEquals("flac", SmartBufferProtocol.containerExtension("fLaC\u0000\u0000".toBytes()))
        assertEquals("webm", SmartBufferProtocol.containerExtension(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0)))
        assertEquals("m4a", SmartBufferProtocol.containerExtension("\u0000\u0000\u0000 ftypM4A ".toBytes()))
        assertEquals("mp3", SmartBufferProtocol.containerExtension("ID3\u0004".toBytes()))
        assertEquals("wav", SmartBufferProtocol.containerExtension("RIFF\u0000\u0000\u0000\u0000WAVE".toBytes()))

        assertNull(SmartBufferProtocol.containerExtension("HTTP/1.1 200 OK".toBytes()))
        assertNull(SmartBufferProtocol.containerExtension("{\"error\":\"nope\"}".toBytes()))
        assertFalse(SmartBufferProtocol.looksLikeAudio("<!doctype html>".toBytes()))
        assertTrue(SmartBufferProtocol.looksLikeAudio("fLaC....".toBytes()))
    }

    /** Latin-1 so every byte in the string is one byte on disk. */
    private fun String.toBytes() = toByteArray(Charsets.ISO_8859_1)
}
