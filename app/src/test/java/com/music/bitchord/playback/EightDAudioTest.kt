package com.music.bitchord.playback

import com.music.bitchord.data.settings.SpatialMode
import com.music.bitchord.playback.audio.AudioBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class EightDAudioTest {

    private val sampleRate = 44100

    private fun makeProcessor(phase: Double, intensity: Float = 0.7f): SpatialAudioProcessor {
        val processor = SpatialAudioProcessor(phaseClock = { phase })
        processor.configure(sampleRate, 2)
        processor.mode = SpatialMode.EIGHT_D
        processor.eightDIntensity = intensity
        processor.flush()
        return processor
    }

    private fun runSilence(processor: SpatialAudioProcessor, blocks: Int): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = 4096)
        repeat(blocks) {
            block.samples.fill(0f)
            block.reset(4096)
            processor.process(block)
        }
        return block
    }

    private fun runSine(
        processor: SpatialAudioProcessor,
        frequency: Double,
        amplitude: Float,
        blocks: Int,
        framesPerBlock: Int = 4096,
    ): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = framesPerBlock)
        var frameGlobal = 0
        repeat(blocks) {
            for (f in 0 until framesPerBlock) {
                val s = (amplitude * sin(2.0 * PI * frequency * (frameGlobal + f) / sampleRate)).toFloat()
                block.samples[f * 2] = s
                block.samples[f * 2 + 1] = s
            }
            frameGlobal += framesPerBlock
            block.reset(framesPerBlock)
            processor.process(block)
        }
        return block
    }

    private fun rms(block: AudioBlock, channel: Int): Double {
        var sum = 0.0
        for (f in 0 until block.frameCount) {
            val s = block.samples[f * 2 + channel].toDouble()
            sum += s * s
        }
        return sqrt(sum / block.frameCount)
    }

    @Test
    fun `eight d output is audible and bounded`() {
        val processor = makeProcessor(phase = 0.1)
        val block = runSine(processor, frequency = 1000.0, amplitude = 0.9f, blocks = 20)

        var peak = 0f
        for (i in 0 until block.frameCount * 2) {
            val v = block.samples[i]
            assertFalse(v.isNaN())
            assertFalse(v.isInfinite())
            peak = maxOf(peak, abs(v))
        }
        assertTrue("output should be audible, peak $peak", peak > 0.3f)
        assertTrue("output should not clip wildly, peak $peak", peak < 1.5f)
    }

    @Test
    fun `left right energy follows rotation phase`() {
        val right = runSine(makeProcessor(phase = 0.25), 1000.0, 0.5f, blocks = 10)
        assertTrue(
            "phase 0.25 should favour right: left ${rms(right, 0)} right ${rms(right, 1)}",
            rms(right, 1) > rms(right, 0) * 1.5,
        )

        val left = runSine(makeProcessor(phase = 0.75), 1000.0, 0.5f, blocks = 10)
        assertTrue(
            "phase 0.75 should favour left: left ${rms(left, 0)} right ${rms(left, 1)}",
            rms(left, 0) > rms(left, 1) * 1.5,
        )
    }

    @Test
    fun `bass stays centred and does not rotate`() {
        val block = runSine(makeProcessor(phase = 0.25), 50.0, 0.8f, blocks = 12)
        val left = rms(block, 0)
        val right = rms(block, 1)
        assertTrue("bass should stay audible: left $left right $right", left > 0.3 && right > 0.3)
        val ratio = maxOf(left, right) / minOf(left, right)
        assertTrue("bass should stay balanced left-right, ratio $ratio", ratio < 1.15)
    }

    @Test
    fun `flush clears all state`() {
        val processor = makeProcessor(phase = 0.3)
        runSine(processor, 1000.0, 0.9f, blocks = 10)
        processor.flush()

        val block = AudioBlock(channelCount = 2, capacityFrames = 4096)
        block.samples.fill(0f)
        block.reset(4096)
        processor.process(block)

        for (i in 0 until block.frameCount * 2) {
            assertEquals(0f, block.samples[i], 1e-6f)
        }
    }

    @Test
    fun `pcm16 path also rotates`() {
        val processor = makeProcessor(phase = 0.25)
        val frames = 8192
        var leftEnergy = 0.0
        var rightEnergy = 0.0
        repeat(4) { blockIndex ->
            val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
            for (f in 0 until frames) {
                val s = (0.5 * 32767 * sin(2.0 * PI * 1000.0 * (blockIndex * frames + f) / sampleRate)).toInt().toShort()
                input.putShort(s)
                input.putShort(s)
            }
            input.flip()
            processor.queueInput(input)
            val output = processor.output
            output.order(ByteOrder.nativeOrder())
            val count = output.remaining() / 4
            assertEquals(frames, count)
            if (blockIndex == 3) {
                repeat(count) {
                    val left = output.short.toDouble()
                    val right = output.short.toDouble()
                    leftEnergy += left * left
                    rightEnergy += right * right
                }
            }
        }
        assertTrue("pcm16 right should be louder at phase 0.25", rightEnergy > leftEnergy * 2.25)
    }

    @Test
    fun `off and wide modes are unaffected`() {
        val processor = SpatialAudioProcessor(phaseClock = { 0.25 })
        processor.configure(sampleRate, 2)
        assertFalse(processor.enabled)

        processor.enabled = true
        assertEquals(SpatialMode.WIDE, processor.mode)
        processor.mode = SpatialMode.EIGHT_D
        processor.enabled = true
        assertEquals(SpatialMode.EIGHT_D, processor.mode)
        processor.enabled = false
        assertEquals(SpatialMode.OFF, processor.mode)
    }

    @Test
    fun `rotation phase integrates at current speed without jumping`() {
        var nano = 1_000_000_000L
        val rotation = EightDRotationPhase(nanoTime = { nano })
        assertEquals(0.0, rotation.phase(10.0), 1e-9)

        nano += 100_000_000L
        assertEquals(0.01, rotation.phase(10.0), 1e-9)

        // Speed doubles: the phase continues from where it was, it does not
        // jump to where a 5 second period would have put it by now.
        nano += 100_000_000L
        assertEquals(0.03, rotation.phase(5.0), 1e-9)

        // A second caller in the same instant (the other crossfade player)
        // gets the same phase instead of advancing it again.
        assertEquals(0.03, rotation.phase(5.0), 1e-9)

        // A long gap is a pause: the phase holds still on resume.
        nano += 30_000_000_000L
        assertEquals(0.03, rotation.phase(5.0), 1e-9)
    }

    @Test
    fun `processor asks phase at configured rotation speed`() {
        var askedPeriod = 0.0
        val processor = SpatialAudioProcessor(phaseClock = { period ->
            askedPeriod = period
            0.25
        })
        processor.configure(sampleRate, 2)
        processor.mode = SpatialMode.EIGHT_D
        processor.eightDRotationSeconds = 4.0
        runSine(processor, 1000.0, 0.5f, blocks = 1)
        assertEquals(4.0, askedPeriod, 1e-9)
    }

    @Test
    fun `zero intensity is dry`() {
        val block = runSine(makeProcessor(phase = 0.25, intensity = 0f), 1000.0, 0.5f, blocks = 10)
        val left = rms(block, 0)
        val right = rms(block, 1)
        assertTrue("dry output should stay audible: left $left right $right", left > 0.3 && right > 0.3)
        val ratio = maxOf(left, right) / minOf(left, right)
        assertTrue("dry output should not rotate, ratio $ratio", ratio < 1.05)
    }

    @Test
    fun `full intensity rotates deeper than default`() {
        val defaultBlock = runSine(makeProcessor(phase = 0.25, intensity = 0.7f), 1000.0, 0.5f, blocks = 10)
        val defaultRatio = rms(defaultBlock, 1) / rms(defaultBlock, 0)
        val deepBlock = runSine(makeProcessor(phase = 0.25, intensity = 1f), 1000.0, 0.5f, blocks = 10)
        val deepRatio = rms(deepBlock, 1) / rms(deepBlock, 0)
        assertTrue(
            "full intensity should separate the ears more: default $defaultRatio deep $deepRatio",
            deepRatio > defaultRatio,
        )
        var peak = 0f
        for (i in 0 until deepBlock.frameCount * 2) peak = maxOf(peak, abs(deepBlock.samples[i]))
        assertTrue("full intensity should not clip wildly, peak $peak", peak < 1.5f)
    }

    @Test
    fun `full intensity leaves a longer reverb tail`() {
        val defaultProcessor = makeProcessor(phase = 0.1, intensity = 0.7f)
        runSine(defaultProcessor, 1000.0, 0.9f, blocks = 10)
        val defaultTail = runSilence(defaultProcessor, blocks = 6)
        val defaultRms = rms(defaultTail, 0) + rms(defaultTail, 1)

        val deepProcessor = makeProcessor(phase = 0.1, intensity = 1f)
        runSine(deepProcessor, 1000.0, 0.9f, blocks = 10)
        val deepTail = runSilence(deepProcessor, blocks = 6)
        val deepRms = rms(deepTail, 0) + rms(deepTail, 1)

        assertTrue(
            "full intensity tail should ring longer: default $defaultRms deep $deepRms",
            deepRms > defaultRms,
        )
    }
}
