package com.music.bitchord.data.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ordered pins for the Playlists shelf. All edits run on the main thread. */
internal class PlaylistPins(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
) {
    private val current = MutableStateFlow<List<String>>(emptyList())
    val ids = current.asStateFlow()
    private var activeKey = keyFor(null)

    private fun keyFor(listener: String?) = "$KEY:${listener.orEmpty()}"

    // Older versions shared a single list across profiles. Leave it intact as
    // the initial value for each profile until that profile makes its own edit.
    private fun load(key: String) = (read(key) ?: read(KEY)).orEmpty()
        .split(',').filter { it.isNotBlank() }.distinct()

    fun select(listener: String?) {
        activeKey = keyFor(listener)
        current.value = load(activeKey)
    }

    private fun save(key: String, ids: List<String>) {
        write(key, ids.joinToString(","))
        if (key == activeKey) current.value = ids
    }

    /** A delete or unsave may finish after the listener has switched profiles. */
    fun remove(listener: String?, browseId: String) {
        val key = keyFor(listener)
        val pins = load(key)
        if (browseId in pins) save(key, pins - browseId)
    }

    enum class Result { PINNED, UNPINNED, FULL, INCOMPLETE, NOT_IN_LIBRARY }

    fun toggle(browseId: String, libraryIds: Set<String>, complete: Boolean): Result {
        val pins = current.value
        if (browseId in pins) {
            save(activeKey, pins - browseId)
            return Result.UNPINNED
        }
        if (browseId !in libraryIds) return Result.NOT_IN_LIBRARY

        // Reclaim stale slots on an explicit pin, never on a background refresh.
        val retained = if (complete) pins.filter { it in libraryIds } else pins
        if (retained.size >= LIMIT) {
            return if (retained.all { it in libraryIds }) Result.FULL else Result.INCOMPLETE
        }
        save(activeKey, retained + browseId)
        return Result.PINNED
    }

    companion object {
        const val LIMIT = 5
        private const val KEY = "pinned_playlists"
    }
}
