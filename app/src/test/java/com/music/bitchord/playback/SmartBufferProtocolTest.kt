package com.music.bitchord.playback

import com.music.bitchord.data.sources.StreamFormat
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
    fun `a stream profile drives range size concurrency and handover checks`() {
        val mp3 = SmartBufferProtocol.profileFor(
            format = StreamFormat(codec = "mp3", kbps = 128),
            durationSec = 180,
            totalBytes = 2_880_000,
            url = "https://cdn.example/audio",
        )
        assertEquals(16_000.0, mp3.bytesPerSecond!!, 0.01)
        assertEquals(64_000L, mp3.chunkBytes)
        assertEquals(128L * 1024, mp3.seekAheadBytes)
        val lowChunk = SmartBufferProtocol.chunkBytesFor(2L * 1024 * 1024, mp3, Long.MAX_VALUE, Long.MAX_VALUE)
        assertEquals(2L * 1024 * 1024, lowChunk)
        assertEquals(2, SmartBufferProtocol.maxParallelRanges(mp3, lowChunk, hardMax = 4))
        assertEquals(16L * 1024, SmartBufferProtocol.handoverCheckBytes(mp3, 256L * 1024))
        assertEquals(128L * 1024, SmartBufferProtocol.seekAheadBytesFor(mp3, Long.MAX_VALUE))

        val hires = SmartBufferProtocol.profileFor(
            format = StreamFormat(codec = "flac", sampleRateHz = 192_000, bitDepth = 24),
            durationSec = 12,
            totalBytes = 15_000_000,
            url = "https://cdn.example/hires",
        )
        assertEquals(4L * 1024 * 1024, hires.chunkBytes)
        assertEquals(2L * 1024 * 1024, hires.seekAheadBytes)
        assertEquals(
            4L * 1024 * 1024,
            SmartBufferProtocol.chunkBytesFor(2L * 1024 * 1024, hires, Long.MAX_VALUE, Long.MAX_VALUE),
        )
        assertEquals(
            1L * 1024 * 1024,
            SmartBufferProtocol.chunkBytesFor(2L * 1024 * 1024, hires, Long.MAX_VALUE, 1L * 1024 * 1024),
        )
        assertEquals(2, SmartBufferProtocol.maxParallelRanges(hires, hires.chunkBytes, hardMax = 4))
        assertEquals(256L * 1024, SmartBufferProtocol.handoverCheckBytes(hires, 256L * 1024))

        // Lossless metadata without an explicit bitrate uses an uncompressed
        // stereo upper bound (not a file extension guess).
        val cd = SmartBufferProtocol.profileFor(
            format = StreamFormat(codec = "flac", sampleRateHz = 44_100, bitDepth = 16),
            durationSec = null,
            totalBytes = null,
            url = "https://cdn.example/audio",
        )
        assertEquals(44_100.0 * 16 * 2 / 8, cd.bytesPerSecond!!, 0.01)
        assertEquals(176_400L, SmartBufferProtocol.handoverCheckBytes(cd, 256L * 1024))
    }

    @Test
    fun `url mime and bitrate supply a profile when no format was carried`() {
        val format = SmartBufferProtocol.formatFromUrl(
            "https://rr1.googlevideo.com/videoplayback?mime=audio%2Fflac&bitrate=1411200",
        )
        assertEquals("flac", format?.codec)
        assertEquals(1411, format?.kbps)
        val profile = SmartBufferProtocol.profileFor(
            format = null,
            durationSec = null,
            totalBytes = null,
            url = "https://rr1.googlevideo.com/videoplayback?mime=audio%2Fflac&bitrate=1411200",
        )
        assertEquals(1411 * 125.0, profile.bytesPerSecond!!, 0.01)
        assertNull(SmartBufferProtocol.formatFromUrl("https://cdn.example/audio.flac"))
    }

    @Test
    fun `recognised containers are named and anything else is refused`() {
        assertEquals("flac", SmartBufferProtocol.containerExtension("fLaC\u0000\u0000".toBytes()))
        assertEquals("webm", SmartBufferProtocol.containerExtension(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0)))
        assertEquals("m4a", SmartBufferProtocol.containerExtension("\u0000\u0000\u0000 ftypM4A ".toBytes()))
        assertEquals("mp3", SmartBufferProtocol.containerExtension("ID3\u0004".toBytes()))
        assertEquals("wav", SmartBufferProtocol.containerExtension("RIFF\u0000\u0000\u0000\u0000WAVE".toBytes()))
        assertEquals("dsf", SmartBufferProtocol.containerExtension("DSD ".toBytes()))
        assertEquals("dff", SmartBufferProtocol.containerExtension("FRM8".toBytes()))
        assertEquals("aac", SmartBufferProtocol.containerExtension("ID3\u0004".toBytes(), codecHint = "aac"))
        // ADTS sync (layer bits zero) must not be labelled MP3.
        assertEquals(
            "aac",
            SmartBufferProtocol.containerExtension(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0, 0)),
        )
        // MPEG-2 ADTS (ID=1, layer=00).
        assertEquals(
            "aac",
            SmartBufferProtocol.containerExtension(byteArrayOf(0xFF.toByte(), 0xF9.toByte(), 0, 0)),
        )
        assertEquals(
            "mp3",
            SmartBufferProtocol.containerExtension(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0, 0)),
        )

        assertNull(SmartBufferProtocol.containerExtension("HTTP/1.1 200 OK".toBytes()))
        assertNull(SmartBufferProtocol.containerExtension("{\"error\":\"nope\"}".toBytes()))
        assertFalse(SmartBufferProtocol.looksLikeAudio("<!doctype html>".toBytes()))
        assertTrue(SmartBufferProtocol.looksLikeAudio("fLaC....".toBytes()))
    }

    @Test
    fun `logged urls keep their identity and drop their values`() {
        assertEquals(
            "https://sp-ad-fa.audio.tidal.com/mediatracks/blob/0.mp4?token=…&exp=…",
            SmartBufferProtocol.describeUrl(
                "https://sp-ad-fa.audio.tidal.com/mediatracks/blob/0.mp4?token=secret~sig&exp=123#frag",
            ),
        )
        assertEquals("https://host.example/a", SmartBufferProtocol.describeUrl("https://host.example/a"))
        assertEquals("bitchord://watch?v=…", SmartBufferProtocol.describeUrl("bitchord://watch?v=abc"))
        assertEquals(
            "https://dav.example/music/a.flac",
            SmartBufferProtocol.describeUrl("https://alice:hunter2@dav.example/music/a.flac"),
        )
    }

    @Test
    fun `format from url uses extension hint only when a query string is present`() {
        // Container extensions never name a codec: Tidal serves both AAC and
        // FLAC inside .mp4 segments, so the manifest must decide.
        assertNull(
            SmartBufferProtocol.formatFromUrl(
                "https://sp-ad-fa.audio.tidal.com/mediatracks/blob/0.mp4?token=abc123",
            ),
        )

        // An unambiguous audio extension with a token query can supply a hint.
        val segment = SmartBufferProtocol.formatFromUrl(
            "https://sp-ad-fa.audio.tidal.com/mediatracks/blob/0.flac?token=abc123",
        )
        assertEquals("flac", segment?.codec)

        // Vanity URL with extension but no query: extension alone is not enough.
        assertNull(
            SmartBufferProtocol.formatFromUrl("https://cdn.example/audio.flac"),
        )

        // Query with mime= still takes precedence over extension.
        val mimeFirst = SmartBufferProtocol.formatFromUrl(
            "https://example.com/stream.xyz?mime=audio%2Fflac",
        )
        assertEquals("flac", mimeFirst?.codec)

        // No query, no extension: null.
        assertNull(
            SmartBufferProtocol.formatFromUrl("https://cdn.example/stream"),
        )
        assertNull(
            SmartBufferProtocol.formatFromUrl("https://cdn.example/stream?"),
        )
    }

    /** Latin-1 so every byte in the string is one byte on disk. */
    private fun String.toBytes() = toByteArray(Charsets.ISO_8859_1)
}
