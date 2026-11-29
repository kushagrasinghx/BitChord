package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSongRowTest {

    @Test
    fun `a track row offers the queue actions`() {
        assertTrue(isCarSongRow("auto-browse:ctx:3", playable = true, browsable = false))
        assertTrue(isCarSongRow("dQw4w9WgXcQ", playable = true, browsable = false))
    }

    @Test
    fun `folders, the Shuffle row and info rows don't`() {
        assertFalse(isCarSongRow("playlist:PL1", playable = true, browsable = true))
        assertFalse(isCarSongRow(AUTO_SHUFFLE_PREFIX + "ctx", playable = true, browsable = false))
        assertFalse(isCarSongRow("msg:no_results", playable = false, browsable = false))
        assertFalse(isCarSongRow("msg:load_failed|x", playable = true, browsable = false))
    }
}
