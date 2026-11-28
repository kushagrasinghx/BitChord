package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineQueryMatchesTest {

    @Test
    fun `a spoken title by artist finds the song`() {
        assertTrue(offlineQueryMatches("Hello by Adele", "Hello", "Adele"))
        assertTrue(offlineQueryMatches("adele hello", "Hello", "Adele"))
    }

    @Test
    fun `every meaningful word has to match`() {
        assertFalse(offlineQueryMatches("Hello by Lionel", "Hello", "Adele"))
    }

    @Test
    fun `short titles still match when they are the whole query`() {
        assertTrue(offlineQueryMatches("Up", "Up", "Shania Twain"))
    }

    @Test
    fun `non-Latin titles match`() {
        assertTrue(offlineQueryMatches("夜に駆ける", "夜に駆ける", "YOASOBI"))
        assertTrue(offlineQueryMatches("Кино группа крови", "Группа крови", "Кино"))
    }

    @Test
    fun `punctuation and blank queries`() {
        assertTrue(offlineQueryMatches("don't stop me now", "Don't Stop Me Now", "Queen"))
        assertFalse(offlineQueryMatches("   ", "Hello", "Adele"))
    }
}
