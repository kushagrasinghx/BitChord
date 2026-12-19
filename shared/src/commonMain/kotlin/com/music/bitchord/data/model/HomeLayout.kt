package com.music.bitchord.data.model

import kotlinx.serialization.Serializable

/**
 * One row of Home as the listener arranged it: a stable [key] to match the row
 * the feed hands over, the [title] the editor calls it, and whether it is
 * [visible] on Home.
 *
 * The key is what survives feeds changing under it: built-in rows have reserved
 * keys (see [HomeLayout.TOP_PICKS] and friends) and a YouTube shelf is named by
 * its title, so a row keeps its place and its switch across refetches, restarts
 * and new shelves appearing above it.
 */
@Serializable
data class HomeSectionPref(
    val key: String,
    val title: String,
    val visible: Boolean = true,
)

/**
 * The listener's own order and visibility for Home's rows.
 *
 * An empty [sections] list is deliberately the default: it means "everything
 * the feed offers, in the order it arrives", which is what Home did before it
 * was adjustable and what "Restore default" goes back to. Storing choices only
 * once they have been made also means a new built-in row, or a shelf YouTube
 * started serving, appears without anyone having to have toggled it on.
 */
@Serializable
data class HomeLayout(
    val sections: List<HomeSectionPref> = emptyList(),
) {
    val isDefault: Boolean get() = sections.isEmpty()

    fun isVisible(key: String): Boolean =
        sections.firstOrNull { it.key == key }?.visible ?: true

    companion object {
        val Default = HomeLayout()

        /** Home's Top Picks for You row. */
        const val TOP_PICKS = "top_picks"

        /** Continue listening: started podcast episodes, after Top Picks. */
        const val CONTINUE_LISTENING = "continue_listening"

        /** Find Your Mood, the lead row of moods. */
        const val FIND_YOUR_MOOD = "find_your_mood"

        /** The dedicated Recently played shelf, which has its own switch too. */
        const val RECENTS = "recents"

        private const val SHELF_PREFIX = "shelf:"

        /** The key a YouTube shelf is known by: its title, case-folded. */
        fun shelfKey(title: String): String = SHELF_PREFIX + title.trim().lowercase()

        fun isShelfKey(key: String): Boolean = key.startsWith(SHELF_PREFIX)

        /**
         * The key for a shelf: [RECENTS] for the dedicated history row, so its
         * own switch and this editor agree, and [shelfKey] for the rest.
         */
        fun keyForShelf(title: String, recentTitle: String = "Recents"): String =
            if (title.trim().equals(recentTitle.trim(), ignoreCase = true)) RECENTS else shelfKey(title)
    }
}

/**
 * The order [natural] should be drawn in under this layout.
 *
 * Rows the layout names come first, in the layout's order, with the saved
 * visibility applied. Rows it has never seen — a shelf YouTube only just
 * started serving, or a built-in added in a later version — follow in the order
 * the feed handed them over, so neither can vanish just because nobody has
 * dragged them yet. Hidden rows are dropped.
 *
 * [natural] must therefore be the feed's own order, with every row visible, as
 * Home would have drawn it without any layout at all.
 */
fun HomeLayout.arrange(natural: List<HomeSectionPref>): List<HomeSectionPref> {
    val rows = natural.distinctBy { it.key }
    if (sections.isEmpty()) return rows.filter { it.visible }
    val byKey = rows.associateBy { it.key }
    val arranged = sections.distinctBy { it.key }.mapNotNull { saved ->
        byKey[saved.key]?.let { naturalPref -> naturalPref.copy(visible = saved.visible) }
    }
    // Keys are taken before hiding, or a row the listener switched off would
    // look unseen and reappear below the ones they kept.
    val arrangedKeys = arranged.mapTo(HashSet()) { it.key }
    val unseen = rows.filter { it.key !in arrangedKeys && it.visible }
    return arranged.filter { it.visible } + unseen
}

/**
 * This layout merged with the [natural] rows the feed currently offers, for
 * editing: rows the listener has arranged keep their place and switch, and rows
 * that have appeared since are appended so they can be seen and moved.
 */
fun HomeLayout.editableSections(natural: List<HomeSectionPref>): List<HomeSectionPref> {
    if (sections.isEmpty()) return natural.distinctBy { it.key }
    val byKey = natural.associateBy { it.key }
    val saved = sections.distinctBy { it.key }.map { pref ->
        byKey[pref.key]?.copy(visible = pref.visible) ?: pref
    }
    val savedKeys = saved.mapTo(HashSet()) { it.key }
    return saved + natural.filter { it.key !in savedKeys }
}
