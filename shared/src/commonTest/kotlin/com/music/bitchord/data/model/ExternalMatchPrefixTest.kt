package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalMatchPrefixTest {

    private fun song(videoId: String) = Song(videoId, "Title", "Artist", null)

    @Test
    fun listenBrainzRowsAreUnresolvedUntilMatched() {
        assertTrue(song(LISTENBRAINZ_PENDING_PREFIX + "273c17b3").isMatchPending)
        assertTrue(song(LISTENBRAINZ_MISSING_PREFIX + "273c17b3").isMatchMissing)
        assertTrue(song(LISTENBRAINZ_PENDING_PREFIX + "273c17b3").isUnresolvedSpotify)
        assertTrue(song(LISTENBRAINZ_MISSING_PREFIX + "273c17b3").isUnresolvedSpotify)
    }

    @Test
    fun spotifyRowsKeepTheirBehaviour() {
        assertTrue(song(SPOTIFY_PENDING_PREFIX + "t1").isMatchPending)
        assertTrue(song(SPOTIFY_MISSING_PREFIX + "t1").isMatchMissing)
        assertTrue(song(SPOTIFY_MISSING_PREFIX + "t1").isUnresolvedSpotify)
    }

    @Test
    fun playableRowsAreNotUnresolved() {
        assertFalse(song("dQw4w9WgXcQ").isUnresolvedSpotify)
        assertFalse(song("dQw4w9WgXcQ").isMatchPending)
        assertFalse(song("dQw4w9WgXcQ").isMatchMissing)
    }

    @Test
    fun pageAndVideoPrefixesCannotBeConfused() {
        assertFalse(LISTENBRAINZ_PAGE_PREFIX.startsWith(LISTENBRAINZ_PENDING_PREFIX))
        assertFalse(LISTENBRAINZ_PAGE_PREFIX.startsWith(LISTENBRAINZ_MISSING_PREFIX))
        assertFalse(LISTENBRAINZ_PENDING_PREFIX.startsWith(LISTENBRAINZ_PAGE_PREFIX))
        assertFalse(LISTENBRAINZ_MISSING_PREFIX.startsWith(LISTENBRAINZ_PAGE_PREFIX))
    }
}
