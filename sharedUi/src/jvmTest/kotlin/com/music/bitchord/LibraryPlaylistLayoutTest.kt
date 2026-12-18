package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.LibraryPlaylistOrder
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.screens.LibraryPlaylistAction
import com.music.bitchord.ui.screens.LibraryPlaylistEntry
import com.music.bitchord.ui.screens.LibraryPlaylistLayout
import com.music.bitchord.ui.screens.LibraryPlaylistReorderSession
import com.music.bitchord.ui.screens.LibraryPlaylistSurface
import com.music.bitchord.ui.screens.libraryPlaylistKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPlaylistLayoutTest {
    private val create = LibraryPlaylistAction.NEW.key
    private val spotify = LibraryPlaylistAction.IMPORT_SPOTIFY.key
    private val preview = LibraryPlaylistSurface.PREVIEW
    private val grid = LibraryPlaylistSurface.GRID

    @Test
    fun `visibility action hides in preview and only unhides in the grid`() {
        for (key in listOf(id("A"), create, spotify)) {
            val visible = layout("A")
            assertTrue(preview.offersVisibilityAction(key in visible.hidden))
            assertFalse(grid.offersVisibilityAction(key in visible.hidden))

            val hidden = layout("A", hidden = setOf(key))
            assertFalse(preview.offersVisibilityAction(key in hidden.hidden))
            assertTrue(grid.offersVisibilityAction(key in hidden.hidden))
            assertFalse(key in hidden.keys(preview))
            assertTrue(key in hidden.keys(grid))
        }
    }

    @Test
    fun `hidden cards are filtered before the legacy preview budget`() {
        val collection = layout("A B C D E F", hidden = setOf(id("B"), create))
        assertEquals(keys("A C D E") + spotify, collection.keys(preview))
        assertEquals(listOf(create) + keys("A B C D E F") + spotify, collection.keys(grid))
        assertTrue(collection.shouldShowAll)
        val bothActionsHidden = layout("A B C D E F", hidden = setOf(create, spotify))
        assertEquals(keys("A B C D E"), bothActionsHidden.keys(preview))
    }

    @Test
    fun `all hidden still exposes Show all and independent action keys`() {
        val collection = layout("A", hidden = setOf(id("A"), create, spotify))
        assertTrue(collection.keys(preview).isEmpty())
        assertTrue(collection.shouldShowAll)
        assertEquals(listOf(create, id("A"), spotify), collection.keys(grid))
        assertFalse(id(create) == create)
        assertFalse(id(spotify) == spotify)
    }

    @Test
    fun `preview move refills displayed slots without moving hidden or overflow playlists`() {
        val hidden = setOf(id("H"))
        val collection = layout("A H B C D E F", hidden = hidden)
        val draft = LibraryPlaylistReorderSession(collection, preview)
        assertTrue(draft.move(id("A"), id("B")))
        val saved = requireNotNull(draft.result(collection))
        assertEquals(keys("B H A C D E F") + listOf(create, spotify), saved)
        val unhidden = layout("A H B C D E F", saved = LibraryPlaylistOrder(saved, active = true))
        assertEquals(keys("B H A C") + listOf(create, spotify), unhidden.keys(preview))
    }

    @Test
    fun `moving an action forward cannot promote an overflow playlist`() {
        val collection = layout("A B C D E F")
        val draft = LibraryPlaylistReorderSession(collection, preview)
        assertTrue(draft.move(create, id("A")))
        assertTrue(draft.move(spotify, id("B")))
        val saved = LibraryPlaylistOrder(requireNotNull(draft.result(collection)), active = true)
        val restarted = layout("A B C D E F", saved = saved)
        assertEquals(listOf(create, id("A"), spotify) + keys("B C D"), restarted.keys(preview))
        assertEquals(listOf(create, id("A"), spotify) + keys("B C D E F"), restarted.keys(grid))
    }

    @Test
    fun `grid can move a hidden playlist and both actions without unhiding anything`() {
        val hidden = setOf(id("B"))
        val collection = layout("A B C D", hidden = hidden)
        val draft = LibraryPlaylistReorderSession(collection, grid)
        assertTrue(draft.move(id("B"), id("D")))
        assertTrue(draft.move(spotify, create))
        assertTrue(draft.move(create, id("C")))
        val saved = LibraryPlaylistOrder(requireNotNull(draft.result(collection)), active = true)
        val persisted = layout("A B C D", hidden = hidden, saved = saved)
        assertEquals(listOf(spotify) + keys("A C") + listOf(create) + keys("D B"), persisted.keys(grid))
        assertFalse(id("B") in persisted.keys(preview))
    }

    @Test
    fun `sort round trip restores the exact saved order and preview defaults to feed order`() {
        val saved = LibraryPlaylistOrder(keys("B C A"), active = true)
        val title = layout("A C B", sort = LibrarySort.TITLE_ASC, saved = saved.copy(active = false))
        assertEquals(listOf(create) + keys("A B C") + spotify, title.keys(grid))
        assertEquals(keys("A C B") + listOf(create, spotify), title.keys(preview))
        val custom = layout("A C B", sort = LibrarySort.TITLE_ASC, saved = saved)
        assertEquals(keys("B C A") + listOf(create, spotify), custom.keys(grid))
        assertEquals(custom.keys(grid), custom.keys(preview))
    }

    @Test
    fun `alphabetical draft starts unchanged and saves the displayed edit without regrouping`() {
        val collection = layout("Z B A", sort = LibrarySort.TITLE_ASC)
        val draft = LibraryPlaylistReorderSession(collection, grid)
        assertEquals(listOf(create) + keys("A B Z") + spotify, draft.keys)
        assertFalse(draft.canSave)
        assertNull(draft.result(collection))
        assertTrue(draft.move(id("A"), id("Z")))
        assertEquals(listOf(create) + keys("B Z A") + spotify, draft.keys)
        assertEquals(draft.keys, draft.result(collection))
    }

    @Test
    fun `both surfaces can move pinned entries or cross them without clearing pins`() {
        val pins = listOf("PinnedA", "PinnedB")
        val savedOrder = LibraryPlaylistOrder(keys("PinnedA PinnedB C D") + listOf(create, spotify), active = true)
        val collection = layout("D C PinnedB PinnedA", saved = savedOrder, pins = pins)
        for (surface in listOf(preview, grid)) {
            val movePin = LibraryPlaylistReorderSession(collection, surface)
            assertTrue(movePin.move(id("PinnedB"), id("C")))
            val saved = requireNotNull(movePin.result(collection))
            val refreshed = layout("C D PinnedA PinnedB", saved = LibraryPlaylistOrder(saved, active = true), pins = pins)
            assertEquals(keys("PinnedA C PinnedB D") + listOf(create, spotify), refreshed.keys(grid))
            assertEquals(refreshed.keys(grid), refreshed.keys(preview))
            assertTrue((refreshed.entry(id("PinnedB")) as LibraryPlaylistEntry.Playlist).isPinned)

            val moveBeforePin = LibraryPlaylistReorderSession(collection, surface)
            assertTrue(moveBeforePin.move(id("D"), id("PinnedA")))
            assertEquals(keys("D PinnedA PinnedB C") + listOf(create, spotify), moveBeforePin.result(collection))
        }
    }

    @Test
    fun `pins prioritize default order but not alphabetical sorting or hidden preview entries`() {
        val pins = listOf("F", "E", "B")
        val hidden = setOf(id("F"))
        val collection = layout("A B C D E F", hidden = hidden, pins = pins)
        assertEquals(keys("E B A C") + listOf(create, spotify), collection.keys(preview))
        assertEquals(listOf(create) + keys("F E B A C D") + spotify, collection.keys(grid))

        val sorted = layout("A B C D E F", hidden = hidden, pins = pins, sort = LibrarySort.TITLE_ASC)
        assertEquals(collection.keys(preview), sorted.keys(preview))
        assertEquals(listOf(create) + keys("A B C D E F") + spotify, sorted.keys(grid))
    }

    @Test
    fun `stale membership cannot save but metadata updates keep stable identity`() {
        val collection = layout("A B C")
        val draft = LibraryPlaylistReorderSession(collection, grid)
        assertTrue(draft.move(id("A"), id("B")))
        assertNull(draft.result(layout("A B C D")))
        assertNull(draft.result(layout("A B")))
        assertNull(draft.result(layout("A B C", hidden = setOf(id("C")))))
        assertNull(draft.result(layout("A B C", includeImport = false)))
        assertNull(draft.result(layout("A B C", pins = listOf("C"))))
        assertEquals(draft.result(collection), draft.result(layout("A B C", titlePrefix = "Renamed ")))
    }

    @Test
    fun `new entries append deterministically and absent ranks survive without rendering`() {
        val saved = LibraryPlaylistOrder(listOf(id("C"), spotify, id("B"), id("Removed"), id("A")), active = true)
        val collection = layout("A B C D", saved = saved, includeImport = false)
        assertEquals(keys("C B A D") + create, collection.keys(grid))
        val draft = LibraryPlaylistReorderSession(collection, grid)
        assertTrue(draft.move(id("B"), id("C")))
        val next = requireNotNull(draft.result(collection))
        assertEquals(listOf(id("B"), spotify, id("C"), id("Removed"), id("A"), id("D"), create), next)
        val availableAgain = layout("A B C D", saved = LibraryPlaylistOrder(next, true))
        assertEquals(listOf(id("B"), spotify) + keys("C A D") + create, availableAgain.keys(grid))
    }

    @Test
    fun `cancelled drag can restore last completed draft without changing persisted state`() {
        val collection = layout("A B C")
        val draft = LibraryPlaylistReorderSession(collection, preview)
        assertTrue(draft.move(id("A"), id("C")))
        val beforePickup = draft.keys
        assertTrue(draft.move(id("C"), id("A")))
        draft.restore(beforePickup)
        assertEquals(beforePickup, draft.keys)
        assertEquals(keys("A B C") + listOf(create, spotify), collection.keys(preview))
    }

    private fun layout(
        ids: String,
        hidden: Set<String> = emptySet(),
        sort: LibrarySort = LibrarySort.DEFAULT,
        saved: LibraryPlaylistOrder = LibraryPlaylistOrder(),
        includeImport: Boolean = true,
        titlePrefix: String = "",
        pins: List<String> = emptyList(),
    ) = LibraryPlaylistLayout(
        shelf = HomeShelf("Playlists", ids.split(' ').map { key ->
            ShelfItem(titlePrefix + key, "Playlist", thumbnailUrl = null, videoId = null, browseId = key)
        }),
        hidden = hidden,
        sort = sort,
        saved = saved,
        includeImport = includeImport,
        pinnedPlaylists = pins,
    )

    private fun id(value: String) = libraryPlaylistKey(value)
    private fun keys(ids: String) = ids.split(' ').map(::id)
    private fun LibraryPlaylistLayout.keys(surface: LibraryPlaylistSurface) = displayed(surface).map { it.key }
}
