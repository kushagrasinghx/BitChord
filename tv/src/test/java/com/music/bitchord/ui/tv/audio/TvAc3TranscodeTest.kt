package com.music.bitchord.ui.tv.audio

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import com.music.bitchord.data.settings.TvAc3TranscodeMode
import com.music.bitchord.data.settings.TvAc3UpmixMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for TV-only AC-3 transcoding policy and IEC 61937 burst packing. */
class TvAc3TranscodeTest {

    @Test
    fun `iec61937 packer writes little-endian sync header and byte-swapped AC3 payload`() {
        val frame = byteArrayOf(0x0B, 0x77, 0x10, 0x20, 0x30, 0x05, 0x60, 0x70)
        val packed = packAc3Iec61937(frame)
        assertEquals(0x72.toByte(), packed[0])
        assertEquals(0xF8.toByte(), packed[1])
        assertEquals(0x1F.toByte(), packed[2])
        assertEquals(0x4E.toByte(), packed[3])
        assertEquals(0x01.toByte(), packed[4])
        assertEquals(0x05.toByte(), packed[5])
        assertEquals(0x40.toByte(), packed[6])
        assertEquals(0x00.toByte(), packed[7])
        assertEquals(16, packed.size)
        assertEquals(0x77.toByte(), packed[8])
        assertEquals(0x0B.toByte(), packed[9])
    }

    @Test
    fun `iec61937 packer pads odd-sized frame to even length`() {
        val frame = byteArrayOf(0x0B, 0x77, 0x55)
        val packed = packAc3Iec61937(frame)
        assertEquals(12, packed.size)
        assertEquals(0x18.toByte(), packed[6])
        assertEquals(0x00.toByte(), packed[7])
        assertEquals(0x00.toByte(), packed[11])
    }

