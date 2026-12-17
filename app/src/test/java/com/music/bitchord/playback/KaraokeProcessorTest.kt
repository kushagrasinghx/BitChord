package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.karaoke.Instrumental
import java.nio.ShortBuffer
import org.junit.Assert.*
import org.junit.Test

class KaraokeProcessorTest {
    private val source = Instrumental(ShortBuffer.wrap(ShortArray(44100 * 4) {
        if (it % 2 == 0) 8192 else -8192
    }), 0)
    private fun mixer(value: Float = 0f) = KaraokeProcessor().apply {
        configure(48000, 2)
        blockTrackUs = 0
        setMusic(source)
        enabled = true
        level = value
    }
    private fun KaraokeProcessor.render() = AudioBlock(2, 1024).also {
        it.reset(1024)
        it.samples.fill(0.75f)
        process(it)
    }.samples

    @Test fun previewCrossesBlockBoundaryAndDoesNotLeakVocalsOnSeek() {
        val m = mixer()
        val block = Instrumental.BLOCK
        val pages = Array(2) { c -> ShortBuffer.wrap(ShortArray(2 * block) { (8192 * (c+1)).toShort() }) }
        m.setMusic(Instrumental(pages, 0L))
        m.blockTrackUs = 4_990_000L
        val x = m.render()
        assertEquals(0.25f, x[0], 0f)
        assertEquals(0.5f, x.last(), 0f)
        m.blockTrackUs = 10_500_000L
        assertTrue(m.render().all { it == 0f })
    }

    @Test fun zeroUsesInstrumentalStereo() {
        val x = mixer().render()
        for (i in x.indices) assertEquals(if (i % 2 == 0) 0.25f else -0.25f, x[i], 0f)
    }
    @Test fun fullLevelIsOriginal() {
        assertTrue(mixer(1f).render().all { it == 0.75f })
    }
    @Test fun halfLevelMixes() {
        val x = mixer(0.5f).render()
        assertEquals(0.5f, x[0], 0f)
        assertEquals(0.25f, x[1], 0f)
    }
    @Test fun noDelayOrChangeDuringPreparation() {
        val m = mixer().apply { setMusic(null) }
        assertEquals(0L, m.latencyUs)
        assertTrue(m.render().all { it == 0.75f })
    }
    @Test fun newTrackDoesNotInheritBacking() {
        val m = mixer()
        m.onStreamBoundary()
        assertTrue(m.render().all { it == 0.75f })
    }
    @Test fun disabledAndMonoAreUntouched() {
        val m = mixer()
        m.enabled = false
        assertTrue(m.render().all { it == 0.75f })
        m.enabled = true
        m.configure(44100, 1)
        m.blockTrackUs = 0
        assertTrue(m.render().all { it == 0.75f })
    }
    @Test fun seekUsesTimestampAndSampleRate() {
        val pcm = ShortArray(44100 * 4)
        pcm[44100 * 2] = 16384
        val m = mixer()
        m.setMusic(Instrumental(ShortBuffer.wrap(pcm), 10000))
        m.flush()
        m.blockTrackUs = 1010000
        assertEquals(0.5f, m.render()[0], 0.0001f)
    }
}
