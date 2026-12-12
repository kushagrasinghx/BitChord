package com.music.bitchord.data

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import kotlin.random.Random

/**
 * Songs to round out a playlist YouTube offered nothing for — the app's own
 * playlists, and the user's YouTube playlists whose page carried no
 * suggestion shelf.
 *
 * Built from YouTube Music's radio for a few of the playlist's own tracks: the
 * most recently added one, which says most about where the playlist is going,
 * and a couple from elsewhere in it so a long playlist isn't summed up by its
 * last song. The stations are interleaved so no single seed takes the list,
 * and anything already in the playlist is left out.
 */
object PlaylistSuggestions {

    /** How many suggestions a page shows. */
    const val MAX = 10

    /** How many of the playlist's tracks seed a station. */
    private const val SEEDS = 3

    private const val YOUTUBE_ID_LENGTH = 11

    suspend fun pick(
        playlist: List<Song>,
        random: Random = Random.Default,
        radio: suspend (videoId: String) -> List<Song>?,
    ): List<Song> {
        val seeds = seeds(playlist, random)
        if (seeds.isEmpty()) return emptyList()
        val stations = coroutineScope {
            seeds.map { seed -> async { radio(seed.videoId).orEmpty() } }.awaitAll()
        }
        return merge(stations, playlist)
    }

    /**
     * The newest playable track, then others picked at random. Only tracks
     * YouTube can start a station from: a file on the device or a source
     * module's track has an id `next` has never heard of.
     */
    fun seeds(playlist: List<Song>, random: Random = Random.Default): List<Song> {
        val playable = playlist
            .filter { it.localUri == null && !it.isPodcast && it.videoId.length == YOUTUBE_ID_LENGTH }
            .distinctBy { it.videoId }
        if (playable.isEmpty()) return emptyList()
        val newest = playable.last()
        return listOf(newest) + playable.dropLast(1).shuffled(random).take(SEEDS - 1)
    }

    /**
     * The stations taken in turn, a track from each, skipping anything the
     * playlist holds already — by id, and by title and artist, since the same
     * recording is often filed under a second id — and anything that isn't a
     * song to add: a music video or a podcast episode.
     */
    fun merge(stations: List<List<Song>>, playlist: List<Song>): List<Song> {
        val ids = playlist.mapTo(HashSet()) { it.videoId }
        val names = playlist.mapTo(HashSet()) { nameOf(it) }
        val out = ArrayList<Song>(MAX)
        val longest = stations.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (station in stations) {
                val song = station.getOrNull(i) ?: continue
                if (song.isVideo || song.isPodcast) continue
                if (!ids.add(song.videoId) || !names.add(nameOf(song))) continue
                out += song
                if (out.size == MAX) return out
            }
        }
        return out
    }

    /** "Beautiful (feat. Colby O'Donis)" by "Akon, Kardinal" → "beautiful|akon". */
    private fun nameOf(song: Song): String {
        val title = song.title.lowercase(Locale.ROOT).substringBefore(" (").substringBefore(" [").trim()
        val artist = song.artist.lowercase(Locale.ROOT)
            .split(",", " & ", " x ", " feat", " ft.").first().trim()
        return "$title|$artist"
    }
}
