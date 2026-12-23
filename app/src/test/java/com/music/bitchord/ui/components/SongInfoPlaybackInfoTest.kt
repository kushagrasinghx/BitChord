package com.music.bitchord.ui.components

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Song Info's Stream and Format rows must describe the playing audio stream,
 * not whichever track was last measured, and must leave out fields the
 * decoder or source did not state.
 */
class SongInfoPlaybackInfoTest {

    @Before
    fun setUp() {
        NerdStats.forgetLastSession()
    }

    private fun song(id: String) = Song(
        videoId = id,
        title = "Track",
        artist = "Artist",
        thumbnailUrl = null,
    )

    @Test
    fun addonFlacShowsMeasuredStreamAndDeclaredFormat() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1540,
            sampleRateHz = 96_000,
            channels = 2,
            bitDepth = 24,
            claimed = StreamFormat(codec = "flac", kbps = 1540, sampleRateHz = 96_000, bitDepth = 24),
            sourceName = "Tidal",
            mediaId = "flac-track",
        )

        assertEquals(
            "FLAC · 24-bit · 96 kHz · 1540 kbps · Stereo · Tidal",
            streamSummary(stats),
        )
        assertEquals("FLAC", formatSummary(stats))
    }

    @Test
    fun addonAlacShowsActualCodecDepthRateChannelsAndSource() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/alac",
            bitrateKbps = 1000,
            sampleRateHz = 48_000,
            channels = 2,
            bitDepth = 24,
            claimed = StreamFormat(codec = "alac", kbps = 1000, sampleRateHz = 48_000, bitDepth = 24),
            sourceName = "Apple Music",
            mediaId = "alac-track",
        )

        assertEquals(
            "ALAC · 24-bit · 48 kHz · 1000 kbps · Stereo · Apple Music",
            streamSummary(stats),
        )
        assertEquals("ALAC", formatSummary(stats))
    }

    @Test
    fun lossyStreamOmitsUnknownDepthAndUsesMeasuredCodecWhenSourceDeclaredNothing() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 160,
            sampleRateHz = 48_000,
            channels = 2,
            sourceName = "YouTube",
            mediaId = "youtube-track",
        )

        assertEquals(
            "Opus · 48 kHz · 160 kbps · Stereo · YouTube",
            streamSummary(stats),
        )
        assertEquals("Opus", formatSummary(stats))
    }

    @Test
    fun measuredMimeTypesMapToFormatNamesOnly() {
        val expected = mapOf(
            "audio/mp4a-latm" to "AAC",
            "audio/mpeg" to "MP3",
            "audio/opus" to "Opus",
            "audio/vorbis" to "Vorbis",
            "audio/flac" to "FLAC",
            "audio/alac" to "ALAC",
        )
        for ((mime, label) in expected) {
            val stats = NerdStats.Snapshot(
                mimeType = mime,
                bitrateKbps = 320,
                sampleRateHz = 48_000,
                channels = 2,
                bitDepth = 24,
                mediaId = mime,
            )
            assertEquals(label, formatSummary(stats))
        }
    }

    @Test
    fun streamStaysMeasuredWhenTheSourceClaimedAFormatItDidNotDeliver() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 160,
            sampleRateHz = 48_000,
            channels = 2,
            claimed = StreamFormat(codec = "flac", kbps = 1411, sampleRateHz = 96_000, bitDepth = 24),
            sourceName = "Addon",
            mediaId = "mismatch-track",
        )

        assertEquals("Opus · 48 kHz · 160 kbps · Stereo · Addon", streamSummary(stats))
        assertEquals("FLAC", formatSummary(stats))
    }

    @Test
    fun declaredLossyFormatKeepsItsLabelButDoesNotInventMissingStreamFields() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/mpeg",
            bitrateKbps = null,
            sampleRateHz = null,
            channels = 1,
            claimed = StreamFormat(codec = "mp3", kbps = 320),
            sourceName = "JioSaavn",
            mediaId = "mp3-track",
        )

        assertEquals("MP3 · Mono · JioSaavn", streamSummary(stats))
        assertEquals("MP3", formatSummary(stats))
    }

    @Test
    fun dsdUsesMegahertzAndBitDepth() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/dsd64",
            bitrateKbps = 5644,
            sampleRateHz = 2_822_400,
            channels = 2,
            bitDepth = 1,
            claimed = StreamFormat(codec = "dsf", sampleRateHz = 2_822_400),
            sourceName = "Local Storage",
            mediaId = "dsd-track",
        )

        assertEquals(
            "DSD64 · 1-bit · 2.8224 MHz · 5644 kbps · Stereo · Local Storage",
            streamSummary(stats),
        )
        assertEquals("DSF", formatSummary(stats))
    }

    @Test
    fun dolbyAtmosFormatWinsOverRawMeasuredSummary() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/eac3-joc",
            bitrateKbps = 768,
            sampleRateHz = 48_000,
            channels = 6,
            mediaId = "atmos-track",
        )

        assertEquals("E-AC-3 JOC · 48 kHz · 768 kbps · 6 channels", streamSummary(stats))
        assertEquals("Dolby Atmos", formatSummary(stats))
    }

    @Test
    fun streamAndFormatOmitUnknownFieldsRatherThanFabricatingDefaults() {
        val empty = NerdStats.Snapshot(
            mimeType = null,
            bitrateKbps = null,
            sampleRateHz = null,
            channels = null,
            mediaId = "silent",
        )

        assertNull(streamSummary(empty))
        assertNull(formatSummary(empty))

        val unknownFormat = StreamFormat()
        val claimedEmpty = NerdStats.Snapshot(
            mimeType = null,
            bitrateKbps = null,
            sampleRateHz = null,
            channels = null,
            claimed = unknownFormat,
            mediaId = "unknown",
        )
        assertNull(formatSummary(claimedEmpty))
    }

    @Test
    fun playbackDetailsMatchOnlyTheCurrentPlayingMediaItem() {
        val playing = song("playing")
        val queued = song("queued")
        val stats = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 900,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
            sourceName = "Unified Addon",
            mediaId = "playing",
        )

        NerdStats.onTrackTransition("playing")
        assertTrue(NerdStats.publish(stats, NerdStats.currentGeneration))
        val current = NerdStats.current.value
        assertNotNull(current)
        assertTrue(current!!.matchesSong(playing))
        assertFalse(current.matchesSong(queued))

        // A track transition publishes nothing until the new item is measured,
        // so the dialog must not show the old stream under a non-playing song.
        NerdStats.onTrackTransition("queued")
        assertNull(NerdStats.current.value)

        val upgraded = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1540,
            sampleRateHz = 96_000,
            channels = 2,
            bitDepth = 24,
            sourceName = "Qobuz",
            mediaId = "queued",
        )
        assertTrue(NerdStats.publish(upgraded, NerdStats.currentGeneration))
        assertEquals(
            "FLAC · 24-bit · 96 kHz · 1540 kbps · Stereo · Qobuz",
            streamSummary(NerdStats.current.value!!),
        )
    }
}
