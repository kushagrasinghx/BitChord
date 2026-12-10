package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A title made only of symbols — "$・¥・€" — has no letters or digits for the
 * word pass to keep, and used to leave [TrackMatcher.queries] with nothing to
 * ask, so no source was ever searched for the track.
 */
class TrackMatcherSymbolTitleTest {
    private fun song(title: String, artist: String) =
        Song(videoId = "x", title = title, artist = artist, thumbnailUrl = null)

    @Test
    fun aSymbolOnlyTitleIsQueried() {
        assertEquals(
            listOf("$・¥・€ 福賀くるみ", "$・¥・€"),
            TrackMatcher.queries(TrackMatcher.Target("$・¥・€", "福賀くるみ")),
        )
        assertEquals(
            listOf("?!"),
            TrackMatcher.queries(TrackMatcher.Target("  ?! ", "")),
        )
    }

    @Test
    fun aPackagingOnlyTitleStillAsksNothing() {
        assertEquals(emptyList(), TrackMatcher.queries(TrackMatcher.Target("(Official Video)", "Artist")))
        assertEquals(emptyList(), TrackMatcher.queries(TrackMatcher.Target("   ", "Artist")))
    }

    @Test
    fun aSymbolOnlyTitleMatchesItsVerbatimListing() {
        assertTrue(TrackMatcher.matches(song("$・¥・€", "福賀くるみ"), "$・¥・€", "福賀くるみ"))
        assertTrue(TrackMatcher.matches(song("?!", "Artist"), "?!", "Artist"))
    }

    @Test
    fun aSymbolOnlyTitleDoesNotMatchADifferentOne() {
        assertFalse(TrackMatcher.matches(song("?!", "Artist"), "!!!", "Artist"))
        assertFalse(TrackMatcher.matches(song("Some Song", "Artist"), "?!", "Artist"))
    }
}
