package com.music.bitchord.data.sync

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.EXTERNAL_MISSING_PREFIX
import com.music.bitchord.data.model.LISTENBRAINZ_MISSING_PREFIX
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SPOTIFY_MISSING_PREFIX
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.spotify.LocalPlaylistStore
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.listenbrainz.LbLovedRecording
import com.music.bitchord.data.listenbrainz.LbPlaylistTrack
import com.music.bitchord.data.listenbrainz.ListenBrainzPlaylistClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ExternalSyncState(
    val running: Boolean = false,
    val source: String? = null,
    val syncedAt: Long = 0L,
)

/**
 * Copies playlists from connected accounts into the local playlist store so
 * they show on the Library page's On Device shelf.
 *
 * Sources:
 *  - Spotify: every library playlist plus Liked Songs (needs a live web token);
 *    imported with the same track search the Spotify screen uses.
 *  - ListenBrainz: the user's own playlists and loved recordings (needs token).
 *  - Last.fm: loved tracks (needs API key + user name; Last.fm has no
 *    playlists any more, only loves).
 *
 * Rows are matched to YouTube Music here; a row with no match is kept as an
 * unavailable entry with the source's missing prefix, so it still shows in the
 * playlist and cannot be played by accident. Matching is bounded by
 * [MATCH_CONCURRENCY] and per-source item caps to keep a sync from turning
 * into thousands of searches.
 */
object ExternalLibrarySync {
    const val SOURCE_SPOTIFY = "spotify"
    const val SOURCE_LISTENBRAINZ = "listenbrainz"
    const val SOURCE_LASTFM = "lastfm"

    private const val SOURCE_LISTENBRAINZ_LOVED = "loved"
    private const val MATCH_CONCURRENCY = 4
    private const val MATCH_TIMEOUT_MS = 8_000L
    private const val MAX_SPOTIFY_PLAYLISTS = 25
    private const val MAX_TRACKS_PER_PLAYLIST = 200
    private const val MAX_LB_PLAYLISTS = 25
    private const val MAX_LOVED = 500
    private const val COOLDOWN_MS = 30 * 60 * 1000L

    private val mutex = Mutex()
    @Volatile private var lastRunAt = 0L
    private val matchCache = HashMap<String, Song?>()

    private val _state = MutableStateFlow(ExternalSyncState())
    val state: StateFlow<ExternalSyncState> = _state.asStateFlow()

    private val listenBrainz = ListenBrainzPlaylistClient()

