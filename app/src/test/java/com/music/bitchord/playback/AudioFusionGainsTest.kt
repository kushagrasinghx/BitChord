package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioFusionGainsTest {

    @Test
    fun equalPowerFusionGains_clampsBeforeStartAndAfterEnd() {
        val (beforeA, beforeB) = equalPowerFusionGains(tMs = 900L, t0Ms = 1_000L, durationMs = 550L)
        assertEquals(1f, beforeA, 1e-6f)
        assertEquals(0f, beforeB, 1e-6f)

        val (startA, startB) = equalPowerFusionGains(tMs = 1_000L, t0Ms = 1_000L, durationMs = 550L)
        assertEquals(1f, startA, 1e-6f)
        assertEquals(0f, startB, 1e-6f)

        val (endA, endB) = equalPowerFusionGains(tMs = 1_550L, t0Ms = 1_000L, durationMs = 550L)
        assertEquals(0f, endA, 1e-6f)
        assertEquals(1f, endB, 1e-6f)

        val (afterA, afterB) = equalPowerFusionGains(tMs = 2_000L, t0Ms = 1_000L, durationMs = 550L)
        assertEquals(0f, afterA, 1e-6f)
        assertEquals(1f, afterB, 1e-6f)
    }

    @Test
    fun equalPowerFusionGains_preservesConstantPowerAcrossTransition() {
        val t0 = 5_000L
        val duration = 550L
        for (elapsed in 0L..duration step 25L) {
            val (gainA, gainB) = equalPowerFusionGains(tMs = t0 + elapsed, t0Ms = t0, durationMs = duration)
            val powerSum = gainA * gainA + gainB * gainB
            assertEquals("Power sum at elapsed=$elapsed", 1f, powerSum, 1e-5f)
        }
    }
}
