package com.music.azmusic.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VideoBackdropCapturePolicyTest {
    @Test fun neverCapturesInvisiblePausedOrUnrenderedVideo() {
        assertNull(videoBackdropCaptureInterval(3000, false, true, true))
        assertNull(videoBackdropCaptureInterval(3000, true, false, true))
        assertNull(videoBackdropCaptureInterval(3000, true, true, false))
        assertNull(videoBackdropCaptureInterval(3000, true, true, true, true))
    }
    @Test fun invalidOrDisabledIntervalsDoNotSpin() {
        assertNull(videoBackdropCaptureInterval(null, true, true, true))
        assertNull(videoBackdropCaptureInterval(0, true, true, true))
        assertNull(videoBackdropCaptureInterval(-1, true, true, true))
        assertEquals(250L, videoBackdropCaptureInterval(1, true, true, true))
        assertEquals(3000L, videoBackdropCaptureInterval(3000, true, true, true))
    }
}
