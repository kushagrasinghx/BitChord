package com.music.bitchord

import com.music.bitchord.data.sources.addon.cleartextAddonRefusal
import com.music.bitchord.data.sources.isLocalNetworkHost
import com.music.bitchord.data.webdav.WebDavConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleartextSourceTest {

    @Test
    fun `release builds refuse plain-HTTP addons with an actionable message`() {
        val refusal = cleartextAddonRefusal("http://192.168.1.10:8080", cleartextAllowed = false)
        assertNotNull(refusal)
        assertNotNull(refusal!!.contains("HTTPS"))
        assertNull(cleartextAddonRefusal("https://addon.example", cleartextAllowed = false))
    }

    @Test
    fun `debug builds still allow local HTTP addon development`() {
        assertNull(cleartextAddonRefusal("http://127.0.0.1:8080", cleartextAllowed = true))
    }

    @Test
    fun `release builds refuse plain-HTTP WebDAV`() {
        val refusal = WebDavConfig.cleartextRefusal("http://dav.local", cleartextAllowed = false)
        assertNotNull(refusal)
        assertNull(WebDavConfig.cleartextRefusal("https://dav.example", cleartextAllowed = false))
        assertNull(WebDavConfig.cleartextRefusal("http://dav.local", cleartextAllowed = true))
    }

    @Test
    fun `prod allows plain HTTP only to this phone and the local network`() {
        listOf(
            "localhost", "127.0.0.1", "::1", "[::1]",
            "192.168.1.10", "10.0.0.5", "172.20.3.4", "100.101.102.103",
            "fd12:3456::1", "nas.local", "NAS.LOCAL.",
        ).forEach { assertTrue(it, isLocalNetworkHost(it)) }
        listOf(
            "addon.example", "8.8.8.8", "172.32.0.1", "169.254.169.254",
            "fe80::1", "local", "evil.local.example.com", "fcc.gov",
        ).forEach { assertFalse(it, isLocalNetworkHost(it)) }
    }
}
