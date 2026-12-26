package com.music.bitchord.data.stats

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import java.util.Locale
import kotlin.math.ln1p

private const val SPEED_DIAL_LIMIT = 27
private const val FREQUENCY_WEIGHT = 0.35
private const val RECENCY_WEIGHT = 0.65

internal enum class SpeedDialKind(val limit: Int) {
    SONG(16),
    ALBUM(5),
    PLAYLIST(4),
    ARTIST(2),
}

internal data class SpeedDialCandidate(
    val key: String,
    val kind: SpeedDialKind,
    val item: ShelfItem,
    val lifetimeMs: Long,
    val lifetimePlays: Int,
    val recentMs: Long,
    val recentPlays: Int,
)

object SpeedDialCurator {
    fun curate(lifetime: ReplaySummary, recent: ReplaySummary): HomeShelf? {
        val recentSongs = recent.songs.associateBy { it.song.videoId }
        val recentAlbums = recent.albums.associateBy { it.browseId }
        val recentPlaylists = recent.playlists.associateBy { it.browseId }
        val recentArtists = recent.artists.associateBy { it.browseId }

        val candidates = buildList {
            lifetime.songs.forEach { ranked ->
                val song = ranked.song
                val fresh = recentSongs[song.videoId]
                add(
                    SpeedDialCandidate(
                        key = "song:${song.videoId}",
                        kind = SpeedDialKind.SONG,
                        item = ShelfItem(song.title, song.artist, song.thumbnailUrl, song.videoId, null),
                        lifetimeMs = ranked.ms,
                        lifetimePlays = ranked.plays,
                        recentMs = fresh?.ms ?: 0L,
                        recentPlays = fresh?.plays ?: 0,
                    ),
                )
            }
            lifetime.albums.forEach { ranked ->
                val id = ranked.browseId ?: return@forEach
                val fresh = recentAlbums[id]
                add(ranked.toCandidate("album:$id", SpeedDialKind.ALBUM, fresh))
            }
            lifetime.playlists.forEach { ranked ->
                val id = ranked.browseId ?: return@forEach
                val fresh = recentPlaylists[id]
                add(ranked.toCandidate("playlist:$id", SpeedDialKind.PLAYLIST, fresh))
            }
            lifetime.artists.forEach { ranked ->
                val id = ranked.browseId ?: return@forEach
                val fresh = recentArtists[id]
                add(ranked.toCandidate("artist:$id", SpeedDialKind.ARTIST, fresh))
            }
        }
        val items = curateCandidates(candidates)
        return items.takeIf { it.isNotEmpty() }?.let {
            HomeShelf(title = "Speed dial", items = it)
        }
    }

    private fun RankedEntry.toCandidate(
        key: String,
        kind: SpeedDialKind,
        recent: RankedEntry?,
    ) = SpeedDialCandidate(
        key = key,
        kind = kind,
        item = ShelfItem(title, subtitle.orEmpty(), artworkUrl, null, browseId),
        lifetimeMs = ms,
        lifetimePlays = plays,
        recentMs = recent?.ms ?: 0L,
        recentPlays = recent?.plays ?: 0,
    )

    internal fun curateCandidates(
        candidates: List<SpeedDialCandidate>,
        limit: Int = SPEED_DIAL_LIMIT,
    ): List<ShelfItem> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()

        val unique = candidates.distinctBy { it.key }
        val maxLifetime = unique.maxOfOrNull { activity(it.lifetimeMs, it.lifetimePlays) } ?: 0.0
        val maxRecent = unique.maxOfOrNull { activity(it.recentMs, it.recentPlays) } ?: 0.0
        val hasRecentListening = maxRecent > 0.0
        val ranked = unique.map { candidate ->
            val frequency = normalized(activity(candidate.lifetimeMs, candidate.lifetimePlays), maxLifetime)
            val recency = normalized(activity(candidate.recentMs, candidate.recentPlays), maxRecent)
            val score = if (hasRecentListening) {
                frequency * FREQUENCY_WEIGHT + recency * RECENCY_WEIGHT
            } else {
                frequency
            }
            candidate to score
        }.sortedWith(
            compareByDescending<Pair<SpeedDialCandidate, Double>> { it.second }
                .thenBy { it.first.item.title.lowercase(Locale.ROOT) }
                .thenBy { it.first.key },
        )

        val selected = ArrayList<Pair<SpeedDialCandidate, Double>>(limit)
        val selectedKeys = HashSet<String>()
        val kindCounts = mutableMapOf<SpeedDialKind, Int>()
        ranked.forEach { rankedCandidate ->
            if (selected.size >= limit) return@forEach
            val candidate = rankedCandidate.first
            if ((kindCounts[candidate.kind] ?: 0) >= candidate.kind.limit) return@forEach
            selected += rankedCandidate
            selectedKeys += candidate.key
            kindCounts[candidate.kind] = (kindCounts[candidate.kind] ?: 0) + 1
        }
        if (selected.size < limit) {
            ranked.filter { it.first.key !in selectedKeys }
                .take(limit - selected.size)
                .forEach { selected += it }
        }
        return selected.sortedWith(
            compareByDescending<Pair<SpeedDialCandidate, Double>> { it.second }
                .thenBy { it.first.item.title.lowercase(Locale.ROOT) }
                .thenBy { it.first.key },
        ).map { it.first.item }
    }

    private fun activity(ms: Long, plays: Int): Double =
        ln1p(plays.coerceAtLeast(0).toDouble()) + 0.25 * ln1p(ms.coerceAtLeast(0L) / 60_000.0)

    private fun normalized(value: Double, max: Double): Double =
        if (max > 0.0) value / max else 0.0
}
