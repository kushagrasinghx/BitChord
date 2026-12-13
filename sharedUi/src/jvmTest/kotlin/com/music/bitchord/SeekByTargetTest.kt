package com.music.bitchord

import com.music.bitchord.playback.seekByTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeekByTargetTest {
    @Test fun movesByTheStep() {
        assertEquals(15_000L, seekByTarget(10_000, 5_000, 60_000, 1_000))
        assertEquals(5_000L, seekByTarget(10_000, -5_000, 60_000, 1_000))
    }

    @Test fun stopsAtTheTrackBoundaries() {
        assertEquals(0L, seekByTarget(2_000, -5_000, 60_000, 1_000))
        assertNull(seekByTarget(0, -5_000, 60_000, 1_000))
        assertEquals(59_000L, seekByTarget(57_000, 5_000, 60_000, 1_000))
        assertNull(seekByTarget(59_500, 5_000, 60_000, 1_000))
    }

    @Test fun unknownDurationOnlyClampsTheStart() {
        assertEquals(15_000L, seekByTarget(10_000, 5_000, Long.MIN_VALUE + 1, 1_000))
    }
}
