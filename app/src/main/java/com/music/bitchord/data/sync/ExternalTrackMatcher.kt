package com.music.bitchord.data.sync

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isMatchMissing
import com.music.bitchord.data.model.isMatchPending
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Result of asking YouTube Music for one external track. */
sealed interface ExternalMatchResult {
    data class Found(val song: Song) : ExternalMatchResult
    data object Missing : ExternalMatchResult
    data object Failed : ExternalMatchResult
}

/**
 * Shared matcher for external playlists (ListenBrainz, Last.fm, Spotify rows
 * copied into the library).
 *
 * Unlike a raw `search(title + artist)`, this asks [TrackMatcher.queries] for
 * the title/artist pair and then the title alone. The second query is what
 * recovers tracks YouTube files under a composer, film, or a different artist
 * credit without loosening the strict title/artist/duration check that keeps
 * covers and remixes out.
 */
object ExternalTrackMatcher {

    private const val TIMEOUT_MS = 8_000L

    suspend fun match(
        title: String,
        artist: String,
        album: String?,
        durationMs: Int?,
        existing: Song? = null,
    ): ExternalMatchResult {
        if (title.isBlank() || artist.isBlank()) return ExternalMatchResult.Missing
        val key = ExternalMatchCache.key(title, artist, album, durationMs?.toLong())
        // A resolved row already in the local playlist is stronger evidence
        // than an older negative cache entry from a search that failed.
        if (existing != null && !existing.isMatchMissing && !existing.isMatchPending) {
            cachePut(key, existing)
            return ExternalMatchResult.Found(existing)
        }
        ExternalMatchCache.get(key)?.let { entry ->
            return entry.song?.let { ExternalMatchResult.Found(it) } ?: ExternalMatchResult.Missing
        }

        val target = TrackMatcher.Target(
            title = title,
            artist = artist,
            durationSec = durationMs?.takeIf { it > 0 }?.div(1000),
            album = album,
        )
        var successfulQuery = false
        for (query in TrackMatcher.queries(target)) {
            val result = withTimeoutOrNull(TIMEOUT_MS) {
                YtMusicRepository.search(query, SearchFilter.SONGS)
            } ?: continue
            if (result.isFailure) continue
            successfulQuery = true
            val candidates = result.getOrNull()
                .orEmpty()
                .filterIsInstance<SearchResult.Track>()
                .map { it.song }
            val best = TrackMatcher.best(candidates, target) ?: continue
            cachePut(key, best)
            return ExternalMatchResult.Found(best)
        }
        return if (successfulQuery) {
            cachePut(key, null)
            ExternalMatchResult.Missing
        } else {
            ExternalMatchResult.Failed
        }
    }

    private suspend fun cachePut(key: String, song: Song?) {
        withContext(Dispatchers.IO) { ExternalMatchCache.put(key, song) }
    }
}
