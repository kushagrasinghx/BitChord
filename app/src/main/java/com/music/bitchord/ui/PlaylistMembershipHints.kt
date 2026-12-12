package com.music.bitchord.ui

/** Picker hints for the current listener. Null suppresses an older open-page match. */
internal class PlaylistMembershipHints {
    private val edits = mutableMapOf<String, MutableMap<String, Boolean?>>()
    var session = 0L
        private set
    var revision = 0L
        private set

    fun reset() {
        session++
        revision++
        edits.clear()
    }

    fun record(playlistId: String, videoIds: Iterable<String>, present: Boolean?) {
        revision++
        for (videoId in videoIds) edits.getOrPut(videoId) { mutableMapOf() }[playlistId] = present
    }

    fun seed(videoId: String, openMatches: Set<String>): Map<String, Boolean> = buildMap {
        openMatches.forEach { put(it, true) }
        edits[videoId]?.forEach { (playlistId, present) ->
            if (present == null) remove(playlistId) else put(playlistId, present)
        }
    }

    fun acceptLookup(startedAt: Long, answers: Map<String, Boolean>): Map<String, Boolean> =
        if (revision == startedAt) answers else emptyMap()
}

internal fun needsPlaylistMembershipFallback(visible: Boolean, bulkComplete: Boolean, confirmed: Boolean?): Boolean =
    visible && bulkComplete && confirmed == null

/** A second tap undoes a draft. No tap can start a draft without a visible baseline. */
internal fun togglePlaylistMembershipDraft(confirmed: Boolean?, draft: Boolean?): Boolean? =
    if (draft == null) confirmed?.not() else null
