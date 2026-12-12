package com.music.bitchord

import com.music.bitchord.data.scrobbling.ResonanceManager
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ResonanceManagerTest {

    @Test
    fun `normalizeServer leaves empty unconfigured`() {
        assertEquals("", ResonanceManager.normalizeServer(null))
        assertEquals("", ResonanceManager.normalizeServer(""))
        assertEquals("", ResonanceManager.normalizeServer("   "))
    }

    @Test
    fun `normalizeServer adds https and strips trailing slash`() {
        assertEquals("https://resonance.env.pm", ResonanceManager.normalizeServer("resonance.env.pm"))
        assertEquals("https://resonance.env.pm", ResonanceManager.normalizeServer("https://resonance.env.pm/"))
        assertEquals("http://localhost:8080", ResonanceManager.normalizeServer("http://localhost:8080"))
    }

    @Test
    fun `normalizeServer rejects non-http schemes and paths`() {
        assertEquals("", ResonanceManager.normalizeServer("ftp://example.com"))
        assertEquals("", ResonanceManager.normalizeServer("https://example.com/api/v1"))
        assertEquals("", ResonanceManager.normalizeServer("https://exa mple.com"))
    }

    @Test
    fun `isConfigured needs all three`() {
        assertFalse(ResonanceManager.isConfigured("", "knucklehead", "key"))
        assertFalse(ResonanceManager.isConfigured("https://resonance.env.pm", "", "key"))
        assertFalse(ResonanceManager.isConfigured("https://resonance.env.pm", "knucklehead", ""))
        assertTrue(ResonanceManager.isConfigured("resonance.env.pm", "knucklehead", "key"))
    }

    @Test
    fun `listens url carries the username`() {
        assertEquals(
            "https://resonance.env.pm/api/v1/users/knucklehead/listens",
            ResonanceManager.listensUrl("https://resonance.env.pm/", "knucklehead"),
        )
    }

    @Test
    fun `username path segment is encoded`() {
        assertEquals(
            "https://resonance.env.pm/api/v1/users/a+b/listens",
            ResonanceManager.listensUrl("resonance.env.pm", "a b"),
        )
    }

    @Test
    fun `control characters survive JSON escaping`() {
        val value = "line1\rline2\tTabbed\\path\"quoted\"\u0001"
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(
            "{\"track\":\"${ResonanceManager.escapeJson(value)}\"}",
        ).jsonObject.getValue("track").jsonPrimitive.content
        assertEquals(value, parsed)
    }

    @Test
    fun `listened_at is RFC 3339`() {
        val iso = ResonanceManager.listenedAtIso(1_767_225_600L)
        assertEquals("2026-01-01T00:00:00Z", iso)
        // Parses back to the same instant.
        assertEquals(1_767_225_600L, Instant.parse(iso).epochSecond)
    }

    @Test
    fun `implausible timestamps clamp to now`() {
        val before = System.currentTimeMillis() / 1000L
        val iso = ResonanceManager.listenedAtIso(0L)
        val after = System.currentTimeMillis() / 1000L
        val parsed = Instant.parse(iso).epochSecond
        assertTrue(parsed in before - 1..after + 1)
    }

    @Test
    fun `threshold defaults to 45 percent`() {
        assertEquals(100_800L, ResonanceManager.thresholdMs(224_000L, 45))
    }

    @Test
    fun `threshold honors the chosen percent`() {
        assertEquals(200_000L, ResonanceManager.thresholdMs(200_000L, 100))
        assertEquals(20_000L, ResonanceManager.thresholdMs(200_000L, 10))
    }

    @Test
    fun `threshold clamps out-of-range percents`() {
        assertEquals(200_000L, ResonanceManager.thresholdMs(200_000L, 150))
        assertEquals(2_000L, ResonanceManager.thresholdMs(200_000L, 0))
    }

    @Test
    fun `threshold is unknown without a duration`() {
        assertEquals(-1L, ResonanceManager.thresholdMs(0L, 45))
        assertEquals(-1L, ResonanceManager.thresholdMs(-5L, 45))
    }
}
