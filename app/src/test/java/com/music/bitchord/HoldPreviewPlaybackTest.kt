package com.music.bitchord

import com.music.bitchord.ui.preview.MainPlayback
import com.music.bitchord.ui.preview.MainPlaybackHold
import com.music.bitchord.ui.preview.previewStartMs
import com.music.bitchord.ui.replay.year.BestPart
import com.music.bitchord.ui.replay.year.BestPartStart
import org.junit.Assert.assertEquals
import org.junit.Test

class HoldPreviewPlaybackTest {

    private class FakeMain(override var isPlaying: Boolean) : MainPlayback {
        val log = mutableListOf<String>()
        override fun pause() { log += "pause"; isPlaying = false }
        override fun play() { log += "play"; isPlaying = true }
    }

    @Test
    fun aSongThatWasPlayingIsPausedAndResumed() {
        val main = FakeMain(isPlaying = true)
        val hold = MainPlaybackHold(main)
        hold.begin()
        hold.finish()
        assertEquals(listOf("pause", "play"), main.log)
    }

    @Test
    fun aPausedPlayerStaysPausedAfterThePreview() {
        val main = FakeMain(isPlaying = false)
        val hold = MainPlaybackHold(main)
        hold.begin()
        hold.finish()
        assertEquals(emptyList<String>(), main.log)
    }

    @Test
    fun finishingTwiceResumesOnce() {
        val main = FakeMain(isPlaying = true)
        val hold = MainPlaybackHold(main)
        hold.begin()
        hold.finish()
        main.pause()
        hold.finish()
        assertEquals(listOf("pause", "play", "pause"), main.log)
    }

    @Test
    fun theBestPartIsUsedWhenItIsKnown() {
        val found = BestPartStart(42_000L, BestPartStart.Source.HEATMAP)
        assertEquals(42_000L, previewStartMs(found, 200_000L))
    }

    @Test
    fun withoutABestPartTheFixedPointIsUsed() {
        assertEquals(BestPart.fallbackMs(200_000L), previewStartMs(null, 200_000L))
    }
}