    /** Syncs every source that has credentials. Coalesces concurrent calls. */
    suspend fun syncAll(force: Boolean = false) = mutex.withLock {
        if (!force && lastRunAt != 0L && System.currentTimeMillis() - lastRunAt < COOLDOWN_MS) return@withLock
        _state.value = ExternalSyncState(running = true)
        runCatching { syncSpotify() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        runCatching { syncListenBrainz() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        runCatching { syncLastFm() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        lastRunAt = System.currentTimeMillis()
        _state.value = ExternalSyncState(running = false, syncedAt = lastRunAt)
    }

    // ── Spotify ─────────────────────────────────────────────────────────────

    private suspend fun syncSpotify() {
        if (SpotifyLibrary.auth == null) return
        val playlists = runCatching { SpotifyLibrary.playlists() }.getOrNull().orEmpty()
        if (playlists.isEmpty()) return
        val limited = playlists.take(MAX_SPOTIFY_PLAYLISTS)
        var complete = true
        val keep = mutableSetOf<String>()
        for (playlist in limited) {
            if (playlist.id == SpotifyLibrary.LIKED_ID) _state.value = _state.value.copy(source = SOURCE_SPOTIFY)
            val tracks = runCatching { SpotifyLibrary.tracks(playlist.id) }.getOrNull() ?: run {
                complete = false
                continue
            }
            val resolved = matchParallel(tracks.take(MAX_TRACKS_PER_PLAYLIST)) { track ->
                val match = SpotifyImporter.matchTrack(track)
                match ?: Song(
                    videoId = SPOTIFY_MISSING_PREFIX + track.id,
                    title = track.title,
                    artist = track.artist,
                    thumbnailUrl = track.imageUrl,
                    durationText = track.durationMs.takeIf { it > 0 }?.let { ms ->
                        "%d:%02d".format(ms / 60000, ms / 1000 % 60)
                    },
                    albumName = track.album,
                )
            }
            keep += playlist.id
            val title = if (playlist.id == SpotifyLibrary.LIKED_ID) "Liked Songs" else playlist.name
            LocalPlaylistStore.upsertSynced(SOURCE_SPOTIFY, playlist.id, title, resolved)
        }
        if (complete) LocalPlaylistStore.pruneSynced(SOURCE_SPOTIFY, keep)
    }

    // ── ListenBrainz ────────────────────────────────────────────────────────

    private suspend fun syncListenBrainz() {
        val token = AppSettings.listenBrainzToken.value
        if (token.isBlank()) return
        _state.value = _state.value.copy(source = SOURCE_LISTENBRAINZ)
        val user = listenBrainz.validateToken(token).getOrNull() ?: return
        var complete = true
        val keep = mutableSetOf<String>()

        val page = listenBrainz.playlists(
            user,
            token,
            com.music.bitchord.data.listenbrainz.LbPlaylistKind.USER,
            count = MAX_LB_PLAYLISTS,
        ).getOrNull()
        if (page == null) complete = false
        val own = page?.playlists?.filter { it.isUserCreated }.orEmpty().take(MAX_LB_PLAYLISTS)
        for (summary in own) {
            val detail = listenBrainz.playlist(summary.mbid, token).getOrNull() ?: run {
                complete = false
                continue
            }
            val resolved = matchParallel(detail.tracks.take(MAX_TRACKS_PER_PLAYLIST)) { track ->
                matchListenBrainzTrack(track)
            }
            keep += summary.mbid
            LocalPlaylistStore.upsertSynced(SOURCE_LISTENBRAINZ, summary.mbid, summary.title.ifBlank { "Untitled playlist" }, resolved)
        }

        val loved = lovedRecordings(user, token)
        if (loved == null) complete = false
        if (loved != null) {
            keep += SOURCE_LISTENBRAINZ_LOVED
            LocalPlaylistStore.upsertSynced(
                SOURCE_LISTENBRAINZ,
                SOURCE_LISTENBRAINZ_LOVED,
                "Loved recordings",
                loved,
            )
        }
        // Prune only after a complete listing: a capped page must not delete
        // playlists that merely fell past the cap.
        if (complete && page != null && page.playlists.size >= page.total) {
            LocalPlaylistStore.pruneSynced(SOURCE_LISTENBRAINZ, keep)
        }
    }

    private suspend fun lovedRecordings(user: String, token: String): List<Song>? {
        val all = mutableListOf<LbLovedRecording>()
        var offset = 0
        while (all.size < MAX_LOVED) {
            val page = listenBrainz.lovedRecordings(user, token, offset = offset, count = 100)
                .getOrNull() ?: return null
            all += page.recordings
            offset += page.recordings.size
            if (page.recordings.isEmpty() || offset >= page.total) break
        }
        return matchParallel(all.take(MAX_LOVED)) { recording ->
            matchMeta(recording.title, recording.artist, recording.album, null, recording.lovedAt)
                ?: makeMissing(LISTENBRAINZ_MISSING_PREFIX, recording.recordingMbid, recording.title, recording.artist, recording.album, recording.artUrl)
        }
    }

    private suspend fun matchListenBrainzTrack(track: LbPlaylistTrack): Song =
        matchMeta(track.title, track.artist, track.album, track.durationMs, null)
            ?: makeMissing(
                LISTENBRAINZ_MISSING_PREFIX,
                track.recordingMbid,
                track.title,
                track.artist,
                track.album,
                track.caaReleaseMbid?.let { com.music.bitchord.data.listenbrainz.ListenBrainzJspf.coverArtUrl(it) },
            )

    // ── Last.fm ─────────────────────────────────────────────────────────────

    private suspend fun syncLastFm() {
        val apiKey = LastFM.currentConfig().apiKey
        val user = AppSettings.lastfmUsername.value
        if (apiKey.isBlank() || user.isBlank()) return
        _state.value = _state.value.copy(source = SOURCE_LASTFM)
        val tracks = mutableListOf<LastFM.LovedTrack>()
        var page = 1
        while (tracks.size < MAX_LOVED) {
            val batch = runCatching { LastFM.lovedTracks(apiKey = apiKey, user = user, page = page) }.getOrNull() ?: return
            tracks += batch
            if (batch.isEmpty()) break
            page++
        }
        val resolved = matchParallel(tracks.take(MAX_LOVED)) { track ->
            matchMeta(track.title, track.artist, track.album, null, null)
                ?: makeMissing(
                    EXTERNAL_MISSING_PREFIX,
                    track.mbid ?: track.title + "-" + track.artist,
                    track.title,
                    track.artist,
                    track.album,
                    track.imageUrl,
                )
        }
        LocalPlaylistStore.upsertSynced(SOURCE_LASTFM, "loved", "Loved tracks", resolved)
        LocalPlaylistStore.pruneSynced(SOURCE_LASTFM, setOf("loved"))
    }

    // ── Matching ────────────────────────────────────────────────────────────

    private suspend fun <T> matchParallel(items: List<T>, resolve: suspend (T) -> Song): List<Song> =
        coroutineScope {
            val gate = Semaphore(MATCH_CONCURRENCY)
            items.map { item ->
                async { gate.withPermit { resolve(item) } }
            }.awaitAll()
        }

    private suspend fun matchMeta(
        title: String,
        artist: String,
        album: String?,
        durationMs: Int?,
        lovedAt: Long?,
    ): Song? {
        if (title.isBlank() || artist.isBlank()) return null
        val key = "$title\u0000$artist\u0000${album.orEmpty()}\u0000${durationMs.orZero()}"
        synchronized(matchCache) { if (matchCache.containsKey(key)) return matchCache[key] }
        val query = "$title $artist"
        val candidates = withTimeoutOrNull(MATCH_TIMEOUT_MS) {
            YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
        }.orEmpty()
            .filterIsInstance<SearchResult.Track>()
            .map { it.song }
        val best = TrackMatcher.best(
            candidates,
            TrackMatcher.Target(
                title = title,
                artist = artist,
                durationSec = durationMs?.takeIf { it > 0 }?.div(1000),
                album = album,
            ),
        )
        synchronized(matchCache) { matchCache[key] = best }
        return best
    }

    private fun makeMissing(
        prefix: String,
        remoteId: String?,
        title: String,
        artist: String,
        album: String?,
        art: String?,
    ): Song = Song(
        videoId = prefix + (remoteId ?: (title + "|" + artist).hashCode().toString()),
        title = title,
        artist = artist,
        thumbnailUrl = art,
        albumName = album,
    )

    private fun Int?.orZero(): Int = this ?: 0
}
