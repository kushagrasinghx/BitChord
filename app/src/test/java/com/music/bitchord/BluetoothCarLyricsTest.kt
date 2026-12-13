package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BluetoothCarLyricsTest {

    @Test
    fun `returns lyric line when enabled, playing, and non-blank`() {
        assertEquals(
            "All my life I've been waiting",
            resolveAvrcpTitle(
                activeLyric = "All my life I've been waiting",
                carLyricsEnabled = true,
                isPlaying = true,
            ),
        )
    }

    @Test
    fun `returns null to restore original title when disabled, paused, or blank`() {
        assertNull(resolveAvrcpTitle("Line", carLyricsEnabled = false, isPlaying = true))
        assertNull(resolveAvrcpTitle("Line", carLyricsEnabled = true, isPlaying = false))
        assertNull(resolveAvrcpTitle("   ", carLyricsEnabled = true, isPlaying = true))
        assertNull(resolveAvrcpTitle(null, carLyricsEnabled = true, isPlaying = true))
    }
}
