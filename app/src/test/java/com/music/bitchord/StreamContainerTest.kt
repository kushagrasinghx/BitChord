package com.music.bitchord

import androidx.media3.common.MimeTypes
import com.music.bitchord.playback.StreamContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamContainerTest {

    @Test
    fun `dash reopen changes virtual uri while preserving playback identity`() {
        val original = "bitchord://watch?v=iQnRCdtECl8&n=Wait&a=M83&d=344"

        val reopened = StreamContainer.markedForManifestReopen(
            original,
            "application/dash+xml",
        )

        assertNotEquals(original, reopened)
        assertEquals("$original&manifest_reopen=dash", reopened)
        assertTrue(StreamContainer.hasManifestReopenMarker(reopened))
    }

    @Test
    fun `hls source-track reopen preserves source parameters and fragment`() {
        val original = "bitchord://source?s=addon-1&t=track-2&n=Wait#part"

        assertEquals(
            "bitchord://source?s=addon-1&t=track-2&n=Wait&manifest_reopen=hls#part",
            StreamContainer.markedForManifestReopen(
                original,
                "application/x-mpegURL",
            ),
        )
    }

    @Test
    fun `reopen marker is only recognised in the query`() {
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=x#?manifest_reopen=dash"))
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=manifest_reopen=dash"))
        assertTrue(StreamContainer.hasManifestReopenMarker("bitchord://watch?manifest_reopen=hls&v=x"))
    }

    @Test
    fun `non-manifest mime does not force a source rebuild`() {
        val original = "bitchord://watch?v=iQnRCdtECl8"

        assertEquals(
            original,
            StreamContainer.markedForManifestReopen(original, "audio/flac"),
        )
    }

    @Test
    fun `extensionless dash stream uses declared manifest type`() {
        val url = "https://media.example.test/dash/track-1?token=fixture-dash"

        StreamContainer.declare(url, "dash")

        assertEquals(
            MimeTypes.APPLICATION_MPD,
            StreamContainer.manifestMimeOf(url),
        )
    }

    @Test
    fun `extensionless hls stream uses declared manifest type`() {
        val url = "https://media.example.test/stream/track-2?token=fixture-hls"

        StreamContainer.declare(url, "hls")

        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            StreamContainer.manifestMimeOf(url),
        )
    }

    @Test
    fun `manifest suffix remains detectable with signed query parameters`() {
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            StreamContainer.manifestMimeOf("https://media.example.test/audio.mpd?token=fixture"),
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            StreamContainer.manifestMimeOf("https://media.example.test/audio.m3u8?token=fixture"),
        )
    }

    @Test
    fun `declared transport takes precedence over a misleading suffix`() {
        val url = "https://media.example.test/audio.flac?token=fixture"

        StreamContainer.declare(url, "dash")

        assertEquals(
            MimeTypes.APPLICATION_MPD,
            StreamContainer.manifestMimeOf(url),
        )
    }

    @Test
    fun `extensionless audio without a transport declaration stays progressive`() {
        assertEquals(
            null,
            StreamContainer.manifestMimeOf("https://media.example.test/audio/track-3?token=fixture"),
        )
    }

}
