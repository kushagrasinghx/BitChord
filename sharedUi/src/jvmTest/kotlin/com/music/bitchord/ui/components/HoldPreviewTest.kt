package com.music.bitchord.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HoldPreviewTest {

    private class FakeAudio : PreviewAudio {
        val log = mutableListOf<String>()
        val unplayable = mutableSetOf<String>()
        override fun canPlay(song: Song) = song.videoId !in unplayable
        override fun begin() { log += "begin" }
        override fun play(song: Song) { log += "play ${song.videoId}" }
        override fun finish() { log += "finish" }
    }

    private fun song(id: String) = Song(videoId = id, title = id, artist = "", thumbnailUrl = null)

    private val a = song("a")
    private val b = song("b")

    /** Two rows stacked 100px apart, the way a list lays them out. */
    private fun preview(audio: FakeAudio) = HoldPreview(audio).apply {
        track("rowA", Rect(0f, 0f, 400f, 100f), a)
        track("rowB", Rect(0f, 100f, 400f, 200f), b)
    }

    @Test
    fun holdingARowPausesTheAppAndPlaysThatSong() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.start(a)
        assertEquals(listOf("begin", "play a"), audio.log)
        assertEquals(a, preview.previewing)
    }

    @Test
    fun draggingOntoAnotherRowSwitchesTheSongOnce() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.start(a)
        preview.moveTo(Offset(50f, 150f))
        preview.moveTo(Offset(60f, 160f))
        assertEquals(listOf("begin", "play a", "play b"), audio.log)
        assertEquals(b, preview.previewing)
    }

    @Test
    fun aFingerBetweenRowsKeepsTheLastSong() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.start(a)
        preview.moveTo(Offset(50f, 500f))
        assertEquals(listOf("begin", "play a"), audio.log)
        assertEquals(a, preview.previewing)
    }

    @Test
    fun releasingStopsAndHandsBackOnce() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.start(a)
        preview.end()
        preview.end()
        assertEquals(listOf("begin", "play a", "finish"), audio.log)
        assertNull(preview.previewing)
    }

    @Test
    fun movesOutsideAHoldDoNothing() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.moveTo(Offset(50f, 150f))
        preview.end()
        assertEquals(emptyList(), audio.log)
    }

    @Test
    fun aSecondHoldDuringOneIsIgnored() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.start(a)
        preview.start(b)
        assertEquals(listOf("begin", "play a"), audio.log)
    }

    @Test
    fun aRowWithNothingToPreviewIsPassedOver() {
        val audio = FakeAudio().apply { unplayable += "b" }
        val preview = preview(audio)
        preview.start(a)
        preview.moveTo(Offset(50f, 150f))
        assertEquals(listOf("begin", "play a"), audio.log)
        assertEquals(a, preview.previewing)
    }

    @Test
    fun aHoldOnASongWithNothingToPreviewNeverStarts() {
        val audio = FakeAudio().apply { unplayable += "a" }
        val preview = preview(audio)
        preview.start(a)
        assertEquals(emptyList(), audio.log)
        assertNull(preview.previewing)
    }

    @Test
    fun aRowThatLeftTheListIsNoLongerATarget() {
        val audio = FakeAudio()
        val preview = preview(audio)
        preview.untrack("rowB")
        preview.start(a)
        preview.moveTo(Offset(50f, 150f))
        assertEquals(a, preview.previewing)
    }

    @Test
    fun aRowThatMovedIsFoundWhereItIsNow() {
        val audio = FakeAudio()
        val preview = preview(audio)
        // The list scrolled: row B is now where row A was.
        preview.track("rowB", Rect(0f, 0f, 400f, 100f), b)
        preview.track("rowA", Rect(0f, -100f, 400f, 0f), a)
        preview.start(a)
        preview.moveTo(Offset(50f, 50f))
        assertEquals(b, preview.previewing)
    }
}
