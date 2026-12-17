package com.music.bitchord.playback.karaoke

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class MdxPerformanceTest {
    private val cpu = MdxMode.CPU
    private val gpu = MdxMode.GPU
    private val nn = MdxMode.NNAPI
    private class Stub(val action: (Array<FloatArray>) -> Array<FloatArray>) : InstrumentalEngine {
        var closed = false
        override fun run(stereo: Array<FloatArray>, encoded: java.nio.FloatBuffer?) = action(stereo)
        override fun close() { closed = true }
    }

    @Test fun fastestIgnoresNegativeResultsAndTiesFavorCpu() {
        assertEquals(gpu, fastest(mapOf(cpu to 5000L, gpu to 2800L, nn to UNAVAILABLE)))
        assertEquals(nn, fastest(mapOf(cpu to 5000L, gpu to INVALID_AUDIO, MdxMode.GPU_FP16 to 5000L, nn to 4000L)))
        assertEquals(cpu, fastest(mapOf(cpu to 5000L, gpu to 5000L, nn to 0L)))
        assertEquals(cpu, fastest(emptyMap()))
        assertEquals(MdxMode.AUTO, MdxMode.saved("unknown"))
        for (m in MdxMode.entries) assertEquals(m, MdxMode.saved(m.name))
    }

    @Test fun traceNeedsRealProviderAssignment() {
        val cpuTrace = """{"name":"webgpu", "args":{"provider":"CPUExecutionProvider"}}"""
        assertFalse(assignedTo(gpu, sequenceOf(cpuTrace)))
        val nodes = """[{"args":{"provider":"CPUExecutionProvider"}},{"args":{"provider": "WebGpuExecutionProvider"}}]"""
        assertTrue(assignedTo(gpu, sequenceOf(nodes)))
        assertFalse(assignedTo(nn, sequenceOf(nodes)))
        assertTrue(assignedTo(nn, sequenceOf(cpuTrace, """{"provider":"NnapiExecutionProvider"}""")))
    }

    @Test fun failureOnSecondWindowRetriesSameSamplesAndStaysOnCpu() {
        val backends = mutableListOf<MdxMode>()
        val errors = mutableListOf<MdxMode>()
        val x = benchmarkInput()
        var calls = 0
        val accelerator = Stub { if (++calls == 2) error("driver") else it }
        val fallback = Stub { assertSame(x, it); it }
        ResilientMdx(gpu, { backends.add(it); if (it == gpu) accelerator else fallback },
            { mode, _ -> errors.add(mode) }).use {
            repeat(3) { _ -> assertSame(x, it.run(x)) }
        }
        assertEquals(listOf(gpu, cpu), backends)
        assertEquals(listOf(gpu), errors)
        assertTrue(accelerator.closed && fallback.closed)
    }

    @Test fun missingNativeProviderRetriesOnCpu() {
        val x = benchmarkInput()
        ResilientMdx(nn, { mode ->
            if (mode == nn) throw UnsatisfiedLinkError("missing")
            Stub { it }
        }, { mode, _ -> assertEquals(nn, mode) }).use { assertSame(x, it.run(x)) }
    }

    @Test(expected = CancellationException::class)
    fun noFallbackWhenCancelled() {
        ResilientMdx(gpu, { throw CancellationException() }, { _, _ -> fail() }).use { it.run(benchmarkInput()) }
    }

    @Test fun benchmarkTimesOnlyTwoPassesAndRejectsBadBackends() {
        var clock = 0L
        val stages = mutableListOf<Pair<MdxMode, Int>>()
        val reported = mutableMapOf<MdxMode, Long>()
        val times = benchmarkMdx(
            open = { mode ->
                if (mode == nn) error("unavailable")
                var pass = 0
                Stub { input ->
                    clock += (if (pass++ == 0) 50000L else if (pass == 2) 4000L else 6000L) * 1000000L
                    if (mode == gpu && pass == 3) Array(2) { FloatArray(MDX_SAMPLES) } else input
                }
            },
            checkpoint = { mode, pass -> stages.add(mode to pass) },
            report = { mode, ms -> reported[mode] = ms },
            onFailure = { mode, _ -> assertEquals(nn, mode) },
            clock = { clock },
        )
        assertEquals(mapOf(cpu to 5000L, gpu to INVALID_AUDIO, MdxMode.GPU_FP16 to 5000L, nn to UNAVAILABLE), times)
        assertEquals(reported, times)
        assertEquals(listOf(0, 1, 2), stages.filter { it.first == cpu }.map { it.second })
    }

    @Test fun checksWaveformAgainstCpu() {
        val x = benchmarkInput()
        val y = Array(2) { x[it].copyOf() }
        assertTrue(validAudio(y, x))
        assertFalse(validAudio(Array(2) { FloatArray(MDX_SAMPLES) }, null))
        assertFalse(validAudio(arrayOf(y[1], y[0]), x))
        y[0][3] = Float.NaN
        assertFalse(validAudio(y, x))
    }
}