    @Test
    fun `surround mode prefers FFmpeg for E-AC-3 JOC and E-AC-3`() {
        assertTrue(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_E_AC3_JOC, TvAc3TranscodeMode.SURROUND))
        assertTrue(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_E_AC3, TvAc3TranscodeMode.SURROUND))
        assertTrue(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_TRUEHD, TvAc3TranscodeMode.SURROUND))
        assertFalse(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_AC3, TvAc3TranscodeMode.SURROUND))
        assertFalse(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_AAC, TvAc3TranscodeMode.SURROUND))
    }

    @Test
    fun `off mode never bypasses platform decoders`() {
        assertFalse(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_E_AC3_JOC, TvAc3TranscodeMode.OFF))
        assertFalse(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_E_AC3, TvAc3TranscodeMode.OFF))
        assertFalse(TvAc3CodecPolicy.shouldPreferFfmpegDecoder(MimeTypes.AUDIO_AC3, TvAc3TranscodeMode.OFF))
    }

    @Test
    fun `passthrough rule matches surround vs all vs off modes`() {
        assertTrue(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_AC3, TvAc3TranscodeMode.SURROUND))
        assertTrue(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_DTS, TvAc3TranscodeMode.SURROUND))
        assertFalse(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_E_AC3, TvAc3TranscodeMode.SURROUND))
        assertFalse(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_E_AC3_JOC, TvAc3TranscodeMode.SURROUND))

        assertFalse(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_AC3, TvAc3TranscodeMode.ALL))
        assertFalse(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_E_AC3_JOC, TvAc3TranscodeMode.ALL))

        assertTrue(TvAc3CodecPolicy.passthroughAllowedWithTranscode(MimeTypes.AUDIO_E_AC3_JOC, TvAc3TranscodeMode.OFF))
    }

    @Test
    fun `surround mode transcodes 6ch PCM while leaving 2ch stereo untouched`() {
        assertTrue(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 6,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.SURROUND,
            ),
        )
        assertFalse(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 2,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.SURROUND,
            ),
        )
        assertTrue(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 2,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.ALL,
            ),
        )
        assertFalse(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 6,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.OFF,
            ),
        )
    }

    @Test
    fun `ac3 bitrate and sample rates follow spec`() {
        assertEquals(640_000, Ac3Encoder.bitRateFor(6))
        assertEquals(320_000, Ac3Encoder.bitRateFor(2))
        assertEquals(listOf(48_000), Ac3Encoder.candidateAc3SampleRates(48_000))
        assertEquals(listOf(44_100, 48_000), Ac3Encoder.candidateAc3SampleRates(44_100))
        assertEquals(listOf(48_000), Ac3Encoder.candidateAc3SampleRates(96_000))
    }

    @Test
    fun `stereo 5_1 upmix expands mono and stereo cleanly when AC-3 transcode is active`() {
        assertEquals(2, TvAc3CodecPolicy.outputChannelCount(2, TvAc3UpmixMode.OFF))
        assertEquals(6, TvAc3CodecPolicy.outputChannelCount(2, TvAc3UpmixMode.MUSIC_MATRIX))
        assertEquals(6, TvAc3CodecPolicy.outputChannelCount(1, TvAc3UpmixMode.PRO_LOGIC_MOVIE))
        assertEquals(6, TvAc3CodecPolicy.outputChannelCount(2, TvAc3UpmixMode.PRO_LOGIC_MUSIC))
        assertEquals(6, TvAc3CodecPolicy.outputChannelCount(8, TvAc3UpmixMode.OFF))

        assertTrue(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 2,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.SURROUND,
                upmixMode = TvAc3UpmixMode.PRO_LOGIC_MUSIC,
            ),
        )
        assertFalse(
            TvAc3CodecPolicy.shouldTranscodePcm(
                sampleMimeType = MimeTypes.AUDIO_RAW,
                channelCount = 2,
                sampleRate = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                mode = TvAc3TranscodeMode.OFF,
                upmixMode = TvAc3UpmixMode.PRO_LOGIC_MUSIC,
            ),
        )
    }

    @Test
    fun `eos release delay covers buffered AC3 and IEC61937 audio and caps cleanly`() {
        // 5.1 raw AC-3 at 640 kbps (80 KB/s): 49.2 KB = 615 ms -> +500 ms -> min 1500 ms.
        assertEquals(
            1_500L,
            Ac3TranscodeSink.computeEosReleaseDelayMs(
                bufferSizeBytes = 49_200,
                sampleRate = 48_000,
                channels = 6,
                useIec61937 = false,
            ),
        )
        // 2.0 raw AC-3 at 320 kbps (40 KB/s): 49.2 KB = 1230 ms -> +500 ms = 1730 ms.
        assertEquals(
            1_730L,
            Ac3TranscodeSink.computeEosReleaseDelayMs(
                bufferSizeBytes = 49_200,
                sampleRate = 48_000,
                channels = 2,
                useIec61937 = false,
            ),
        )
        // IEC 61937 at 48 kHz stereo (192 KB/s): 49.2 KB = 256 ms -> min 1500 ms.
        assertEquals(
            1_500L,
            Ac3TranscodeSink.computeEosReleaseDelayMs(
                bufferSizeBytes = 49_200,
                sampleRate = 48_000,
                channels = 6,
                useIec61937 = true,
            ),
        )
        // Huge buffer is capped so the AVR still drops AC-3 promptly.
        assertEquals(
            4_000L,
            Ac3TranscodeSink.computeEosReleaseDelayMs(
                bufferSizeBytes = 1_000_000,
                sampleRate = 48_000,
                channels = 2,
                useIec61937 = false,
            ),
        )
        // Invalid inputs fall back safely to 1500 ms.
        assertEquals(
            1_500L,
            Ac3TranscodeSink.computeEosReleaseDelayMs(
                bufferSizeBytes = 0,
                sampleRate = 48_000,
                channels = 6,
                useIec61937 = false,
            ),
        )
    }
}
