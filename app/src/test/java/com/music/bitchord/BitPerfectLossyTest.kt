package com.music.bitchord.playback.audio.bitperfect

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class BitPerfectLossyTest {

    private fun lossyDecodedFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setSampleRate(44_100)
        .setChannelCount(2)
        .setEncoderDelay(1024)
        .setEncoderPadding(512)
        .build()

    @Test
    fun `rejects lossy formats with encoder priming when allowLossy is false`() {
        val sink = BitPerfectAudioSink(
            outputs = BitPerfectAudioSinkTest.FakeOutputs(),
            allowLossy = { false },
        )
        assertFalse(sink.canAccept(lossyDecodedFormat()))
    }

    @Test
    fun `accepts lossy formats with encoder priming when allowLossy is true`() {
        val sink = BitPerfectAudioSink(
            outputs = BitPerfectAudioSinkTest.FakeOutputs(),
            allowLossy = { true },
        )
        assertTrue(sink.canAccept(lossyDecodedFormat()))
    }
}
