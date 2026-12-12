package com.music.azmusic.data.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackTuningTest {
    @Test fun invalidValuesFallBackToNormalPlayback() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f).forEach {
            assertEquals(1f, safePlaybackMultiplier(it))
        }
    }
    @Test fun finiteValuesRespectSoundControlBounds() {
        assertEquals(0.5f, safePlaybackMultiplier(0.1f))
        assertEquals(2f, safePlaybackMultiplier(3f))
        assertEquals(1.2f, safePlaybackMultiplier(1.2f))
        assertEquals(0.5f, safePlaybackMultiplier(0.5f))
        assertEquals(2f, safePlaybackMultiplier(2f))
    }
}
