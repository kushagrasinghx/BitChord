package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlin.test.Test
import kotlin.test.assertEquals

class QuickPicksTest {

    private fun song(id: String) = ShelfItem(id, "Artist", null, videoId = id, browseId = null)
    private fun album(id: String) = ShelfItem(id, "Album • Artist", null, videoId = null, browseId = id)

    @Test
    fun `a full quick picks shelf is the list`() {
        val shelves = listOf(
            HomeShelf("Quick picks", (1..8).map { song("q$it") }),
            HomeShelf("New releases", listOf(song("n1"))),
        )
        assertEquals((1..8).map { "q$it" }, YtMusicRepository.quickPicksFromHome(shelves, emptySet()).map { it.videoId })
    }

    @Test
    fun `a picks shelf of mostly albums leads the list instead of being all of it`() {
        // Seen on a real home feed: "Top Picks for You" held one song among album and artist cards.
        val shelves = listOf(
            HomeShelf("Top Picks for You", listOf(album("a1"), song("mj"), album("a2"))),
            HomeShelf("Forgotten favourites", listOf(song("f1"), song("f2"), song("f3"))),
            HomeShelf("Similar to EsDeeKid", listOf(song("s1"), song("s2"))),
        )
        assertEquals(listOf("mj", "f1", "f2", "f3", "s1", "s2"), YtMusicRepository.quickPicksFromHome(shelves, emptySet()).map { it.videoId })
    }
}
