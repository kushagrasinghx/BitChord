package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoodMediaIdTest {

    @Test
    fun `a category's id gives back its browse id and params`() {
        val params = "ggMPOg1uX1JOQWZFeDByc2Jm"
        assertEquals("FEmusic_moods_and_genres_category" to params, parseMoodMediaId(moodMediaId("FEmusic_moods_and_genres_category", params)))
    }

    @Test
    fun `no params comes back as none, not empty`() {
        assertEquals("FEmusic_x" to null, parseMoodMediaId(moodMediaId("FEmusic_x", null)))
        assertEquals("FEmusic_x" to null, parseMoodMediaId(moodMediaId("FEmusic_x", "")))
    }

    @Test
    fun `params with base64 padding and url-safe characters survive`() {
        val params = "ggMP-_Og1uX1JO==%3D"
        assertEquals(params, parseMoodMediaId(moodMediaId("FEmusic_x", params))?.second)
    }

    @Test
    fun `other ids are not categories`() {
        assertNull(parseMoodMediaId("playlist:PL123"))
        assertNull(parseMoodMediaId("explore"))
        assertNull(parseMoodMediaId("mood:"))
        assertNull(parseMoodMediaId("mood:|params"))
    }
}
