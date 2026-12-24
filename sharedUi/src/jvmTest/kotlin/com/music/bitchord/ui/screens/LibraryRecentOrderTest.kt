package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryRecentOrderTest {
    private fun shelf(vararg ids: String) = HomeShelf(
        "Playlists",
        ids.map { ShelfItem(title = it, subtitle = "", thumbnailUrl = null, videoId = null, browseId = it) },
    )

    private fun HomeShelf.ids() = items.map { it.browseId }

    @Test fun nothingPlayedLeavesTheOrderAlone() {
        assertEquals(listOf("a", "b", "c"), shelf("a", "b", "c").recentFirst(emptyList()).ids())
    }

    @Test fun latestPlayedLeadsAndTheRestKeepTheirOrder() {
        assertEquals(listOf("d", "b", "a", "c"), shelf("a", "b", "c", "d").recentFirst(listOf("d", "b")).ids())
    }

    @Test fun releasesNotOnTheShelfAreIgnored() {
        assertEquals(listOf("b", "a"), shelf("a", "b").recentFirst(listOf("elsewhere", "b")).ids())
    }

    @Test fun pinsStayAheadOfRecentlyPlayed() {
        val ordered = shelf("a", "b", "c", "d").recentFirst(listOf("d", "c")).pinnedFirst(listOf("b"))
        assertEquals(listOf("b", "d", "c", "a"), ordered.ids())
    }

    @Test fun playingAPinnedPlaylistDoesNotReorderThePins() {
        val ordered = shelf("a", "b", "c").recentFirst(listOf("c")).pinnedFirst(listOf("a", "c"))
        assertEquals(listOf("a", "c", "b"), ordered.ids())
    }

    @Test fun albumsGoPinnedThenRecentThenTheRest() {
        val albums = HomeShelf(
            "Albums",
            listOf("MPREb_1", "MPREb_2", "MPREb_3", "MPREb_4").map {
                ShelfItem(title = it, subtitle = "", thumbnailUrl = null, videoId = null, browseId = it)
            },
        )
        // Pins and plays of playlists are in the same lists, and move nothing here.
        val ordered = albums.recentFirst(listOf("VLPL1", "MPREb_4")).pinnedFirst(listOf("VLPL2", "MPREb_3"))
        assertEquals(listOf("MPREb_3", "MPREb_4", "MPREb_1", "MPREb_2"), ordered.ids())
    }
}
