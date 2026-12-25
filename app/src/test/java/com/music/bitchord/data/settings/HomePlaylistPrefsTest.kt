package com.music.bitchord.data.settings

import com.music.bitchord.data.model.HomeLayout
import com.music.bitchord.data.model.HomeSectionPref
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.components.libraryPlaylistShelf
import com.music.bitchord.ui.components.resolve
import com.music.bitchord.data.model.arrange
import com.music.bitchord.data.model.editableSections
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePlaylistPrefsTest {
    private val ids = listOf("VLtestAlpha", "VLtestBeta", "VLtestGamma")
    private val items = ids.map { ShelfItem("Same title", "", null, null, it) }
    private val library = HomeShelf("Playlists", items)

    @Test
    fun onlyAccountPlaylistShelfFeedsHomeAndShowAll() {
        val page = LibraryPage(emptyList(), emptyList(), listOf(HomeShelf("Albums", items), library))
        val state = UiState.Success(page)
        assertTrue(libraryPlaylistShelf(false, state).items.isEmpty())
        val shelf = libraryPlaylistShelf(true, state)
        assertEquals(library, shelf)
        val home = HomePlaylistPrefs().toggleVisibility(ids.first()).resolve(shelf, emptyList())
        assertEquals(items.drop(1), home.visible)
        assertEquals(items, libraryPlaylistShelf(true, state).items)
    }

    @Test
    fun defaultFollowsLibraryPinsUntilManualOrderAndReset() {
        val pins = listOf(ids.last())
        val defaults = HomePlaylistPrefs()
        assertEquals(listOf(items[2], items[0], items[1]), defaults.resolve(library, pins).visible)
        val manual = defaults.reorder(ids).toggleVisibility(ids[1])
        assertEquals(listOf(items[0], items[2]), manual.resolve(library, pins).visible)
        assertEquals(items, manual.toggleVisibility(ids[1]).resolve(library, pins).visible)
        assertEquals(items.last(), HomePlaylistPrefs().resolve(library, pins).visible.first())
        assertEquals(ids, library.items.map { it.browseId })
    }

    @Test
    fun creationAppendsVisibleItemsEvenWhenNewlyPinnedAndFeedReverses() {
        val prefs = HomePlaylistPrefs(order = ids.reversed(), hidden = ids.toSet())
        val added = items.first().copy(browseId = "VLtestDelta")
        val result = prefs.resolve(library.copy(items = listOf(added) + items), listOf("VLtestDelta"))
        assertEquals(listOf(added), result.visible)
        assertEquals(items.reversed() + added, result.items)
        val another = added.copy(browseId = "VLtestEpsilon")
        val refreshed = result.prefs.resolve(library.copy(items = listOf(another, added) + items), emptyList())
        assertEquals(listOf(added, another), refreshed.visible)
    }

    @Test
    fun renameDeletionAndDuplicatesUseIdsInsteadOfTitles() {
        val prefs = HomePlaylistPrefs(order = ids.reversed(), hidden = setOf(ids[1]))
        val renamed = items.last().copy(title = "Renamed")
        val changed = listOf(renamed, items[1].copy(title = "Hidden"), items.last(), renamed.copy(browseId = null))
        val result = prefs.resolve(library.copy(items = changed), emptyList())
        assertEquals(listOf(renamed), result.visible)
        assertEquals(2, result.items.size)
    }

    @Test
    fun errorPartialRefreshAndRestartPreserveHiddenAndMissingSlots() {
        val prefs = HomePlaylistPrefs(order = ids, hidden = setOf(ids[1]))
        for (state in listOf(UiState.Loading, UiState.Error("offline"))) {
            val unavailable = prefs.resolve(libraryPlaylistShelf(true, state), emptyList())
            assertTrue(unavailable.items.isEmpty())
            assertEquals(prefs, unavailable.prefs)
        }
        val reordered = prefs.reorder(listOf(ids[2], ids[0]))
        val stored = Json.encodeToString(HomePlaylistPrefs.serializer(), reordered)
        val restored = Json.decodeFromString(HomePlaylistPrefs.serializer(), stored)
        assertEquals(ids.reversed(), restored.order)
        assertEquals(listOf(items[2], items[0]), restored.resolve(library, emptyList()).visible)
    }

    @Test
    fun unchangedLibraryNeedsNoPreferenceWriteAndNoVisibilityCopy() {
        val prefs = HomePlaylistPrefs(order = ids)
        val home = prefs.resolve(library, emptyList())
        assertSame(prefs, home.prefs)
        assertSame(home.items, home.visible)
        val loading = libraryPlaylistShelf(true, UiState.Loading)
        assertSame(prefs, prefs.resolve(loading, emptyList()).prefs)
    }

    @Test
    fun accountSwitchClearsOldCardsAndRestoresOrderFromReturningLibrary() {
        val prefs = HomePlaylistPrefs(order = ids.reversed(), hidden = setOf(ids[1]))
        val other = items.first().copy(browseId = "VLother", title = "Other account")
        val state = UiState.Success(LibraryPage(emptyList(), emptyList(), listOf(library)))
        assertTrue(prefs.resolve(libraryPlaylistShelf(false, state), emptyList()).visible.isEmpty())
        val next = prefs.resolve(library.copy(items = listOf(other)), emptyList())
        assertEquals(listOf(other), next.visible)
        val returning = next.prefs.resolve(libraryPlaylistShelf(true, state), emptyList())
        assertEquals(listOf(items[2], items[0]), returning.visible)
        assertSame(next.prefs, returning.prefs)
    }

    @Test
    fun homeRowSurvivesMissingFeedAndRespectsLayoutEvenWithSameShelfTitle() {
        val local = HomeSectionPref(HomeLayout.MY_PLAYLISTS, "My Playlists")
        val remote = HomeSectionPref(HomeLayout.shelfKey(local.title), local.title)
        val layout = HomeLayout(listOf(local, remote))
        assertEquals(listOf(local), layout.arrange(listOf(local)))
        assertEquals(listOf(local, remote), layout.arrange(listOf(remote, local)))
        val hidden = HomeLayout(listOf(local.copy(visible = false)))
        assertTrue(hidden.arrange(listOf(local)).isEmpty())
        assertEquals("Listelerim", hidden.editableSections(listOf(local.copy(title = "Listelerim"))).single().title)
    }
}
