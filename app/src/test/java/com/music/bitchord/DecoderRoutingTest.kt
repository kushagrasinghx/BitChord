package com.music.bitchord

import com.music.bitchord.playback.audio.AudioDecoder
import com.music.bitchord.playback.audio.next
import com.music.bitchord.playback.audio.prefersFfmpeg
import com.music.bitchord.playback.audio.usesFfmpegRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderRoutingTest {

    @Test
    fun `automatic keeps FFmpeg as the fallback at the end`() {
        assertTrue(AudioDecoder.AUTOMATIC.usesFfmpegRenderer())
        assertFalse(AudioDecoder.AUTOMATIC.prefersFfmpeg())
    }

    @Test
    fun `prefer FFmpeg keeps it in the chain and first`() {
        assertTrue(AudioDecoder.PREFER_FFMPEG.usesFfmpegRenderer())
        assertTrue(AudioDecoder.PREFER_FFMPEG.prefersFfmpeg())
    }

    @Test
    fun `system only drops the FFmpeg renderer entirely`() {
        assertFalse(AudioDecoder.SYSTEM_ONLY.usesFfmpegRenderer())
        assertFalse(AudioDecoder.SYSTEM_ONLY.prefersFfmpeg())
    }

    @Test
    fun `cycling skips engines that are not in this build`() {
        assertEquals(AudioDecoder.PREFER_FFMPEG, AudioDecoder.AUTOMATIC.next())
        assertEquals(AudioDecoder.SYSTEM_ONLY, AudioDecoder.PREFER_FFMPEG.next())
        assertEquals(AudioDecoder.AUTOMATIC, AudioDecoder.SYSTEM_ONLY.next())
    }

    @Test
    fun `future engines are listed but unavailable and route safely`() {
        assertFalse(AudioDecoder.LIBMPV.available)
        assertFalse(AudioDecoder.SYMPHONIA.available)
        assertTrue(AudioDecoder.LIBMPV.usesFfmpegRenderer())
        assertTrue(AudioDecoder.SYMPHONIA.usesFfmpegRenderer())
        assertFalse(AudioDecoder.LIBMPV.prefersFfmpeg())
        assertFalse(AudioDecoder.SYMPHONIA.prefersFfmpeg())
        // A stored future engine falls back to the first selectable mode.
        assertEquals(AudioDecoder.AUTOMATIC, AudioDecoder.LIBMPV.next())
    }
}
