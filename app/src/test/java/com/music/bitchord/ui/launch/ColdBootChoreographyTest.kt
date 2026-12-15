package com.music.bitchord.ui.launch

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ColdBootChoreographyTest {
    @Test
    fun aStalledFrameCannotSkipTheFlightOrRevealHomeAllAtOnce() = runTest {
        val motion = ColdBootMotion()
        val poses = mutableListOf<Float>()
        val clock = object : MonotonicFrameClock {
            var nanos = 0L

            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                poses += motion.millis
                check(poses.size < 100)
                nanos += if (poses.size == 3) 1_000_000_000L else 16_000_000L
                return onFrame(nanos)
            }
        }

        withContext(clock) { motion.play(ColdBootChoreography.TotalMillis) }

        assertEquals(16f, poses[2], 0.001f)
        assertTrue(poses[3] > poses[2] && poses[3] < 80f)
        assertEquals(16f, poses[4] - poses[3], 0.001f)
        assertTrue(poses.any { it in 130f..230f })
        assertTrue(poses.any { it in 660f..749f })
        assertEquals(750f, motion.millis, 0f)
    }

    @Test
    fun aLatePlatformExitStillLetsTheLogoTakeOffWhenItIsRemoved() = runTest {
        val exit = ColdBootSplashExit()
        val finishTimes = mutableListOf<Long>()
        launch {
            exit.awaitRemoval { error("a late, successful exit must not time out") }
            finishTimes += testScheduler.currentTime
        }
        launch {
            delay(430) // Native transfer + Compose draw can outlive the old 300 ms deadline.
            exit.release { }
        }
        advanceTimeBy(429)
        assertTrue(finishTimes.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(430L), finishTimes)
    }

    @Test
    fun aMissingExitIsBoundedAndDoesNotPreventTheComposeFlight() = runTest {
        val exit = ColdBootSplashExit()
        var removals = 0
        var flying = false
        launch {
            exit.awaitRemoval { removals++ }
            flying = true
        }
        advanceTimeBy(1499)
        assertFalse(flying)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(flying)
        assertTrue(exit.released)
        exit.release { removals++ }
        assertEquals(1, removals)
    }

    @Test
    fun aDismissedExitDoesNotLeaveTheAwaiterOrNativeViewBehind() = runTest {
        val exit = ColdBootSplashExit()
        var removals = 0
        exit.release { removals++ }
        exit.release { removals++ }
        exit.awaitRemoval { removals++ }
        assertEquals(1, removals)
    }

    @Test
    fun logoMovesThroughIntermediatePosesWhileScaleLeadsMovement() {
        assertEquals(0f, ColdBootChoreography.move(0f), 0f)
        assertEquals(1f, ColdBootChoreography.move(660f), 0f)
        assertEquals(1f, ColdBootChoreography.scale(660f), 0f)
        val early = ColdBootChoreography.move(165f)
        val middle = ColdBootChoreography.move(330f)
        assertTrue(0f < early && early < middle && middle < 1f)
        assertTrue(ColdBootChoreography.scale(165f) > early)
    }

    @Test
    fun homeRevealUsesOneStaggeredTimelineAndSettlesAfterTheLogoLands() {
        assertEquals(0f, ColdBootChoreography.rise(80f, order = 0), 0f)
        assertTrue(ColdBootChoreography.rise(120f, order = 0) > 0f)
        assertEquals(0f, ColdBootChoreography.rise(120f, order = 1), 0f)
        assertTrue(ColdBootChoreography.rise(180f, order = 1) > 0f)
        assertEquals(0f, ColdBootChoreography.rise(230f, order = 3), 0f)
        assertTrue(ColdBootChoreography.rise(250f, order = 3) > 0f)
        assertEquals(1f, ColdBootChoreography.rise(660f, order = 1), 0f)
        assertTrue(ColdBootChoreography.rise(660f, order = 3) < 1f)
        assertEquals(1f, ColdBootChoreography.rise(750f, order = 3), 0f)
    }
}
