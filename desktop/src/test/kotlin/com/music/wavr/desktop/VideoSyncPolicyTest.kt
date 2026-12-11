package com.music.wavr.desktop

import com.music.wavr.desktop.player.VideoSyncPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The rules that hold the music-video picture to the audio clock. These are the
 * numbers the Android player uses; the tests pin them so a later tweak cannot
 * quietly turn every small offset into a seek.
 */
class VideoSyncPolicyTest {

    @Test
    fun `a picture within the ignore window is left alone`() {
        assertEquals(
            VideoSyncPolicy.Action.HOLD,
            VideoSyncPolicy.playingAction(driftSeconds = 0.020, msSinceSeek = 5_000, buffering = false),
        )
        assertEquals(
            VideoSyncPolicy.Action.HOLD,
            VideoSyncPolicy.playingAction(driftSeconds = -0.025, msSinceSeek = 5_000, buffering = false),
        )
    }

    @Test
    fun `a small offset is caught up by the rate, not by a seek`() {
        assertEquals(
            VideoSyncPolicy.Action.NUDGE,
            VideoSyncPolicy.playingAction(driftSeconds = 0.200, msSinceSeek = 5_000, buffering = false),
        )
        // Exactly on the seek threshold is still a nudge: the seek is for what is past it.
        assertEquals(
            VideoSyncPolicy.Action.NUDGE,
            VideoSyncPolicy.playingAction(driftSeconds = VideoSyncPolicy.SEEK_DRIFT_SECONDS, msSinceSeek = 0, buffering = false),
        )
    }

    @Test
    fun `a large offset seeks, but never twice while one is landing`() {
        assertEquals(
            VideoSyncPolicy.Action.SEEK,
            VideoSyncPolicy.playingAction(driftSeconds = -0.900, msSinceSeek = VideoSyncPolicy.SEEK_COOLDOWN_MS, buffering = false),
        )
        assertEquals(
            VideoSyncPolicy.Action.HOLD,
            VideoSyncPolicy.playingAction(driftSeconds = -0.900, msSinceSeek = 400, buffering = false),
        )
    }

    @Test
    fun `buffering holds the picture wherever it is`() {
        assertEquals(
            VideoSyncPolicy.Action.HOLD,
            VideoSyncPolicy.playingAction(driftSeconds = 3.0, msSinceSeek = 10_000, buffering = true),
        )
    }

    @Test
    fun `the rate bends toward the audio and stops at ten percent`() {
        assertEquals(1f, VideoSyncPolicy.speedFor(0.0), 0.0001f)
        assertEquals(1f, VideoSyncPolicy.speedFor(0.020), 0.0001f)
        // Picture behind the audio: play it faster.
        assertEquals(1.1f, VideoSyncPolicy.speedFor(-0.100), 0.0001f)
        // Picture ahead: wait for the audio.
        assertEquals(0.9f, VideoSyncPolicy.speedFor(0.100), 0.0001f)
        assertEquals(0.9f, VideoSyncPolicy.speedFor(2.0), 0.0001f)
        assertEquals(1.1f, VideoSyncPolicy.speedFor(-2.0), 0.0001f)
    }

    @Test
    fun `paused, the picture lands on the exact frame so a scrub shows where it lands`() {
        assertTrue(VideoSyncPolicy.shouldLandOnFrame(0.200, msSinceSeek = 500))
        assertFalse(VideoSyncPolicy.shouldLandOnFrame(0.200, msSinceSeek = 50))
        assertFalse(VideoSyncPolicy.shouldLandOnFrame(0.030, msSinceSeek = 500))
    }

    @Test
    fun `a seek aims slightly ahead of the audio`() {
        assertEquals(10.25, VideoSyncPolicy.seekTarget(10.0), 0.0001)
    }

    @Test
    fun `the picture is compared often enough to keep lyrics and video together`() {
        assertTrue(VideoSyncPolicy.TICK_MS <= 500)
        assertTrue(VideoSyncPolicy.SEEK_LEAD_SECONDS < VideoSyncPolicy.SEEK_DRIFT_SECONDS)
    }
}
