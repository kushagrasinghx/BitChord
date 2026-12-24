package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Which rendition of a multi-rendition manifest a download keeps. */
class OfflineDashTest {

    private fun rep(id: String, codecs: String, bandwidth: Int, last: Int) = """
        <Representation id="$id" codecs="$codecs" bandwidth="$bandwidth" audioSamplingRate="44100">
        <SegmentTemplate timescale="44100" initialization="https://cdn/$id/0.mp4?a=1&amp;b=2"
            media="https://cdn/$id/${'$'}Number${'$'}.mp4?a=1&amp;b=2" startNumber="1">
        <SegmentTimeline><S d="176128" r="2"/><S d="$last"/></SegmentTimeline></SegmentTemplate></Representation>
    """

    /** The shape Tidal served on 2026-10-01: HE-AAC first, FLAC last. */
    private val tidal = """<?xml version='1.0'?><MPD type="static" mediaPresentationDuration="PT12S"><Period id="0">
        <AdaptationSet id="0" contentType="audio" mimeType="audio/mp4">
        ${rep("HEAACV1", "mp4a.40.5", 97002, 29960)}
        ${rep("AACLC", "mp4a.40.2", 321819, 26950)}
        ${rep("FLAC,44100,16", "flac", 900005, 24902)}
        </AdaptationSet></Period></MPD>"""

    @Test
    fun `keeps the flac rendition, not the first one listed`() {
        val plan = OfflineDash.parse(tidal)
        assertEquals("https://cdn/FLAC,44100,16/0.mp4?a=1&b=2", plan.initialization)
        assertEquals("https://cdn/FLAC,44100,16/4.mp4?a=1&b=2", plan.media.last())
        assertEquals(4, plan.media.size)
        // That rendition's own final segment, not the first rendition's.
        assertEquals(24902 / 44100.0, plan.seconds.last(), 1e-9)
    }

    @Test
    fun `without a lossless rendition takes the highest bandwidth`() {
        val plan = OfflineDash.parse(tidal.replace(Regex("""<Representation id="FLAC.*?</Representation>""", RegexOption.DOT_MATCHES_ALL), ""))
        assertEquals("https://cdn/AACLC/0.mp4?a=1&b=2", plan.initialization)
    }

    @Test
    fun `each representation keeps its own identity timing and codec`() {
        val plans = OfflineDash.plans(tidal)
        assertEquals(listOf("HEAACV1", "AACLC", "FLAC,44100,16"), plans.map { it.id })
        assertEquals(listOf("mp4a.40.5", "mp4a.40.2", "flac"), plans.map { it.codecs })
        assertEquals(listOf(97002L, 321819L, 900005L), plans.map { it.bandwidth })
        // The final segment belongs to each rendition's own timeline.
        assertEquals(listOf(29960 / 44100.0, 26950 / 44100.0, 24902 / 44100.0), plans.map { it.seconds.last() })
        assertEquals("https://cdn/HEAACV1/0.mp4?a=1&b=2", plans.first().initialization)
        assertEquals("https://cdn/FLAC,44100,16/4.mp4?a=1&b=2", plans.last().media.last())
    }

    @Test
    fun `one unreadable representation does not fail the others`() {
        // HE-AAC on a `$Time$` template this reader does not follow: the FLAC
        // rendition beside it is still the one a download keeps.
        val mixed = tidal.replace(
            "media=\"https://cdn/HEAACV1/${'$'}Number${'$'}.mp4",
            "media=\"https://cdn/HEAACV1/${'$'}Time${'$'}.mp4",
        )
        assertEquals(listOf("AACLC", "FLAC,44100,16"), OfflineDash.plans(mixed).map { it.id })
        assertEquals("https://cdn/FLAC,44100,16/0.mp4?a=1&b=2", OfflineDash.parse(mixed).initialization)
    }

    @Test
    fun `a manifest with no readable representation still fails`() {
        val unreadable = tidal.replace("${'$'}Number${'$'}", "${'$'}Time${'$'}")
        assertThrows(IllegalStateException::class.java) { OfflineDash.parse(unreadable) }
    }
}
