package com.music.bitchord.ui.screens

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.LibraryPlaylistOrder
import com.music.bitchord.data.settings.LibrarySort

enum class LibraryPlaylistSurface { PREVIEW, GRID }

internal sealed class LibraryPlaylistEntry(val key: String, val canReorder: Boolean) {
    class Playlist(key: String, val item: ShelfItem, val pinned: Boolean, stable: Boolean) :
        LibraryPlaylistEntry(key, stable)

    class Action(val action: LibraryPlaylistAction) : LibraryPlaylistEntry(action.key, true)
}

/** One collection, with the legacy defaults retained until the user activates Custom. */
class LibraryPlaylistLayout(
    val shelf: HomeShelf,
    pins: List<String>,
    internal val hidden: Set<String>,
    private val sort: LibrarySort,
    private val saved: LibraryPlaylistOrder,
    includeNew: Boolean = true,
    includeImport: Boolean = true,
) {
    private val playlists = buildList {
        val seen = HashSet<String>()
        shelf.items.forEachIndexed { index, item ->
            val id = item.browseId?.takeIf { it.isNotBlank() }
            val stable = id != null && seen.add(id)
            add(LibraryPlaylistEntry.Playlist(
                key = if (id != null && stable) libraryPlaylistKey(id) else "anonymous:$index",
                item = item,
                pinned = id != null && id in pins,
                stable = stable,
            ))
        }
    }
    private val newCard = if (includeNew) LibraryPlaylistEntry.Action(LibraryPlaylistAction.NEW) else null
    private val importCard = if (includeImport) LibraryPlaylistEntry.Action(LibraryPlaylistAction.IMPORT_SPOTIFY) else null
    private val actionCards = listOfNotNull(newCard, importCard)
    private val entries = (playlists + actionCards).associateBy { it.key }
    private val pinOrder = pins.mapNotNull { entries[libraryPlaylistKey(it)] as? LibraryPlaylistEntry.Playlist }
    private val defaultPlaylists = pinOrder + playlists.filter { it !in pinOrder }
    private val previewDefault = defaultPlaylists + actionCards
    private val gridDefault = listOfNotNull(newCard) + when (sort) {
        LibrarySort.DEFAULT -> defaultPlaylists
        LibrarySort.TITLE_ASC -> defaultPlaylists.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })
        LibrarySort.TITLE_DESC -> defaultPlaylists.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.item.title })
    } + listOfNotNull(importCard)

    private val custom = if (saved.active && saved.keys.isNotEmpty()) {
        val known = saved.keys.toHashSet()
        normalizePins(saved.keys.distinct().mapNotNull { entries[it] } + previewDefault.filterNot { it.key in known })
    } else null
    private val previewOrder = custom ?: previewDefault
    private val gridOrder = custom ?: gridDefault
    internal val preview = projectPreview(previewOrder)
    internal val shouldShowAll = preview.size < previewOrder.size
    private val signature = entries.mapValues { (_, entry) -> (entry as? LibraryPlaylistEntry.Playlist)?.pinned }

    internal fun entry(key: String): LibraryPlaylistEntry? = entries[key]

    internal fun displayed(surface: LibraryPlaylistSurface): List<LibraryPlaylistEntry> = when (surface) {
        LibraryPlaylistSurface.PREVIEW -> preview
        LibraryPlaylistSurface.GRID -> gridOrder
    }

    internal fun startingOrder(surface: LibraryPlaylistSurface): List<LibraryPlaylistEntry> = when (surface) {
        LibraryPlaylistSurface.PREVIEW -> previewOrder
        LibraryPlaylistSurface.GRID -> gridOrder
    }

    internal fun visibleDraft(surface: LibraryPlaylistSurface, full: List<LibraryPlaylistEntry>): List<String> =
        (if (surface == LibraryPlaylistSurface.PREVIEW) projectPreview(full) else full).map { it.key }

    internal fun canStart(key: String): Boolean = entries[key]?.canReorder == true

    fun canStart(surface: LibraryPlaylistSurface, key: String): Boolean =
        canStart(key) && displayed(surface).any { it.key == key }

    internal fun isCompatible(other: LibraryPlaylistLayout): Boolean =
        signature == other.signature && hidden == other.hidden && sort == other.sort && saved == other.saved

    private fun projectPreview(full: List<LibraryPlaylistEntry>): List<LibraryPlaylistEntry> {
        val eligible = full.filterNot { it.key in hidden }
        // The two action cards historically share a single logical preview slot.
        val regularBudget = LIBRARY_ROW_MAX_ITEMS - if (eligible.any { it is LibraryPlaylistEntry.Action }) 1 else 0
        var playlistsShown = 0
        return eligible.filter { it is LibraryPlaylistEntry.Action || playlistsShown++ < regularBudget }
    }

    internal fun normalizePins(order: List<LibraryPlaylistEntry>): List<LibraryPlaylistEntry> {
        val playlists = order.filterIsInstance<LibraryPlaylistEntry.Playlist>()
        val (pinned, unpinned) = playlists.partition { it.pinned }
        val byGroup = (pinned + unpinned).iterator()
        return order.map { if (it is LibraryPlaylistEntry.Playlist) byGroup.next() else it }
    }

    /** Refill only edited slots; hidden and overflow entries are not draft entries. */
    internal fun mergePreview(full: List<LibraryPlaylistEntry>, draft: List<LibraryPlaylistEntry>): List<LibraryPlaylistEntry> {
        val editedKeys = draft.mapTo(HashSet()) { it.key }
        val next = draft.iterator()
        val inSlots = full.map { if (it.key in editedKeys) next.next() else it }
        if (projectPreview(inSlots).map { it.key } == draft.map { it.key }) return inSlots

        // Moving an action from beyond the regular-card cutoff can otherwise push an edited
        // playlist past the cutoff. Refill just the regular slots, then put each edited action
        // in its chosen gap between visible regular cards. Other entries keep their order.
        val regulars = draft.filterIsInstance<LibraryPlaylistEntry.Playlist>()
        val regularKeys = regulars.mapTo(HashSet()) { it.key }
        val regularOrder = regulars.iterator()
        val base = full.filterNot { it is LibraryPlaylistEntry.Action && it.key in editedKeys }
            .map { if (it.key in regularKeys) regularOrder.next() else it }
        val output = mutableListOf<LibraryPlaylistEntry>()
        val pending = draft.iterator()
        var nextDraft = if (pending.hasNext()) pending.next() else null
        for (entry in base) {
            if (entry.key in regularKeys) {
                while (nextDraft is LibraryPlaylistEntry.Action) {
                    output.add(nextDraft)
                    nextDraft = if (pending.hasNext()) pending.next() else null
                }
                nextDraft = if (pending.hasNext()) pending.next() else null
            }
            output.add(entry)
        }
        while (nextDraft is LibraryPlaylistEntry.Action) {
            output.add(nextDraft)
            nextDraft = if (pending.hasNext()) pending.next() else null
        }
        return output
    }

    internal fun pinsInOrder(order: List<LibraryPlaylistEntry>): Boolean {
        var passedUnpinned = false
        for (entry in order) {
            if (entry is LibraryPlaylistEntry.Playlist) {
                if (!entry.pinned) passedUnpinned = true else if (passedUnpinned) return false
            }
        }
        return true
    }

    internal fun keysForSave(order: List<LibraryPlaylistEntry>): List<String> {
        val live = order.filter { it.canReorder }.map { it.key }
        val available = live.toHashSet()
        val next = live.iterator()
        // An absent entry (including a temporarily unavailable action) is not resurrected in
        // either view. Keep its saved rank so a partial refresh cannot erase preferences.
        return buildList {
            for (key in saved.keys.distinct()) {
                if (key !in available) add(key) else if (next.hasNext()) add(next.next())
            }
            while (next.hasNext()) add(next.next())
        }
    }
}

