package com.music.bitchord.playback.karaoke

import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class MdxOptimizationTest {
    private class Fake(val fn: (FloatBuffer?) -> Unit = {}) : InstrumentalEngine {
        var closed = false
        override fun run(stereo: Array<FloatArray>, encoded: FloatBuffer?): Array<FloatArray> {
            check(!closed)
            fn(encoded)
            return stereo
        }
        override fun close() { closed = true }
    }

    @Test fun halfIsRankedSeparately() {
        assertEquals(MdxMode.GPU_FP16, fastest(mapOf(MdxMode.GPU_FP16 to 2500L, MdxMode.GPU to 4900L)))
        assertEquals(MdxMode.GPU, fastest(mapOf(MdxMode.GPU_FP16 to INVALID_AUDIO, MdxMode.GPU to 4900L)))
        assertTrue(assignedTo(MdxMode.GPU_FP16, sequenceOf("""{"provider":"WebGpuExecutionProvider"}""")))
    }

    @Test fun reusesSessionUntilModeChangesOrMemoryIsTrimmed() {
        val warm = WarmMdx()
        val a = Fake()
        val b = Fake()
        warm.acquire("HQ5", MdxMode.GPU) { a }.close()
        warm.acquire("HQ5", MdxMode.GPU) { error("reopened") }.close()
        assertFalse(a.closed)
        warm.acquire("HQ5", MdxMode.GPU_FP16) { b }.close()
        assertTrue(a.closed)
        assertFalse(b.closed)
        warm.clear()
        assertTrue(b.closed)
    }

    @Test fun failedInferenceEvictsSession() {
        val warm = WarmMdx()
        val a = Fake { error("driver") }
        val lease = warm.acquire("HQ5", MdxMode.GPU) { a }
        assertTrue(runCatching { lease.run(emptyArray()) }.isFailure)
        assertTrue(a.closed)
        warm.acquire("HQ5", MdxMode.GPU) { Fake() }.run(emptyArray())
        warm.clear()
    }

    @Test fun paceIgnoresColdStartAndRespondsToSlowdown() {
        val pace = BufferPace()
        val page = ShortBuffer.allocate(Instrumental.BLOCK * 2)
        fun ready(n: Int, elapsed: Long) =
            pace.observe(Instrumental(Array(n) { page }, 0), elapsed).ready(0, 180000, 1f, false)
        assertFalse(ready(1, 20000))
        assertTrue(ready(2, 24850))
        assertFalse(ready(3, 33850))
    }

    @Test fun encoderRunsAheadWithoutOverwritingInFlightSpectrum() {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        var first: FloatBuffer? = null
        val engine = Fake { encoded ->
            if (first == null) {
                first = checkNotNull(encoded)
                val before = first.hashCode()
                started.countDown()
                check(proceed.await(10, TimeUnit.SECONDS))
                assertEquals(before, first.hashCode())
            } else assertNotSame(first, encoded)
        }
        MdxPipeline(engine) {}.use { pipe ->
            val x = benchmarkInput()
            val y = Array(2) { FloatArray(MDX_SAMPLES) }
            val a = pipe.submit(x)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val b = pipe.submit(y)
            proceed.countDown()
            assertSame(x, a())
            assertSame(y, b())
        }
    }
}
