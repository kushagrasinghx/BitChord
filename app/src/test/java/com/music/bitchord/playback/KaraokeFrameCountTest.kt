package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class KaraokeFrameCountTest {
    @Test fun keepsThreeMinuteStereoTrackAligned() {
        assertEquals(7_938_000.0, outputFrames(8_640_000, 48_000.0, 44_100), 0.0)
    }

    @Test fun overlappingWindowsStartAtTheirPlaybackPosition() {
        for (second in 0..600 step 12) {
            assertEquals(second * 44_100.0, outputFrames(second * 44_100, 44_100.0, 44_100), 0.0)
        }
    }
}