/** A screen-owned draft. Only [result] can hand out an order for persistence. */
@Stable
class LibraryPlaylistReorderSession(
    private val initial: LibraryPlaylistLayout,
    val surface: LibraryPlaylistSurface,
) {
    private val full = initial.startingOrder(surface)
    private val original = initial.visibleDraft(surface, full)
    private var grouped = initial.pinsInOrder(full)
    var keys by mutableStateOf(original)
        private set
    var dragging by mutableStateOf(false)
        internal set
    val canSave: Boolean get() = !dragging && keys != original

    fun matches(layout: LibraryPlaylistLayout): Boolean = initial.isCompatible(layout)

    internal fun canLift(key: String): Boolean = initial.canStart(key)

    internal fun move(fromKey: String, toKey: String): Boolean {
        if (fromKey == toKey || !initial.canStart(fromKey) || !initial.canStart(toKey)) return false
        val source = initial.entry(fromKey) as? LibraryPlaylistEntry.Playlist
        val target = initial.entry(toKey) as? LibraryPlaylistEntry.Playlist
        if (source != null && target != null && source.pinned != target.pinned) return false
        val from = keys.indexOf(fromKey)
        val to = keys.indexOf(toKey)
        if (from == -1 || to == -1) return false
        val proposed = keys.toMutableList().apply { add(to, removeAt(from)) }
        if (grouped && !initial.pinsInOrder(complete(proposed))) return false
        keys = proposed
        return true
    }

    internal fun finishDrop(beforePickup: List<String>): Boolean {
        if (grouped || surface != LibraryPlaylistSurface.GRID || keys == beforePickup) return false
        val dropped = complete(keys)
        grouped = true
        if (initial.pinsInOrder(dropped)) return false
        // Alphabetical sorts ignore pins until a real edit. After the first drop, show the
        // pinned-first Custom layout before Save, rather than silently changing it on Save.
        keys = initial.normalizePins(dropped).map { it.key }
        return true
    }

    internal fun restore(order: List<String>) {
        keys = order
    }

    fun result(live: LibraryPlaylistLayout): List<String>? {
        if (!canSave || !matches(live)) return null
        val order = complete(keys)
        return if (initial.pinsInOrder(order)) initial.keysForSave(order) else null
    }

    private fun complete(keys: List<String>): List<LibraryPlaylistEntry> {
        val draft = keys.mapNotNull(initial::entry)
        return if (surface == LibraryPlaylistSurface.PREVIEW) initial.mergePreview(full, draft) else draft
    }
}
