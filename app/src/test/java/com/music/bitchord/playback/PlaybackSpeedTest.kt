package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PlaybackSpeedTest {

    @Test
    fun `stepping moves by one notch and stays between half and double speed`() {
        assertEquals(1.05f, PlaybackSpeed.step(1f, +1), 0.0001f)
        assertEquals(0.95f, PlaybackSpeed.step(1f, -1), 0.0001f)
        assertEquals(PlaybackSpeed.MIN, PlaybackSpeed.step(0.5f, -1), 0.0001f)
        assertEquals(PlaybackSpeed.MAX, PlaybackSpeed.step(2f, +1), 0.0001f)
    }

    @Test
    fun `repeated steps land exactly on notches, without float drift`() {
        var speed = PlaybackSpeed.MIN
        repeat(30) { speed = PlaybackSpeed.step(speed, +1) }
        assertEquals(2.0f, speed, 0f)
        repeat(20) { speed = PlaybackSpeed.step(speed, -1) }
        assertEquals(1.0f, speed, 0f)
        assertTrue(PlaybackSpeed.isNormal(speed))
    }

    @Test
    fun `clamp snaps any stored value onto the range and the notches`() {
        assertEquals(0.5f, PlaybackSpeed.clamp(0.1f), 0f)
        assertEquals(2.0f, PlaybackSpeed.clamp(3.5f), 0f)
        assertEquals(1.25f, PlaybackSpeed.clamp(1.2499f), 0f)
        assertEquals(1.0f, PlaybackSpeed.clamp(Float.NaN), 0f)
    }

    @Test
    fun `slider fraction and speed map onto each other`() {
        assertEquals(PlaybackSpeed.MIN, PlaybackSpeed.speedAt(0f), 0f)
        assertEquals(PlaybackSpeed.MAX, PlaybackSpeed.speedAt(1f), 0f)
        assertEquals(PlaybackSpeed.MIN, PlaybackSpeed.speedAt(-1f), 0f)
        for (hundredths in 50..200 step 5) {
            val speed = hundredths / 100f
            assertEquals(speed, PlaybackSpeed.speedAt(PlaybackSpeed.fractionOf(speed)), 0f)
        }
    }

    @Test
    fun `normal means exactly one times`() {
        assertTrue(PlaybackSpeed.isNormal(1f))
        assertFalse(PlaybackSpeed.isNormal(1.05f))
        assertFalse(PlaybackSpeed.isNormal(0.95f))
    }

    @Test
    fun `label drops trailing zeros and follows the locale's decimal mark`() {
        assertEquals("1×", PlaybackSpeed.label(1f, Locale.US))
        assertEquals("1.5×", PlaybackSpeed.label(1.5f, Locale.US))
        assertEquals("1.25×", PlaybackSpeed.label(1.25f, Locale.US))
        assertEquals("0.75×", PlaybackSpeed.label(0.75f, Locale.US))
        assertEquals("1,25×", PlaybackSpeed.label(1.25f, Locale.GERMANY))
    }
}
