package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class CrossfadeLengthTest {

    @Test
    fun `crossfade length steps a second at a time between off and twelve seconds`() {
        assertEquals(1, CrossfadeLength.step(0, +1))
        assertEquals(0, CrossfadeLength.step(0, -1))
        assertEquals(CrossfadeLength.MAX_SECONDS, CrossfadeLength.step(12, +1))
        assertEquals(11, CrossfadeLength.step(12, -1))
        // A value saved by an older build outside the range is pulled back in.
        assertEquals(CrossfadeLength.MAX_SECONDS, CrossfadeLength.step(30, 0))
    }
}
