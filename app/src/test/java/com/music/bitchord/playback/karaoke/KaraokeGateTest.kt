package com.music.bitchord.playback.karaoke

import com.music.bitchord.playback.karaoke.KaraokeDevice.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class KaraokeGateTest {
    /** The bar the device gate applies, in times real time. */
    private val minSpeed = 1.8

    @Test
    fun `a single cold window does not ban a phone whose other windows keep up`() {
        // The first window opened the model session or fought for the CPU; the median
        // of the three is a comfortable window, so the phone passes.
        assertEquals(Verdict.Capable, KaraokeGate.verdict(listOf(0.5, 3.0, 2.5), minSpeed))
    }

    @Test
    fun `a median window at or past the bar passes`() {
        assertEquals(Verdict.Capable, KaraokeGate.verdict(listOf(2.0, 2.4, 3.0), minSpeed))
        assertEquals(Verdict.Capable, KaraokeGate.verdict(listOf(1.8, 1.8, 1.8), minSpeed))
    }

    @Test
    fun `a median window under the bar is too slow, however fast one window was`() {
        assertEquals(Verdict.TooSlow, KaraokeGate.verdict(listOf(3.0, 1.0, 1.2), minSpeed))
        assertEquals(Verdict.TooSlow, KaraokeGate.verdict(listOf(1.0, 1.1, 1.2), minSpeed))
    }

    @Test
    fun `fewer than three windows settles nothing, fast or slow`() {
        assertEquals(Verdict.Unknown, KaraokeGate.verdict(emptyList(), minSpeed))
        assertEquals(Verdict.Unknown, KaraokeGate.verdict(listOf(3.0), minSpeed))
        assertEquals(Verdict.Unknown, KaraokeGate.verdict(listOf(3.0, 3.0), minSpeed))
        assertEquals(Verdict.Unknown, KaraokeGate.verdict(listOf(0.5, 0.6), minSpeed))
    }

    @Test
    fun `the median is the middle speed, not the mean`() {
        assertEquals(2.5, KaraokeGate.median(listOf(0.5, 3.0, 2.5)), 0.0)
        assertEquals(1.2, KaraokeGate.median(listOf(3.0, 1.0, 1.2)), 0.0)
    }
}
