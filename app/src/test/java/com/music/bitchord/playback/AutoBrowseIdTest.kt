package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A car list row's id must still say which song and list it was after the list it points into
 * is gone: the Google app's "For you" card keeps rows across BitChord restarts.
 */
class AutoBrowseIdTest {

    @Test
    fun `a song row's id carries its song and list, whatever characters they hold`() {
        val id = autoBrowseRowId("tok", 3, "dQw4w9WgXcQ", "mood:FEmusic_moods|ggMPOg1u==")
        assertEquals(AutoBrowseRowId("tok", 3, "dQw4w9WgXcQ", "mood:FEmusic_moods|ggMPOg1u=="), parseAutoBrowseRowId(id))
    }

    @Test
    fun `a local song with a colon in its id survives the round trip`() {
        val id = autoBrowseRowId("tok", 0, "local:42", "local_music")
        assertEquals("local:42", parseAutoBrowseRowId(id)?.videoId)
    }

    @Test
    fun `an id from before this format still parses, with nothing to recover from`() {
        assertEquals(AutoBrowseRowId("tok", 7, null, null), parseAutoBrowseRowId("auto-browse:tok:7"))
    }

    @Test
    fun `a Shuffle row's id carries its list`() {
        val id = autoShuffleId("tok", "playlist:PLx:y")
        assertEquals("tok" to "playlist:PLx:y", parseAutoShuffleId(id))
        assertEquals("tok" to null, parseAutoShuffleId("auto-shuffle:tok"))
    }

    @Test
    fun `ids that aren't browse rows aren't parsed`() {
        assertNull(parseAutoBrowseRowId("playlist:PLx"))
        assertNull(parseAutoBrowseRowId("auto-browse:tok:notanumber"))
        assertNull(parseAutoShuffleId("auto-browse:tok:1"))
    }
}
