package com.music.bitchord.data.stats

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.importer.HistoryDedupe
import com.music.bitchord.data.importer.HistoryParsers
import com.music.bitchord.data.importer.ImportedPlay
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/**
 * Imports listening history picked from Storage Access Framework documents
 * (Spotify account exports, Last.fm exporter JSON, generic CSV/JSON).
 *
 * History already imported is remembered by a fingerprint of
 * source/timestamp/title/artist/ms, so importing the same file twice adds
 * nothing. Matches to YouTube Music are looked up strictly and attached to the
 * monthly buckets when found; a play without a match still counts in stats
 * under a synthetic id, like other imported history.
 */
object HistoryImporter {

    const val PROGRESS_TOTAL = "total"
    const val PROGRESS_DONE = "done"

    data class Summary(
        val plays: Int,
        val months: Int,
        val skipped: Int,
        val unmatched: Int,
    )

    private const val PREFS = "bitchord_history_import"
    private const val KEY_PLAYS = "plays"
    private const val MATCH_CONCURRENCY = 4
    private const val MATCH_TIMEOUT_MS = 8_000L

    suspend fun import(
        context: Context,
        uris: List<Uri>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Summary = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parsed = mutableListOf<ImportedPlay>()
        for (uri in uris) {
            val name = queryName(context, uri) ?: uri.toString()
            val text = runCatching {
                resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull() ?: continue
            parsed += HistoryParsers.parse(name, text)
        }
        importPlays(context, parsed, onProgress)
    }

    /**
     * Merges already-read plays (from files or a Last.fm/ListenBrainz API sync)
     * into the local stats. Fingerprints make a repeated sync add nothing.
     */
    suspend fun importPlays(
        context: Context,
        parsed: List<ImportedPlay>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Summary = withContext(Dispatchers.IO) {
        if (parsed.isEmpty()) return@withContext Summary(0, 0, 0, 0)

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getStringSet(KEY_PLAYS, emptySet()).orEmpty()
        val fresh = parsed.filter { fingerprint(it) !in seen }
        if (fresh.isEmpty()) return@withContext Summary(0, 0, parsed.size, 0)

        val existingKeys = ListeningStats.exportAll()
            .flatMap { bucket -> bucket.tracks.map { HistoryDedupe.key(it.title, it.artist) } }
            .toSet()
        val deduped = HistoryDedupe.dedupe(fresh, existingKeys)
        val kept = deduped.kept
        val unique = kept.distinctBy { trackKey(it) }
        val resolved = java.util.concurrent.ConcurrentHashMap<String, ImportedTrackMeta>()
        val counter = AtomicInteger(0)
        coroutineScope {
            val gate = Semaphore(MATCH_CONCURRENCY)
            unique.map { play ->
                async {
                    gate.withPermit {
                        val match = resolve(play)
                        if (match != null) resolved[trackKey(play)] = match
                        onProgress(counter.incrementAndGet(), unique.size)
                    }
                }
            }.awaitAll()
        }
        val buckets = HistoryAggregator.aggregate(kept, ZoneId.systemDefault()) { play ->
            resolved[trackKey(play)]
        }
        val months = ListeningStats.mergeAll(buckets)
        val addedFingerprints = kept.map { fingerprint(it) }.toSet()
        if (addedFingerprints.isNotEmpty()) {
            prefs.edit().putStringSet(KEY_PLAYS, seen + addedFingerprints).apply()
        }
        Summary(
            plays = kept.size,
            months = months,
            skipped = parsed.size - fresh.size + deduped.totalDropped,
            unmatched = kept.count { !resolved.containsKey(trackKey(it)) },
        )
    }

    private suspend fun resolve(play: ImportedPlay): ImportedTrackMeta? {
        val query = listOf(play.title, play.artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val candidates = withTimeoutOrNull(MATCH_TIMEOUT_MS) {
            YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
        }.orEmpty()
            .filterIsInstance<SearchResult.Track>()
            .map { it.song }
        if (candidates.isEmpty()) return null
        val best = TrackMatcher.best(
            candidates,
            TrackMatcher.Target(
                title = play.title,
                artist = play.artist,
                durationSec = play.durationSec ?: play.ms.takeIf { it > 0 }?.div(1000)?.toInt(),
                album = play.album,
            ),
        ) ?: return null
        return ImportedTrackMeta(
            videoId = best.videoId,
            title = best.title,
            artist = best.artist,
            album = best.albumName ?: play.album,
            art = best.thumbnailUrl,
        )
    }

    private fun trackKey(play: ImportedPlay): String =
        (play.title.trim().lowercase() + "\u0000" + play.artist.trim().lowercase())

    private fun fingerprint(play: ImportedPlay): String {
        val raw = "${play.source}|${play.timestamp}|${play.title.lowercase()}|${play.artist.lowercase()}|${play.ms}"
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun queryName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}
