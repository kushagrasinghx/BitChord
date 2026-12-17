package com.music.bitchord.playback.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.EqualizerProcessor
import com.music.bitchord.playback.SpatialAudioProcessor
import com.music.bitchord.playback.TransitionFilterProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
class SplitEarbudProcessorTest {

    @Test
    fun `off mode passes stereo samples through untouched`() {
        val processor = SplitEarbudProcessor()
        processor.configure(48000, 2)
        processor.mode = SplitEarbudProcessor.Mode.OFF

        val block = AudioBlock(channelCount = 2, capacityFrames = 4)
        val input = floatArrayOf(0.25f, -0.5f, 0.75f, -0.125f, 0.1f, 0.9f, -0.8f, 0.4f)
        System.arraycopy(input, 0, block.samples, 0, input.size)
        block.reset(4)

        processor.process(block)

        for (i in input.indices) {
            assertEquals(input[i], block.samples[i], 0f)
        }
    }

    @Test
    fun `left only downmixes stereo to left and zeroes right`() {
        val processor = SplitEarbudProcessor()
        processor.configure(48000, 2)
        processor.mode = SplitEarbudProcessor.Mode.LEFT_ONLY
        processor.gain = 1.0f

        val block = AudioBlock(channelCount = 2, capacityFrames = 3)
        block.samples[0] = 0.8f
        block.samples[1] = 0.2f // mono = 0.5
        block.samples[2] = -0.6f
        block.samples[3] = 0.2f // mono = -0.2
        block.samples[4] = 0.4f
        block.samples[5] = 0.4f // mono = 0.4
        block.reset(3)

        processor.process(block)

        assertEquals(0.5f, block.samples[0], 1e-5f)
        assertEquals(0.0f, block.samples[1], 0f)
        assertEquals(-0.2f, block.samples[2], 1e-5f)
        assertEquals(0.0f, block.samples[3], 0f)
        assertEquals(0.4f, block.samples[4], 1e-5f)
        assertEquals(0.0f, block.samples[5], 0f)
    }

    @Test
    fun `right only downmixes stereo to right and zeroes left with gain`() {
        val processor = SplitEarbudProcessor()
        processor.configure(48000, 2)
        processor.mode = SplitEarbudProcessor.Mode.RIGHT_ONLY
        processor.gain = 0.5f

        val block = AudioBlock(channelCount = 2, capacityFrames = 2)
        block.samples[0] = 0.8f
        block.samples[1] = 0.4f // mono = 0.6, * 0.5 = 0.3
        block.samples[2] = -0.4f
        block.samples[3] = -0.4f // mono = -0.4, * 0.5 = -0.2
        block.reset(2)

        processor.process(block)

        assertEquals(0.0f, block.samples[0], 0f)
        assertEquals(0.3f, block.samples[1], 1e-5f)
        assertEquals(0.0f, block.samples[2], 0f)
        assertEquals(-0.2f, block.samples[3], 1e-5f)
    }

    @Test
    fun `multichannel sums all channels into target ear and zeroes others`() {
        val processor = SplitEarbudProcessor()
        processor.configure(48000, 6)
        processor.mode = SplitEarbudProcessor.Mode.RIGHT_ONLY
        processor.gain = 1.0f

        val block = AudioBlock(channelCount = 6, capacityFrames = 1)
        for (c in 0 until 6) block.samples[c] = 0.6f
        block.reset(1)

        processor.process(block)

        assertEquals(0.0f, block.samples[0], 0f)
        assertEquals(0.6f, block.samples[1], 1e-5f)
        for (c in 2 until 6) {
            assertEquals(0.0f, block.samples[c], 0f)
        }
    }

    @Test
    fun `precision sink expands mono input to stereo with muted opposite ear`() {
        val fakeDelegate = PrecisionAudioSinkTest.FakeAudioSink()
        val split = SplitEarbudProcessor().apply {
            mode = SplitEarbudProcessor.Mode.RIGHT_ONLY
            gain = 1.0f
        }
        val chain = DspChain(
            spatial = SpatialAudioProcessor(),
            equalizer = EqualizerProcessor(),
            transition = TransitionFilterProcessor(),
            splitEarbud = split,
        )
        val sink = PrecisionAudioSink(
            delegate = fakeDelegate,
            dspChain = chain,
            enableFloatOutput = false,
        )

        val monoFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(1)
            .setSampleRate(48000)
            .build()

        sink.configure(androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(monoFormat).build())
        val configured = fakeDelegate.configuredConfig
        assertNotNull(configured)
        assertEquals(2, configured!!.format.channelCount)

        // Feed 2 mono 16-bit samples: 16384 and -8192
        val inBuf = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        inBuf.putShort(16384)
        inBuf.putShort(-8192)
        inBuf.flip()

        // Capture output written to delegate while leaving FakeAudioSink untouched
        val captured = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        val base = PrecisionAudioSinkTest.FakeAudioSink()
        val capturingDelegate = object : androidx.media3.exoplayer.audio.ForwardingAudioSink(base) {
            override fun handleBuffer(
                buffer: ByteBuffer,
                presentationTimeUs: Long,
                encodedAccessUnitCount: Int,
            ): Boolean {
                val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                while (view.hasRemaining() && captured.hasRemaining()) {
                    captured.put(view.get())
                }
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }
        val sink2 = PrecisionAudioSink(
            delegate = capturingDelegate,
            dspChain = chain,
            enableFloatOutput = false,
        )
        sink2.configure(androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(monoFormat).build())
        sink2.handleBuffer(inBuf, 0L, 1)

        captured.flip()
        assertEquals(0, captured.getShort().toInt()) // Left frame 0 muted
        assertEquals(16384, captured.getShort().toInt()) // Right frame 0
        assertEquals(0, captured.getShort().toInt()) // Left frame 1 muted
        assertEquals(-8192, captured.getShort().toInt()) // Right frame 1
    }
}
