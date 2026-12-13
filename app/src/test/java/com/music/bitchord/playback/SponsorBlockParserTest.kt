package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockParserTest {

    @Test
    fun `parseSkipSegments parses and sorts valid segments`() {
        val raw = """
            [
              {"segment":[45.5,60.0],"category":"outro","UUID":"u2"},
              {"segment":[0.0,12.25],"category":"music_offtopic","UUID":"u1"},
              {"segment":[10.0,10.0],"category":"sponsor","UUID":"bad"}
            ]
        """.trimIndent()

        val parsed = SponsorBlockClient.parseSkipSegments(raw)

        assertEquals(2, parsed.size)
        assertEquals(0L, parsed[0].startMs)
        assertEquals(12250L, parsed[0].endMs)
        assertEquals("music_offtopic", parsed[0].category)
        assertEquals(45500L, parsed[1].startMs)
        assertEquals(60000L, parsed[1].endMs)
    }

    @Test
    fun `parseSkipSegments returns empty for non-json or 404 text`() {
        assertTrue(SponsorBlockClient.parseSkipSegments("Not Found").isEmpty())
        assertTrue(SponsorBlockClient.parseSkipSegments("").isEmpty())
    }

    @Test
    fun `findSegmentToSkip matches active range and respects skippedKeys and end guard`() {
        val segments = listOf(
            SkipSegment(startMs = 5000L, endMs = 15000L, category = "intro", uuid = "k1"),
        )

        val match = SponsorBlockClient.findSegmentToSkip(6000L, segments, emptySet())
        assertEquals("k1", match?.uuid)

        // Already skipped
        assertNull(SponsorBlockClient.findSegmentToSkip(6000L, segments, setOf("k1")))

        // Within 250ms end guard
        assertNull(SponsorBlockClient.findSegmentToSkip(14800L, segments, emptySet()))
    }

    @Test
    fun `isEligibleVideoId accepts 11-char remote ids and rejects local uris`() {
        assertTrue(SponsorBlockClient.isEligibleVideoId("dQw4w9WgXcQ", null))
        assertFalse(SponsorBlockClient.isEligibleVideoId("dQw4w9WgXcQ", "content://media/1"))
        assertFalse(SponsorBlockClient.isEligibleVideoId("local:12345", null))
    }
}
