package com.music.azmusic.ui.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerBackdropMotionTest {
    @Test fun orbitClosesOnBothAxes() {
        for (vertical in listOf(false, true)) {
            assertEquals(playerBackdropDrift(0f, vertical), playerBackdropDrift((2 * PI).toFloat(), vertical), 0.00001f)
        }
    }
    @Test fun driftStaysInsideOverscanForVideoAndArtwork() {
        for (step in 0..1000) {
            val phase = (step / 1000.0 * 2 * PI).toFloat()
            // Six percent enlargement gives three percent margin on each edge.
            assertTrue(abs(playerBackdropDrift(phase, false) * 0.022f) < 0.03f)
            assertTrue(abs(playerBackdropDrift(phase, true) * 0.022f * 0.6f) < 0.03f)
            assertTrue(abs(playerBackdropDrift(phase, false) * 0.010f) < 0.03f)
        }
    }
}
