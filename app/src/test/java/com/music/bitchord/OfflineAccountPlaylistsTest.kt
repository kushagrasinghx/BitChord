package com.music.bitchord

import com.music.bitchord.data.OfflineAccountPlaylist
import com.music.bitchord.data.OfflineAccountPlaylists
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Only downloaded tracks are kept, and a playlist with none is not kept at all. */
class OfflineAccountPlaylistsTest {

    private val owner = "account:profile"
    private val mix = OfflineAccountPlaylist(browseId = "VLmix", title = "Mix")

    @After
    fun tearDown() {
        OfflineAccountPlaylists.forget("")
    }

    private fun record(vararg members: String, downloaded: Set<String>, complete: Boolean = true) =
        OfflineAccountPlaylists.record(owner, mix, members.toList(), complete, downloaded)

    private fun idsOf(downloaded: Set<String>, of: String = owner) =
        OfflineAccountPlaylists.find(of, mix.browseId, downloaded)?.videoIds

    @Test
    fun `keeps the downloaded tracks in playlist order`() {
        record("a", "b", "c", downloaded = setOf("c", "a"))
        assertEquals(listOf("a", "c"), idsOf(setOf("a", "b", "c")))
    }

    @Test
    fun `a playlist with nothing downloaded is not kept`() {
        record("a", "b", downloaded = setOf("z"))
        assertEquals(emptyList<OfflineAccountPlaylist>(), OfflineAccountPlaylists.available(owner, setOf("a", "z")))
    }

    @Test
    fun `a download made after the playlist was read brings it in`() {
        record("a", "b", downloaded = emptySet())
        OfflineAccountPlaylists.onDownloadsChanged(setOf("b"))
        assertEquals(listOf("b"), idsOf(setOf("b")))
    }

    @Test
    fun `a deleted download takes the playlist with it`() {
        record("a", downloaded = setOf("a"))
        assertNull(idsOf(emptySet()))
    }

    @Test
    fun `a first page does not erase what later pages held`() {
        record("a", "b", downloaded = setOf("b"))
        record("a", downloaded = setOf("a", "b"), complete = false)
        assertEquals(listOf("a", "b"), idsOf(setOf("a", "b")))
    }

    @Test
    fun `a complete listing drops a track taken out of the playlist`() {
        record("a", "b", downloaded = setOf("a", "b"))
        record("a", downloaded = setOf("a", "b"))
        assertEquals(listOf("a"), idsOf(setOf("a", "b")))
    }

    @Test
    fun `another account does not see it`() {
        record("a", downloaded = setOf("a"))
        assertNull(idsOf(setOf("a"), of = "someone:else"))
    }

    @Test
    fun `follows renames and removals in the library`() {
        record("a", downloaded = setOf("a"))
        OfflineAccountPlaylists.syncLibrary(owner, listOf(mix.copy(title = "Renamed")))
        assertEquals("Renamed", OfflineAccountPlaylists.find(owner, mix.browseId, setOf("a"))?.title)
        OfflineAccountPlaylists.syncLibrary(owner, emptyList())
        assertNull(idsOf(setOf("a")))
    }
}
