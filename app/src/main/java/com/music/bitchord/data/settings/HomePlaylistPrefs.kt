package com.music.bitchord.data.settings

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlinx.serialization.Serializable

/** Absent IDs survive partial Library responses. New playlists start visible. */
@Serializable
data class HomePlaylistPrefs(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
) {
    fun toggleVisibility(id: String) = copy(hidden = if (id in hidden) hidden - id else hidden + id)

    fun reorder(ids: List<String>): HomePlaylistPrefs {
        // Leave temporarily absent playlists in their original slots.
        val available = ids.toSet()
        val next = available.iterator()
        val merged = order.distinct().map { if (it in available) next.next() else it }
        return copy(order = merged + next.asSequence())
    }

    fun arrange(shelf: HomeShelf): HomePlaylists {
        if (shelf.items.isEmpty()) return HomePlaylists(emptyList(), this)
        val remaining = linkedMapOf<String, ShelfItem>()
        for (item in shelf.items) {
            val id = item.browseId
            if (!id.isNullOrBlank()) remaining.putIfAbsent(id, item)
        }
        if (order.isEmpty()) return HomePlaylists(remaining.values.toList(), this)
        val ordered = buildList(remaining.size) {
            for (id in order) remaining.remove(id)?.let { add(it) }
            addAll(remaining.values)
        }
        val updated = if (remaining.isEmpty()) this else copy(order = order + remaining.keys)
        return HomePlaylists(ordered, updated)
    }
}

data class HomePlaylists(
    val items: List<ShelfItem>,
    val prefs: HomePlaylistPrefs,
) {
    val visible = if (prefs.hidden.isEmpty()) items else items.filterNot { it.browseId in prefs.hidden }
}
