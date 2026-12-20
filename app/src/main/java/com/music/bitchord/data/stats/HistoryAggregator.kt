package com.music.bitchord.data.stats

import com.music.bitchord.data.importer.ImportSource
import com.music.bitchord.data.importer.ImportedPlay
import com.music.bitchord.data.sources.TrackMatcher
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The YouTube Music row an imported play resolved to, when it did. */
data class ImportedTrackMeta(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String?,
    val art: String?,
)

/**
 * Turns imported plays into monthly [StoredBucket]s.
 *
 * Spotify records the time a play *ended*, so its start is that minus the
 * listened time; Last.fm and generic exports record the start. Bucketing is in
 * the device's zone, like live stats.
 */
object HistoryAggregator {

    fun aggregate(
        plays: List<ImportedPlay>,
        zone: ZoneId,
        defaultMs: Long = 210_000L,
        resolve: (ImportedPlay) -> ImportedTrackMeta? = { null },
    ): List<StoredBucket> {
        if (plays.isEmpty()) return emptyList()
        val buckets = linkedMapOf<YearMonth, MutableBucket>()
        for (play in plays) {
            val ms = play.ms.takeIf { it > 0 }
                ?: play.durationSec?.takeIf { it > 0 }?.toLong()?.times(1000L)
                ?: defaultMs
            val startSeconds = if (play.source == ImportSource.SPOTIFY_EXTENDED || play.source == ImportSource.SPOTIFY_OLD) {
                play.timestamp - ms / 1000L
            } else {
                play.timestamp
            }
            val local = Instant.ofEpochSecond(startSeconds).atZone(zone)
            val month = YearMonth.from(local)
            val bucket = buckets.getOrPut(month) { MutableBucket(month) }
            bucket.add(play, local.toLocalDate(), local.hour, ms, resolve(play))
        }
        return buckets.values.map { it.toStored() }
    }

    private class MutableBucket(val month: YearMonth) {
        val tracks = linkedMapOf<String, TrackEntry>()
        val artists = linkedMapOf<String, NameEntry>()
        val albums = linkedMapOf<String, NameEntry>()
        val hours = LongArray(24)
        val days = sortedMapOf<Int, Long>()
        val trackDays = linkedMapOf<String, DayStats>()
        val artistDays = linkedMapOf<String, DayStats>()
        val albumDays = linkedMapOf<String, DayStats>()

        fun add(play: ImportedPlay, date: LocalDate, hour: Int, ms: Long, meta: ImportedTrackMeta?) {
            val artist = TrackMatcher.primaryArtist(play.artist).ifBlank { play.artist }
            val title = play.title
            val album = meta?.album ?: play.album
            val id = meta?.videoId ?: play.videoId ?: syntheticId(artist, title)
            val dayKey = date.toString()

            val track = tracks.getOrPut(id) {
                TrackEntry(
                    id = id,
                    title = meta?.title ?: title,
                    artist = meta?.artist ?: artist,
                    album = album,
                    art = meta?.art,
                )
            }
            track.ms += ms
            track.plays += 1
            track.last = maxOf(track.last, play.timestamp * 1000L)
            if (track.album == null) track.album = album
            if (track.art == null) track.art = meta?.art
            dayStat(track.days, dayKey).also { it.ms += ms; it.plays += 1 }

            val artistKey = artist.lowercase()
            val artistEntry = artists.getOrPut(artistKey) { NameEntry(name = artist, key = artistKey) }
            artistEntry.ms += ms
            artistEntry.plays += 1
            dayStat(artistEntry.days, dayKey).also { it.ms += ms; it.plays += 1 }

            if (!album.isNullOrBlank()) {
                val albumKey = album.lowercase() + "\u0000" + artistKey
                val albumEntry = albums.getOrPut(albumKey) {
                    NameEntry(name = album, sub = artist, key = albumKey)
                }
                albumEntry.ms += ms
                albumEntry.plays += 1
                dayStat(albumEntry.days, dayKey).also { it.ms += ms; it.plays += 1 }
                dayStat(albumDays, dayKey).also { it.ms += ms; it.plays += 1 }
            }

            hours[hour] += ms
            days[date.dayOfMonth] = (days[date.dayOfMonth] ?: 0L) + ms
            dayStat(trackDays, dayKey).also { it.ms += ms; it.plays += 1 }
            dayStat(artistDays, dayKey).also { it.ms += ms; it.plays += 1 }
        }

        fun toStored(): StoredBucket = StoredBucket(
            month = month.toString(),
            tracks = tracks.values.sortedByDescending { it.ms },
            artists = artists.values.sortedByDescending { it.ms },
            albums = albums.values.sortedByDescending { it.ms },
            hours = hours.toList(),
            days = days,
            trackDays = trackDays.ifEmpty { null },
            artistDays = artistDays.ifEmpty { null },
            albumDays = albumDays.ifEmpty { null },
        )
    }

    private fun dayStat(map: MutableMap<String, DayStats>, key: String): DayStats =
        map.getOrPut(key) { DayStats() }

    private fun syntheticId(artist: String, title: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((artist.lowercase() + "|" + title.lowercase()).toByteArray())
        return "import:" + digest.joinToString("") { "%02x".format(it) }.take(12)
    }
}
