package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.smart.OCTAVE_STYLE_CATALOG
import com.music.bitchord.playback.smart.rackValuesAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The FX-rack stage of [TransitionFilterProcessor], driven the way the
 * Octave style catalog drives it through [TransitionFilterProcessor.applyRack].
 */
class TransitionFilterRackTest {

    private val rate = 1_000
    private val block = AudioBlock(channelCount = 1, capacityFrames = 100)

    private fun processor() = TransitionFilterProcessor().apply { configure(rate, 1) }

    /** Runs [input] through [filter], one 100-frame block at a time. */
    private fun run(filter: TransitionFilterProcessor, input: FloatArray): FloatArray {
        val out = FloatArray(input.size)
        var at = 0
        while (at < input.size) {
            val frames = minOf(100, input.size - at)
            input.copyInto(block.samples, 0, at, at + frames)
            block.setFrameCount(frames)
            filter.process(block)
            block.samples.copyInto(out, at, 0, frames)
            at += frames
        }
        return out
    }

    @Test
    fun `the gater opens and closes the signal`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "GATER_ON" to 1.0,
                "GATER_RATE" to 4.0,
                "GATER_DEPTH" to 1.0,
                "GATER_PW" to 0.5,
            ),
        )
        val out = run(filter, FloatArray(1_000) { 0.5f })
        assertTrue("gate never closed: min=${out.min()}", out.min() < 0.1f)
        assertTrue("gate never opened: max=${out.max()}", out.max() > 0.4f)
    }

    @Test
    fun `the repeater repeats the captured chunk`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "REPEATER_ON" to 1.0,
                "REPEATER_RATE" to 2.0,
                "REPEATER_MIX" to 1.0,
            ),
        )
        // 1000 Hz / rate 2 = a 500-frame chunk.
        val input = FloatArray(1_500) { it / 1_500f }
        val out = run(filter, input)
        for (frame in 0 until 500) {
            assertEquals("frame $frame", out[frame], out[500 + frame], 1e-6f)
        }
    }

    @Test
    fun `the flanger emits a delayed copy`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "FLANGER_ON" to 1.0,
                "FLANGER_MIX" to 1.0,
                "FLANGER_FEEDBACK" to 0.0,
                "FLANGER_RATE" to 1.0,
                "FLANGER_DEPTH" to 0.5,
                "FLANGER_CENTER" to 0.5,
            ),
        )
        val input = FloatArray(200).also { it[0] = 1f }
        val out = run(filter, input)
        assertEquals("nothing arrives before the delay", 0f, out[0], 1e-6f)
        assertTrue("the impulse comes back: ${out.take(20)}", (1..20).any { abs(out[it]) > 1e-4f })
    }

    @Test
    fun `the phaser changes the waveform`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "PHASER_ON" to 1.0,
                "PHASER_MIX" to 1.0,
                "PHASER_FEEDBACK" to 0.2,
                "PHASER_RATE" to 1.0,
            ),
        )
        val input = FloatArray(500) { sin(2 * PI * 50 * it / rate).toFloat() }
        val out = run(filter, input)
        assertTrue(
            "the all-pass chain should shift the wave",
            (0 until 500).any { abs(out[it] - input[it]) > 1e-3f },
        )
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun `the reverb rings on after the impulse and decays`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "REVERB_ON" to 1.0,
                "REVERB_TIME" to 0.8,
                "REVERB_SEND" to 1.0,
                "REVERB_DRY" to 0.0,
                "REVERB_WET" to 1.0,
            ),
        )
        val input = FloatArray(2_000).also { it[0] = 1f }
        val out = run(filter, input)
        val early = (1..400).sumOf { abs(out[it].toDouble()) }
        val late = (1_000..1_400).sumOf { abs(out[it].toDouble()) }
        assertTrue("no tail: early=$early", early > 0.0)
        assertTrue("tail should still exist: late=$late", late > 0.0)
        assertTrue("tail should decay: early=$early late=$late", late < early)
    }

    @Test
    fun `gater noise adds a filtered floor`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "GATER_ON" to 1.0,
                "GATER_RATE" to 4.0,
                "GATER_DEPTH" to 1.0,
                "GATER_PW" to 0.5,
                "GATER_NOISE_LEVEL" to 1.0,
                "GATER_NOISE_CUTOFF" to 500.0,
            ),
        )
        val out = run(filter, FloatArray(1_000) { 0f })
        assertTrue("no noise generated", out.any { it != 0f })
        assertTrue("noise should be gated, not constant", out.min() < 0.05f)
        assertTrue("noise should reach audible levels", out.max() > 0.05f)
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun `lfo phase sync keeps every modulator finite`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "FLANGER_ON" to 1.0,
                "FLANGER_MIX" to 0.5,
                "PHASER_ON" to 1.0,
                "PHASER_MIX" to 0.5,
                "GATER_ON" to 1.0,
                "LFO_PHASE_SYNC" to 1.0,
            ),
        )
        val input = FloatArray(600) { sin(2 * PI * 80 * it / rate).toFloat() * 0.5f }
        val out = run(filter, input)
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun `the remixfx delay and echo cutoff engage the echo`() {
        val filter = processor()
        filter.applyRack(
            mapOf(
                "BEATS_PER_MINUTE" to 120.0,
                "DELAY_ON" to 1.0,
                "DELAY_RATE" to 7.0,
                "DELAY_LEVEL" to 0.5,
                "DELAY_FEEDBACK" to 0.5,
                "FX_DELAY_LP_CUTOFF" to 5_000.0,
            ),
        )
        assertTrue(filter.isEchoing)
        val out = run(filter, FloatArray(500) { 0.25f })
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun `every catalog style rack runs through the dsp`() {
        for (style in OCTAVE_STYLE_CATALOG.values) {
            for (progress in listOf(0.0, 0.5, 1.0)) {
                for (incoming in listOf(false, true)) {
                    val filter = processor()
                    filter.applyRack(style.rackValuesAt(progress, 8.0, incoming))
                    val out = run(filter, FloatArray(300) { 0.25f })
                    assertTrue(
                        "style ${style.id} at $progress incoming=$incoming produced non-finite output",
                        out.all { it.isFinite() },
                    )
                }
            }
        }
    }

    @Test
    fun `echo feedback controls how long the tail lasts`() {
        val input = FloatArray(1_000).also { it[0] = 1f }
        val low = processor().apply { setEcho(0.1f, 1f, 0f, feedback = 0.2f) }
        val high = processor().apply { setEcho(0.1f, 1f, 0f, feedback = 0.8f) }
        val outLow = run(low, input)
        val outHigh = run(high, input)
        assertTrue(
            "higher feedback should be louder at the second repeat: " +
                "${abs(outHigh[200])} vs ${abs(outLow[200])}",
            abs(outHigh[200]) > abs(outLow[200]),
        )
    }
}
