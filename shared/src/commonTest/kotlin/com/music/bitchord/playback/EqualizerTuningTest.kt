package com.music.azmusic.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EqualizerTuningTest {
    @Test fun nonfiniteControlsReturnToNeutral() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach {
            assertEquals(0f, safeEqualizerBalance(it))
            assertEquals(0f, safeEqualizerGain(it))
        }
        assertEquals(1f, safeEqualizerBalance(2f))
        assertEquals(-1f, safeEqualizerBalance(-2f))
        assertEquals(12f, safeEqualizerGain(20f))
        assertEquals(-12f, safeEqualizerGain(-20f))
    }

    @Test fun corruptBandKeepsOtherFrequenciesInPlace() {
        assertEquals(listOf(1f, 0f, 3f, 0f, 12f, -12f, 0f),
            parseEqualizerBands("1,broken,3,NaN,15,-15,Infinity,9"))
        assertEquals(List(7) { 0f }, parseEqualizerBands(null))
        assertEquals(listOf(1f, 0f, 3f, 0f, 0f, 0f, 0f), parseEqualizerBands("1,,3"))
    }

    @Test fun manualCurveNeverProducesNonfiniteGainsOrPreamp() {
        val curve = manualCurve(listOf(Float.NaN, Float.POSITIVE_INFINITY, -99f, 99f))
        assertTrue(curve.gainsDb.all { it.isFinite() })
        assertTrue(curve.preampDb.isFinite())
        assertEquals(-12f, curve.gainsDb[2])
        assertEquals(12f, curve.gainsDb[3])
    }
}
