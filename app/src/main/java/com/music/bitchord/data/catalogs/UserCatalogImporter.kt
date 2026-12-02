package com.music.bitchord.data.catalogs

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Turns a parsed [UserCatalog] into playable playlists.
 *
 * Entries resolve through [search] — one query per entry, four at a time —
 * with the same matcher the Spotify import trusts, so the closest recording
 * wins rather than the first row. An import is honest about what it could
 * not match: every failure names its item index, and when nothing at all
 * resolves the import fails instead of leaving an empty playlist behind. A
 * playlist entry becomes its own playlist under its own title; loose tracks
 * share one playlist named after the catalog.
 *
 * The search itself is the caller's to supply, which keeps the rules
 * unit-testable: tests hand over a fake shelf, the UI hands over Innertube.
 */
data class UserCatalogImportReport(
    val playlistNames: List<String>,
    /** What [import]'s savePlaylist returned, aligned with [playlistNames]. */
    val savedIds: List<String>,
    val resolved: Int,
    val failures: List<String>,
)

object UserCatalogImporter {

    suspend fun import(
        catalog: UserCatalog,
        /** Candidates from every source the listener has — YouTube Music plus their addons. */
        search: suspend (query: String, title: String, artist: String) -> List<Song>,
        /** Saves one playlist, returning its browse id for the Home shelf. */
        savePlaylist: (name: String, songs: List<Song>) -> String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): UserCatalogImportReport = coroutineScope {
        val entries = flatten(catalog)
        if (entries.isEmpty()) throw UserCatalogError("no tracks matched anything playable")

        val semaphore = Semaphore(4)
        val done = AtomicInteger(0)
        val resolved: List<Song?> = entries.map { entry ->
            async {
                semaphore.withPermit {
                    val candidates = runCatching { search(entry.query, entry.title, entry.artist) }.getOrDefault(emptyList())
                    val best = TrackMatcher.best(
                        candidates,
                        TrackMatcher.Target(
                            title = entry.title,
                            artist = entry.artist,
                            durationSec = entry.durationSec,
                            album = entry.album,
                        ),
                    ) ?: candidates.firstOrNull()
                    onProgress(done.incrementAndGet(), entries.size)
                    best
                }
            }
        }.awaitAll()

        assemble(catalog, entries, resolved, savePlaylist)
    }

    private data class Entry(
        val itemIndex: Int,
        val trackIndex: Int?,
        val title: String,
        val artist: String,
        val album: String?,
        val durationSec: Int?,
    ) {
        val query: String get() = "$title $artist".trim()
    }

    private fun flatten(catalog: UserCatalog): List<Entry> =
        catalog.items.flatMapIndexed { i, item ->
            if (item.isPlaylist) {
                item.tracks.mapIndexed { t, track ->
                    Entry(i, t, track.title, track.artist, track.album, track.durationMs?.div(1000)?.toInt())
                }
            } else {
                listOf(Entry(i, null, item.title, item.artist, item.album, item.durationMs?.div(1000)?.toInt()))
            }
        }

    private fun assemble(
        catalog: UserCatalog,
        entries: List<Entry>,
        resolved: List<Song?>,
        savePlaylist: (name: String, songs: List<Song>) -> String,
    ): UserCatalogImportReport {
        val byEntry = entries.zip(resolved)
        val failures = mutableListOf<String>()
        val playlistNames = mutableListOf<String>()
        val savedIds = mutableListOf<String>()
        var resolvedCount = 0

        catalog.items.forEachIndexed { i, item ->
            val hits = byEntry.filter { (entry, _) -> entry.itemIndex == i }
            if (item.isPlaylist) {
                val songs = hits.mapNotNull { (_, song) -> song }
                hits.forEach { (entry, song) ->
                    if (song == null) {
                        val track = item.tracks[entry.trackIndex ?: 0]
                        failures.add("item $i: track ${entry.trackIndex}: no match for '${track.title}' by '${track.artist}'")
                    }
                }
                if (songs.isNotEmpty()) {
                    savedIds.add(savePlaylist(item.title, songs))
                    playlistNames.add(item.title)
                    resolvedCount += songs.size
                } else {
                    failures.add("item $i: nothing in '${item.title}' matched anything playable")
                }
            } else {
                val song = hits.firstOrNull()?.second
                if (song == null) {
                    failures.add("item $i: no match for '${item.title}' by '${item.artist}'")
                }
            }
        }

        val loose = byEntry.filter { (entry, song) ->
            song != null && !catalog.items[entry.itemIndex].isPlaylist
        }.mapNotNull { (_, song) -> song }
        if (loose.isNotEmpty()) {
            val name = if (catalog.items.any { it.isPlaylist }) "${catalog.name} (tracks)" else catalog.name
            savedIds.add(savePlaylist(name, loose))
            playlistNames.add(name)
            resolvedCount += loose.size
        }

        if (resolvedCount == 0) throw UserCatalogError("no tracks matched anything playable")
        return UserCatalogImportReport(playlistNames, savedIds, resolvedCount, failures)
    }
}
