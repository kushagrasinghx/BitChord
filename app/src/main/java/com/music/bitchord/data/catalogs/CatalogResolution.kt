package com.music.bitchord.data.catalogs

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.AddonSource
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Resolves a catalog entry to something playable, across everything the
 * listener has: YouTube Music plus every enabled addon, pooled and ranked
 * by the track matcher. Addon-only recordings match here even though
 * YouTube Music never heard of them; the winning Song keeps its source
 * and streams through it at play time.
 */
object CatalogResolution {

    /** Longest one addon may take answering a single lookup. */
    const val ADDON_TIMEOUT_MS = 12_000L

    suspend fun candidates(query: String, title: String, artist: String): List<Song> = coroutineScope {
        val ytm = async {
            YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
                ?.filterIsInstance<SearchResult.Track>()
                ?.map { it.song }
                .orEmpty()
        }
        val addons = SourceRegistry.active().filterIsInstance<AddonSource>().map { addon ->
            async {
                withTimeoutOrNull(ADDON_TIMEOUT_MS) {
                    addon.search(
                        query,
                        limit = 10,
                        waitForAll = false,
                        request = null,
                        target = TrackMatcher.Target(title = title, artist = artist),
                    )
                }.orEmpty()
            }
        }
        (listOf(ytm) + addons).awaitAll().flatten()
    }

    suspend fun best(title: String, artist: String): Song? {
        val found = candidates("$title $artist".trim(), title, artist)
        if (found.isEmpty()) return null
        return TrackMatcher.best(found, TrackMatcher.Target(title = title, artist = artist))
            ?: found.firstOrNull()
    }
}
