package com.music.bitchord.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsResyncTest {

    @Test
    fun `shows resync only when synced, scrolled away, active line offscreen, and not picking`() {
        assertTrue(
            shouldShowLyricsResync(
                isSynced = true,
                browsingByDrag = true,
                activeOnScreen = false,
                picking = false,
            ),
        )
    }

    @Test
    fun `hides resync when unsynced, active line visible, or picking`() {
        assertFalse(shouldShowLyricsResync(isSynced = false, browsingByDrag = true, activeOnScreen = false, picking = false))
        assertFalse(shouldShowLyricsResync(isSynced = true, browsingByDrag = false, activeOnScreen = false, picking = false))
        assertFalse(shouldShowLyricsResync(isSynced = true, browsingByDrag = true, activeOnScreen = true, picking = false))
        assertFalse(shouldShowLyricsResync(isSynced = true, browsingByDrag = true, activeOnScreen = false, picking = true))
    }
}
