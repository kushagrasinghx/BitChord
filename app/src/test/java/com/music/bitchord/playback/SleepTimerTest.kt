package com.music.bitchord.playback

import androidx.media3.common.Player
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SleepTimerTest {

    // SleepTimer is a process-wide object: leave it off for whichever test runs next.
    @After
    fun turnOff() = SleepTimer.cancel()

    @Test
    fun `a custom duration arms a deadline that many minutes out`() {
        SleepTimer.startAfterTrack()
        SleepTimer.start(95)

        assertEquals(95, SleepTimer.minutes.value)
        assertFalse("a duration replaces end-of-song", SleepTimer.afterTrack.value)
        assertTrue(SleepTimer.isRunning)
        // elapsedRealtime is 0 under unit tests, so the deadline is the duration itself.
        assertEquals(95 * 60_000L, SleepTimer.deadline.value)
        assertEquals(95 * 60_000L, SleepTimer.remainingMs())
    }

    @Test
    fun `end of song replaces a running duration`() {
        SleepTimer.start(95)
        SleepTimer.startAfterTrack()

        assertTrue(SleepTimer.afterTrack.value)
        assertNull(SleepTimer.minutes.value)
        assertNull(SleepTimer.deadline.value)
        assertNull("no countdown for end of song", SleepTimer.remainingMs())
        assertTrue(SleepTimer.isRunning)
    }

    @Test
    fun `cancel turns off a duration and end of song alike`() {
        SleepTimer.start(30)
        SleepTimer.cancel()
        assertFalse(SleepTimer.isRunning)
        assertNull(SleepTimer.minutes.value)
        assertNull(SleepTimer.remainingMs())

        SleepTimer.startAfterTrack()
        SleepTimer.cancel()
        assertFalse(SleepTimer.isRunning)
        assertFalse(SleepTimer.afterTrack.value)
    }

    @Test
    fun `stepping a custom duration stays between one step and twelve hours`() {
        assertEquals(95, SleepTimer.step(90, SleepTimer.STEP_MINUTES))
        assertEquals(150, SleepTimer.step(90, 60))
        assertEquals(SleepTimer.STEP_MINUTES, SleepTimer.step(30, -60))
        assertEquals(SleepTimer.MAX_MINUTES, SleepTimer.step(700, 60))
    }

    @Test
    fun `remaining time reads m_ss under an hour and h_mm_ss from an hour`() {
        assertEquals("0:00", SleepTimer.formatRemaining(0L))
        assertEquals("0:00", SleepTimer.formatRemaining(-5L))
        assertEquals("0:59", SleepTimer.formatRemaining(59_999L))
        assertEquals("14:05", SleepTimer.formatRemaining((14 * 60 + 5) * 1000L))
        assertEquals("59:59", SleepTimer.formatRemaining(3_599_000L))
        assertEquals("1:00:00", SleepTimer.formatRemaining(3_600_000L))
        assertEquals("12:00:00", SleepTimer.formatRemaining(SleepTimer.MAX_MINUTES * 60_000L))
    }

    @Test
    fun customSliderSpansOneStepToTwelveHours() {
        assertEquals(SleepTimer.STEP_MINUTES, SleepTimer.minutesAt(0f))
        assertEquals(SleepTimer.MAX_MINUTES, SleepTimer.minutesAt(1f))
        // Dragged past either end, it stays inside the range.
        assertEquals(SleepTimer.STEP_MINUTES, SleepTimer.minutesAt(-0.5f))
        assertEquals(SleepTimer.MAX_MINUTES, SleepTimer.minutesAt(1.5f))
    }

    @Test
    fun customSliderLandsOnWholeSteps() {
        for (i in 0..100) {
            assertEquals(0, SleepTimer.minutesAt(i / 100f) % SleepTimer.STEP_MINUTES)
        }
    }

    @Test
    fun fractionOfIsTheInverseOfMinutesAt() {
        for (minutes in SleepTimer.STEP_MINUTES..SleepTimer.MAX_MINUTES step SleepTimer.STEP_MINUTES) {
            assertEquals(minutes, SleepTimer.minutesAt(SleepTimer.fractionOf(minutes)))
        }
    }

    @Test
    fun calculateFadeVolumeKeepsFullVolumeWhenDisabledOrOutsideWindow() {
        assertEquals(1.0f, SleepTimer.calculateFadeVolume(45_000L, fadeOutEnabled = true), 0.001f)
        assertEquals(1.0f, SleepTimer.calculateFadeVolume(30_000L, fadeOutEnabled = true), 0.001f)
        assertEquals(1.0f, SleepTimer.calculateFadeVolume(15_000L, fadeOutEnabled = false), 0.001f)
    }

    @Test
    fun calculateFadeVolumeFadesLinearlyDuringLastThirtySeconds() {
        assertEquals(0.5f, SleepTimer.calculateFadeVolume(15_000L, fadeOutEnabled = true), 0.001f)
        assertEquals(0.25f, SleepTimer.calculateFadeVolume(7_500L, fadeOutEnabled = true), 0.001f)
        assertEquals(0.0f, SleepTimer.calculateFadeVolume(0L, fadeOutEnabled = true), 0.001f)
        assertEquals(0.0f, SleepTimer.calculateFadeVolume(-100L, fadeOutEnabled = true), 0.001f)
    }

    private fun fakePlayer(): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java),
    ) { _, _, _ -> null } as Player

    @Test
    fun `sleep pause uses the session wrapper when one exists`() {
        val session = fakePlayer()
        val local = fakePlayer()
        assertSame(session, sleepPauseTarget(session, local))
    }

    @Test
    fun `sleep pause falls back to the local player without a session`() {
        val local = fakePlayer()
        assertSame(local, sleepPauseTarget(null, local))
    }

    @Test
    fun `sleep pause tolerates a torn-down service`() {
        assertEquals(null, sleepPauseTarget(null, null))
    }
}
