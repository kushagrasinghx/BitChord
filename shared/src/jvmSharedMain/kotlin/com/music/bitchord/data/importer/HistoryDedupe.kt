package com.music.bitchord.data.importer

import com.music.bitchord.data.sources.TrackMatcher
import kotlin.math.abs

/**
 * Which export a listen came from. Higher priority wins when the same listen
 * was captured by several sources: Last.fm scrobbles what Spotify plays, so
 * importing both otherwise counts every play twice.
 */
enum class ImportSource(val priority: Int) {
    SPOTIFY_EXTENDED(5),
    SPOTIFY_OLD(4),
    LISTENBRAINZ(3),
    LASTFM(2),
    GENERIC(1),
    EXPORTIFY(0),
}

/**
 * One listen read from an export or API.
 *
 * [timestamp] is epoch seconds of the event the source records: Spotify's
 * `endTime`/`ts` is when the play ended, Last.fm's `uts` is when it started.
 * The window below absorbs that offset. [ms] is listened time; [durationSec]
 * is the track's length when the source knows it (used only to widen the
 * duplicate window and to resolve the track).
 */
data class ImportedPlay(
    val timestamp: Long,
    val title: String,
    val artist: String,
    val ms: Long,
    val source: ImportSource,
    val album: String? = null,
    val durationSec: Int? = null,
    val trackUri: String? = null,
    val recordingMbid: String? = null,
    /** A YouTube Music id when the importer resolved this play before aggregating. */
    val videoId: String? = null,
    /** Artwork for the resolved track, when known. */
    val art: String? = null,
)

data class DedupeResult(
    /** Plays to import, in timestamp order. */
    val kept: List<ImportedPlay>,
    /** Lower-priority listens dropped because a higher-priority source has them too. */
    val dropped: Int,
    /** Exportify rows dropped because the track is already in the history. */
    val exportifyOverlap: Int,
) {
    val totalDropped: Int get() = dropped + exportifyOverlap
}

/**
 * Cross-source duplicate handling, shared by the file importer and the tests
 * that pin its semantics.
 *
 * Rules:
 *  - Key: normalized title + normalized lead artist. Accented Latin folds to
 *    ASCII; a featured credit (`A feat. B`) is the lead artist `A`, matching
 *    how the matcher splits credits.
 *  - Window: `max(windowSec, longest play + 60 s)`, so a short scrobble and a
 *    full listen of the same long track still meet.
 *  - One-to-one: a higher-priority listen absorbs at most one lower-priority
 *    copy, so two genuine repeats on both sides survive as two.
 *  - Exportify is a playlist export, not listening history: a row whose track
 *    is already in the kept plays or in [existingKeys] is dropped unless
 *    [keepExportifyOverlap].
 */
object HistoryDedupe {

    private val WHITESPACE = Regex("\\s+")
    private val KEY_SEPARATOR = "\u0000"

    /** Stable grouping key: normalized title + normalized lead artist. */
    fun key(title: String, artist: String): String {
        val lead = TrackMatcher.primaryArtist(artist).trim().ifEmpty { artist }
        return normalizeKey(title) + KEY_SEPARATOR + normalizeKey(lead)
    }

    fun dedupe(
        plays: List<ImportedPlay>,
        existingKeys: Set<String> = emptySet(),
        windowSec: Long = 600,
        keepExportifyOverlap: Boolean = false,
    ): DedupeResult {
        val exportify = plays.filter { it.source == ImportSource.EXPORTIFY }
        val regular = plays.filter { it.source != ImportSource.EXPORTIFY }
        val kept = mutableListOf<ImportedPlay>()
        var dropped = 0

        if (windowSec <= 0) {
            kept += regular
        } else {
            for (group in regular.groupBy { key(it.title, it.artist) }.values) {
                if (group.size == 1) {
                    kept += group[0]
                    continue
                }
                val droppedFlags = BooleanArray(group.size)
                val matchedFlags = BooleanArray(group.size)
                // Lowest priority first: each low-priority copy looks for a
                // higher-priority listen to claim, and a claimed listen cannot
                // absorb a second one.
                val order = group.indices.sortedWith(
                    compareBy({ group[it].source.priority }, { group[it].timestamp }),
                )
                for (pi in order) {
                    if (droppedFlags[pi]) continue
                    val p = group[pi]
                    var best = -1
                    for (qi in group.indices) {
                        if (qi == pi || droppedFlags[qi] || matchedFlags[qi]) continue
                        val q = group[qi]
                        if (q.source.priority <= p.source.priority) continue
                        val span = maxOf(windowSec, maxOf(p.ms, q.ms) / 1000 + 60)
                        if (abs(q.timestamp - p.timestamp) <= span) {
                            best = qi
                            break
                        }
                    }
                    if (best >= 0) {
                        droppedFlags[pi] = true
                        matchedFlags[best] = true
                        dropped++
                    }
                }
                group.forEachIndexed { index, play ->
                    if (!droppedFlags[index]) kept += play
                }
            }
        }

        var exportifyOverlap = 0
        if (exportify.isNotEmpty()) {
            if (keepExportifyOverlap) {
                kept += exportify
            } else {
                val known = HashSet<String>(existingKeys)
                kept.forEach { known += key(it.title, it.artist) }
                for (play in exportify) {
                    val k = key(play.title, play.artist)
                    if (k in known) {
                        exportifyOverlap++
                    } else {
                        kept += play
                        known += k
                    }
                }
            }
        }

        return DedupeResult(
            kept = kept.sortedBy { it.timestamp },
            dropped = dropped,
            exportifyOverlap = exportifyOverlap,
        )
    }

    private fun normalizeKey(value: String): String = buildString(value.length) {
        TrackMatcher.foldLatin(TrackMatcher.normalize(value)).forEach { c ->
            append(if (c.isLetterOrDigit()) c else ' ')
        }
    }.replace(WHITESPACE, " ").trim()
}
