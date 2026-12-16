package com.music.bitchord.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtMusicLoginUrlTest {

    @Test
    fun `allows normal http and https urls in webview`() {
        assertEquals(
            LoginUrlAction.AllowInWebView,
            classifyLoginNavigation("https://accounts.google.com/v3/signin/identifier"),
        )
        assertEquals(
            LoginUrlAction.AllowInWebView,
            classifyLoginNavigation("https://music.youtube.com/"),
        )
        assertEquals(
            LoginUrlAction.AllowInWebView,
            classifyLoginNavigation("about:blank"),
        )
    }

    @Test
    fun `extracts http fallback url from intent redirect`() {
        val intentUrl =
            "intent://music.youtube.com/#Intent;scheme=https;package=com.google.android.apps.youtube.music;" +
                "S.browser_fallback_url=https%3A%2F%2Fmusic.youtube.com%2F%3Fauthuser%3D0;end"

        assertEquals(
            "https://music.youtube.com/?authuser=0",
            extractIntentFallbackUrl(intentUrl),
        )
        assertEquals(
            LoginUrlAction.LoadFallback("https://music.youtube.com/?authuser=0"),
            classifyLoginNavigation(intentUrl),
        )
    }

    @Test
    fun `blocks intent redirect without http fallback and non-http schemes`() {
        val playStoreIntent =
            "intent://details?id=com.google.android.apps.youtube.music#Intent;scheme=market;package=com.android.vending;end"

        assertNull(extractIntentFallbackUrl(playStoreIntent))
        assertEquals(
            LoginUrlAction.BlockExternalScheme,
            classifyLoginNavigation(playStoreIntent),
        )
        assertEquals(
            LoginUrlAction.BlockExternalScheme,
            classifyLoginNavigation("market://details?id=com.google.android.apps.youtube.music"),
        )
    }
}
