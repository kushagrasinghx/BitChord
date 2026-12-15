package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The car's cached lists (Recents, Quick picks, Liked, Playlists, Home) belong to one account. */
class OfAccountTest {

    @Test
    fun `a list cached for the signed-in account is served`() {
        assertEquals(listOf("song"), ofAccount(listOf("song"), cachedFor = "alice", current = "alice"))
    }

    @Test
    fun `after switching account the previous account's list is never served`() {
        assertNull(ofAccount(listOf("alice's liked"), cachedFor = "alice", current = "bob"))
    }

    @Test
    fun `after signing out the account's list is not served`() {
        assertNull(ofAccount(listOf("alice's recents"), cachedFor = "alice", current = null))
    }

    @Test
    fun `a list cached while signed out is not served once someone signs in`() {
        assertNull(ofAccount(listOf("signed-out picks"), cachedFor = null, current = "alice"))
    }

    @Test
    fun `a list cached while signed out is served while still signed out`() {
        assertEquals(listOf("signed-out picks"), ofAccount(listOf("signed-out picks"), cachedFor = null, current = null))
    }
}
