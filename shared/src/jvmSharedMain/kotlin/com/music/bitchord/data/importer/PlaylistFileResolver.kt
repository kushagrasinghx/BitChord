package com.music.bitchord.data.importer

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.data.spotify.SpotifyTrack
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

class ResolvedPlaylist(
    /** In the file's order. */
    val songs: List<Song>,
    val unmatched: List<ImportedTrack>,
)

/**
 * Turns a file's rows into songs. A row that names its video and its title is
 * taken as it stands, with no request made; one with only a video id is looked
 * up, and one with only words is searched for as a Spotify import is.
 */
object PlaylistFileResolver {

    private const val PARALLEL_REQUESTS = 4

    suspend fun resolve(
        tracks: List<ImportedTrack>,
        search: suspend (ImportedTrack) -> Song? = ::searchTrack,
        lookup: suspend (String) -> Song? = { YtMusicRepository.trackLinks(it).getOrNull() },
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): ResolvedPlaylist = coroutineScope {
        val gate = Semaphore(PARALLEL_REQUESTS)
        val completed = AtomicInteger(0)
        val results = tracks.map { track ->
            async {
                val id = track.videoId
                val song = when {
                    id != null && track.title.isNotBlank() -> track.asSong(id)
                    id != null -> gate.withPermit { lookup(id) }
                    else -> gate.withPermit { search(track) }
                }
                onProgress(completed.incrementAndGet(), tracks.size)
                track to song
            }
        }.awaitAll()
        ResolvedPlaylist(
            songs = results.mapNotNull { it.second }.distinctBy { it.videoId },
            unmatched = results.filter { it.second == null }.map { it.first },
        )
    }

    private suspend fun searchTrack(track: ImportedTrack): Song? = SpotifyImporter.matchTrack(
        SpotifyTrack(
            id = "",
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            imageUrl = null,
        ),
    )

    private fun ImportedTrack.asSong(id: String) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        durationText = durationMs.takeIf { it > 0 }?.let {
            "${it / 60_000}:${(it / 1000 % 60).toString().padStart(2, '0')}"
        },
        albumName = album,
    )
}
