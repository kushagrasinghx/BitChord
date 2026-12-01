package com.music.bitchord.playback

import android.os.Bundle
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.security.CollectionLocks
import com.music.bitchord.playback.voice.VoiceSearchRequest
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns a spoken request from Gemini, Google Assistant, a headset or Android
 * Auto into something the player can start without a screen.
 *
 * The structured part of the request decides the shape of the answer:
 *
 *  - **Album / playlist** — resolve the collection page and return its tracks
 *    *in order*, so "play After Hours" plays the album rather than the one
 *    search hit that happens to be called that.
 *  - **Artist** — the artist's page, whose rows are their top tracks, which is
 *    the closest thing to the radio continuation the assistant expects.
 *  - **Song / free-form** — the catalogue results themselves, beginning with
 *    the best match, which the queue planner already continues with AutoPlay.
 *
 * A locked collection is never opened here. It is reported as unresolved, so
 * the caller falls back to an ordinary track search instead of either playing
 * the locked collection or crashing in the background with no UI to ask for
 * the PIN.
 */
object VoicePlayback {

    /** An ordered queue and the name of what produced it. */
    data class Resolved(val songs: List<Song>, val label: String)

    /** Reads the legacy search extras a Media3 `MediaItem` carries. */
    fun request(extras: Bundle?, query: String?): VoiceSearchRequest =
        VoiceSearchRequest.from(extras.stringMap(), query)

    /**
     * Resolves [request] against the active catalogue.
     *
     * Null when nothing was asked for, nothing matched, or the matching
     * collection is locked. Never throws: this runs in a background service
     * with no activity to show an error in.
     */
    suspend fun resolve(request: VoiceSearchRequest): Resolved? {
        val query = request.searchQuery
        if (query.isEmpty()) return null

        val rows = searchRows(query)
        val browse = request.pickBrowse(rows)
        if (browse != null) {
            if (CollectionLocks.isGated(browse.browseId)) return null
            val songs = browseSongs(browse.browseId)
            if (songs.isNotEmpty()) return Resolved(songs, browse.title)
        }

        val songs = rows.mapNotNull {
            when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> null
            }
        }.distinctBy { it.videoId }
        return if (songs.isEmpty()) null else Resolved(songs, query)
    }

    private suspend fun searchRows(query: String): List<SearchResult> = runCatching {
        withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            YtMusicRepository.search(query, SearchFilter.ALL).getOrNull()
        } ?: emptyList()
    }.getOrDefault(emptyList())

    private suspend fun browseSongs(browseId: String): List<Song> = runCatching {
        withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            // A playlist is browsed under its `VL` page id; albums and artists
            // are already addressed by the id the search returned.
            YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                ?: if (browseId.startsWith("VL")) null
                else YtMusicRepository.browseSongs("VL$browseId").getOrNull()?.songs
        } ?: emptyList()
    }.getOrDefault(emptyList())

    /** Enough for one catalogue round trip, short enough not to stall a car. */
    private const val SEARCH_TIMEOUT_MS = 4_000L
}

/** The string extras of a legacy search bundle, read without assuming a type. */
private fun Bundle?.stringMap(): Map<String, String?> {
    if (this == null) return emptyMap()
    return keySet().associateWith { key -> runCatching { getString(key) }.getOrNull() }
}
