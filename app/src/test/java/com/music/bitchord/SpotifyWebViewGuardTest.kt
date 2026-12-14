package com.music.bitchord

import com.music.bitchord.auth.chromeVersionOf
import com.music.bitchord.data.canvas.isAllowedSpotifyWebUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyWebViewGuardTest {

    @Test
    fun `only Spotify origins can drive the token bridge`() {
        assertTrue(isAllowedSpotifyWebUrl("https://open.spotify.com/"))
        assertTrue(isAllowedSpotifyWebUrl("https://accounts.spotify.com/login"))
        assertFalse(isAllowedSpotifyWebUrl("https://open.spotify.com.evil.example/"))
        assertFalse(isAllowedSpotifyWebUrl("https://example.com/"))
        assertFalse(isAllowedSpotifyWebUrl("javascript:alert(1)"))
        assertFalse(isAllowedSpotifyWebUrl(null))
    }

    @Test
    fun `client hints take the Chrome version from the user agent`() {
        val ua = "Mozilla/5.0 (Linux; Android 15; Pixel 9a) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/143.0.7499.34 Mobile Safari/537.36"
        assertEquals("143" to "143.0.7499.34", chromeVersionOf(ua))
        assertEquals("143" to "143.0.0.0", chromeVersionOf("Chrome/143 Mobile"))
        assertNull(chromeVersionOf("Mozilla/5.0 Firefox/130.0"))
        assertNull(chromeVersionOf(null))
    }
}
