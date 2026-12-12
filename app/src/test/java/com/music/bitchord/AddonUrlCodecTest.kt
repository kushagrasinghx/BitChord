package com.music.bitchord

import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.AddonUrlCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * Accepting `{"url":"<base>"}` as a shareable encoded string.
 *
 * The blob hides the host while it travels (chat, screenshot, QR), then
 * decodes back to the same base URL the paste of the URL itself would give.
 */
class AddonUrlCodecTest {

    @Test
    fun `encode then decode round-trips the base url`() {
        val base = "https://addon.example.com/abc123"
        val blob = AddonUrlCodec.encode(base)

        assertEquals(base, AddonUrlCodec.decode(blob))
        // Share-safe: URL-safe alphabet, no padding to lose in a chat box.
        assert(!blob.contains('+') && !blob.contains('/') && !blob.contains('='))
    }

    @Test
    fun `plain json pasted directly decodes too`() {
        assertEquals(
            "https://addon.example.com/tok",
            AddonUrlCodec.decode("""{"url":"https://addon.example.com/tok"}"""),
        )
    }

    @Test
    fun `standard base64 with padding and whitespace decodes`() {
        val plain = """{"url":"https://addon.example.com/x"}"""
        val standard = Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        val spaced = standard.chunked(8).joinToString("\n  ")

        assertEquals("https://addon.example.com/x", AddonUrlCodec.decode(spaced))
    }

    @Test
    fun `normalizeBase lands an encoded share on the same base as the url`() {
        val base = "https://addon.example.com/abc123"
        val blob = AddonUrlCodec.encode("$base/manifest.json")

        assertEquals(base, AddonClient.normalizeBase(blob))
        assertEquals(base, AddonClient.normalizeBase("  $base/  "))
    }

    @Test
    fun `resolve leaves plain urls and garbage untouched`() {
        val plain = "https://addon.example.com/abc123"
        assertEquals(plain, AddonUrlCodec.resolve(plain))
        assertEquals("not a share", AddonUrlCodec.resolve("not a share"))
        assertNull(AddonUrlCodec.decode("not a share"))
        assertNull(AddonUrlCodec.decode("https://addon.example.com/x"))
    }
}
