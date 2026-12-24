package com.music.bitchord.playback.karaoke

import com.music.bitchord.playback.karaoke.StemSeparator.Companion.BASS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.BINS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.CHANNELS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.DRUMS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.OTHER
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.VOCALS
import com.music.bitchord.playback.smart.VocalTracker
import kotlin.test.Test
import kotlin.test.assertEquals

class VocalStemsTest {
    /** A mask whose every cell is told apart by its channel, bin and frame. */
    private fun mask(frames: Int) = VocalTracker.VocalMask(
        ByteArray(CHANNELS * BINS * frames) { i -> ((i * 7 + i / frames) % 256).toByte() },
        frames,
        BINS,
    )

    private fun voice(mask: VocalTracker.VocalMask, channel: Int, bin: Int, frame: Int) =
        mask.values[(channel * BINS + bin) * mask.frames + frame].toInt() and 0xFF

    @Test
    fun `the voice share is the vocals, the rest is other, and drums and bass are empty`() {
        val mask = mask(5)
        val stems = vocalStems(mask, 5)
        for (channel in 0 until CHANNELS) {
            for (bin in listOf(0, 1, 700, BINS - 1)) {
                for (frame in 0 until 5) {
                    val v = voice(mask, channel, bin, frame)
                    assertEquals(v, stems.share(VOCALS, channel, bin, frame))
                    assertEquals(255 - v, stems.share(OTHER, channel, bin, frame))
                    assertEquals(0, stems.share(DRUMS, channel, bin, frame))
                    assertEquals(0, stems.share(BASS, channel, bin, frame))
                }
            }
        }
    }

    @Test
    fun `a mask longer than the stems is cut to them, a shorter one is backing past its end`() {
        val mask = mask(6)
        val shorter = vocalStems(mask, 4)
        assertEquals(4, shorter.frames)
        assertEquals(voice(mask, 1, 300, 3), shorter.share(VOCALS, 1, 300, 3))

        val longer = vocalStems(mask, 8)
        assertEquals(voice(mask, 0, 9, 5), longer.share(VOCALS, 0, 9, 5))
        assertEquals(0, longer.share(VOCALS, 0, 9, 7))
        assertEquals(255, longer.share(OTHER, 0, 9, 7))
    }
}
