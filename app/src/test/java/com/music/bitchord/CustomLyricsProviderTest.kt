package com.music.bitchord

import com.music.bitchord.data.lyrics.CustomLyricsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomLyricsProviderTest {

    @Test
    fun `bare host becomes https`() {
        assertEquals("https://lyrics.example.com", CustomLyricsProvider.normalizeBaseUrl("lyrics.example.com"))
        assertEquals("https://lyrics.example.com", CustomLyricsProvider.normalizeBaseUrl("https://lyrics.example.com/"))
        assertEquals("http://192.168.1.5:8080", CustomLyricsProvider.normalizeBaseUrl("http://192.168.1.5:8080"))
    }

    @Test
    fun `unusable addresses are refused`() {
        assertTrue(runCatching { CustomLyricsProvider.normalizeBaseUrl("") }.isFailure)
        assertTrue(runCatching { CustomLyricsProvider.normalizeBaseUrl("gopher://x") }.isFailure)
        assertTrue(runCatching { CustomLyricsProvider.normalizeBaseUrl("https://a/b") }.isFailure)
        assertTrue(runCatching { CustomLyricsProvider.normalizeBaseUrl("https://a b") }.isFailure)
    }

    @Test
    fun `labels are required and capped`() {
        assertEquals("Home server", CustomLyricsProvider.validatedLabel("  Home server  "))
        assertEquals(40, CustomLyricsProvider.validatedLabel("x".repeat(100)).length)
        assertTrue(runCatching { CustomLyricsProvider.validatedLabel("   ") }.isFailure)
    }

    @Test
    fun `host is shown for display`() {
        val provider = CustomLyricsProvider(label = "Home", baseUrl = "lyrics.example.com")
        assertEquals("lyrics.example.com", provider.host)
    }
}
