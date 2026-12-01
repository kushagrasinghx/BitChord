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
    fun `a word must start a word, so One is not Someone`() {
        assertFalse(offlineQueryMatches("One by U2", "Someone Like You", "Adele"))
        assertTrue(offlineQueryMatches("One by U2", "One", "U2"))
    }

    @Test
    fun `the asked-for song outranks a looser match`() {
        val u2 = offlineMatchScore("One by U2", "One", "U2")
        val calvin = offlineMatchScore("One by U2", "One Kiss", "Calvin Harris")
        assertTrue("$u2 > $calvin", u2 > calvin)
        assertTrue(offlineMatchScore("hello adele", "Hello", "Adele") > offlineMatchScore("hello adele", "Hello", "Lionel Richie"))
    }

    @Test
    fun `the exact-title bonus survives punctuation and needs a word boundary`() {
        val exact = offlineMatchScore("don't stop me now", "Don't Stop Me Now", "Queen")
        val looser = offlineMatchScore("don't stop me now", "Don't Stop", "Queen")
        assertTrue("$exact > $looser", exact > looser)
        // "On" is not the start of the request "one by u2".
        assertTrue(offlineMatchScore("one by u2", "One", "U2") > offlineMatchScore("one by u2", "On", "U2"))
    }

    @Test
    fun `accents are folded both ways`() {
        assertTrue(offlineQueryMatches("Beyonce Halo", "Halo", "Beyoncé"))
        assertTrue(offlineQueryMatches("Beyoncé", "Halo", "Beyonce"))
    }

    @Test
    fun `scripts without spaces match anywhere in the title`() {
        assertTrue(offlineQueryMatches("駆ける", "夜に駆ける", "YOASOBI"))
    }

    @Test
    fun `punctuation and blank queries`() {
        assertTrue(offlineQueryMatches("don't stop me now", "Don't Stop Me Now", "Queen"))
        assertFalse(offlineQueryMatches("   ", "Hello", "Adele"))
    }
}
