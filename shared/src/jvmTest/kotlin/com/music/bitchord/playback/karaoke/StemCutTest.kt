package com.music.bitchord.playback.karaoke

import com.music.bitchord.playback.karaoke.StemCut.Companion.LATENCY
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.BASS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.BINS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.DRUMS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.OTHER
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.VOCALS
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StemCutTest {
    private val rate = 44_100.0

    /** Interleaved stereo: a low tone and a high one, the channels a little apart. */
    private fun signal(frames: Int) = FloatArray(frames * 2) { i ->
        val t = i / 2
        val c = i % 2
        (0.5 * sin(2 * PI * 220 * t / rate) + 0.3 * sin(2 * PI * 3_000 * t / rate + c)).toFloat()
    }

    private fun run(cut: StemCut, input: FloatArray, chunk: Int = 4_410, shares: (Long, Int, FloatArray) -> Boolean): FloatArray {
        val out = FloatArray(input.size)
        var at = 0
        while (at < input.size / 2) {
            val n = minOf(chunk, input.size / 2 - at)
            val outChunk = FloatArray(n * 2)
            cut.process(input.copyOfRange(at * 2, (at + n) * 2), n, outChunk, shares)
            outChunk.copyInto(out, at * 2)
            at += n
        }
        return out
    }

    private fun delayedError(input: FloatArray, out: FloatArray): Double {
        var worst = 0.0
        for (i in LATENCY * 2 until out.size) worst = maxOf(worst, abs((out[i] - input[i - LATENCY * 2]).toDouble()))
        return worst
    }

    private fun rms(values: FloatArray, from: Int): Double =
        sqrt((from until values.size).sumOf { values[it].toDouble() * values[it] } / (values.size - from))

    /** Everything below ~750 Hz is drums, everything above vocals. */
    private val lowDrumsHighVocals: (Long, Int, FloatArray) -> Boolean = { _, _, into ->
        into.fill(0f)
        for (k in 0 until BINS) into[(if (k < 70) DRUMS else VOCALS) * BINS + k] = 1f
        true
    }

    @Test
    fun `every level at one passes the input through exactly, a fixed latency later`() {
        val input = signal(LATENCY * 4)
        val out = run(StemCut(), input, shares = lowDrumsHighVocals)
        assertEquals(0.0, delayedError(input, out))
    }

    @Test
    fun `no shares pass the input through exactly whatever the levels`() {
        val input = signal(LATENCY * 4)
        val out = run(StemCut().apply { levels.fill(0f) }, input) { _, _, _ -> false }
        assertEquals(0.0, delayedError(input, out))
    }

    @Test
    fun `shares split evenly resynthesise the input when the levels average one`() {
        val input = signal(LATENCY * 6)
        val cut = StemCut().apply {
            levels[DRUMS] = 0.5f; levels[BASS] = 1.5f; levels[OTHER] = 1f; levels[VOCALS] = 1f
        }
        val out = run(cut, input, chunk = 37) { _, _, into -> into.fill(0.25f); true }
        var worst = 0.0
        for (i in LATENCY * 2 * 3 until out.size) worst = maxOf(worst, abs((out[i] - input[i - LATENCY * 2]).toDouble()))
        assertTrue(worst < 1e-4, "error $worst")
    }

    @Test
    fun `a stem at zero takes its bins out and leaves the others`() {
        val input = signal(LATENCY * 6)
        val out = run(StemCut().apply { levels[DRUMS] = 0f }, input, shares = lowDrumsHighVocals)
        val from = LATENCY * 2 * 3
        val high = FloatArray(out.size) { i ->
            val t = i / 2 - LATENCY
            (0.3 * sin(2 * PI * 3_000 * t / rate + i % 2)).toFloat()
        }
        val residual = FloatArray(out.size) { out[it] - high[it] }
        assertTrue(rms(residual, from) < 0.01 * rms(high, from), "residual ${rms(residual, from)}")
    }

    @Test
    fun `every stem at zero is silence once the levels have settled`() {
        val input = signal(LATENCY * 6)
        val out = run(StemCut().apply { levels.fill(0f) }, input, shares = lowDrumsHighVocals)
        assertTrue(rms(out, LATENCY * 2 * 3) < 1e-5)
    }

    @Test
    fun `asks for each frame by the track sample it is centred on`() {
        val centres = mutableListOf<Long>()
        val cut = StemCut().apply { levels[VOCALS] = 0f; reset(startSample = 44_100) }
        run(cut, signal(StemCut.HOP * 3)) { centre, channel, _ -> if (channel == 0) centres += centre; false }
        val hop = StemCut.HOP
        assertEquals(listOf(44_100L + hop - 2_048, 44_100L + 2 * hop - 2_048, 44_100L + 3 * hop - 2_048), centres)
    }
}
