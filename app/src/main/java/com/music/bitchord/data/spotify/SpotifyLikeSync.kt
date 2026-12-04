package com.music.bitchord.data.spotify

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps BitChord's heart and Spotify's Liked Songs in step.
 *
 * Spotify pages already hand us the true Spotify id of every row. A song that
 * was liked somewhere else has no such id, so it is looked up in Spotify's
 * catalogue once and the result is kept for the life of the process. A song
 * with no confident catalogue match is left alone rather than liked under the
 * wrong recording.
 *
 * The other direction is read back through [likedIds], which is what lets a
 * Spotify row's heart reflect the library the user already has.
 */
object SpotifyLikeSync {

    private const val TAG = "SpotifyLikeSync"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resolveMutex = Mutex()

    /** videoId -> the Spotify row it was opened as, or matched to. */
    private val tracksByVideo = ConcurrentHashMap<String, SpotifyTrack>()

    /** Spotify track id -> videoId, for the rows this process has seen. */
    private val videosByTrack = ConcurrentHashMap<String, String>()

    /** Video ids whose Spotify match was searched for and not found. */
    private val unresolved = ConcurrentHashMap.newKeySet<String>()

    private val mapping = MutableStateFlow<Map<String, String>>(emptyMap())
    private val likedIds = MutableStateFlow<Set<String>>(emptySet())

    /** The last thing the sync did, for the Spotify settings screen. */
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    /**
     * Hearts that come from Spotify rather than YouTube. Only songs whose
     * Spotify counterpart is already known can be answered this way; a
     * catalogue-wide import would mean one search per liked track.
     */
    val likeOverrides: StateFlow<Map<String, LikeStatus>> =
        combine(mapping, likedIds) { videos, liked ->
            videos.mapNotNull { (videoId, trackId) ->
                videoId.takeIf { trackId in liked }?.let { it to LikeStatus.LIKE }
            }.toMap()
        }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Starts the listener that refreshes Spotify's liked set when the switch or the account changes. */
    fun start() {
        scope.launch {
            combine(
                AppSettings.spotifyLikeSyncEnabled,
                AppSettings.spotifySpdcToken,
            ) { enabled, token -> enabled to token.isNotBlank() }
                .distinctUntilChanged()
                .collectLatest { (enabled, hasToken) ->
                    if (!enabled) {
                        likedIds.value = emptySet()
                        _status.value = "Two-way likes is off"
                        return@collectLatest
                    }
                    if (!hasToken) {
                        likedIds.value = emptySet()
                        _status.value = "Add your Spotify sp_dc token below"
                        return@collectLatest
                    }
                    _status.value = "Reading Spotify's liked songs..."
                    runCatching { SpotifyLibrary.likedTrackIds() }
                        .onSuccess {
                            likedIds.value = it
                            _status.value = "Spotify: ${it.size} liked songs"
                        }
                        .onFailure {
                            Log.w(TAG, "Could not read Spotify's liked songs: ${it.message}")
                            _status.value = "Spotify read failed: ${it.message}"
                        }
                }
        }
    }

    /** Remembers that [track] and [song] are the same recording. */
    fun remember(song: Song, track: SpotifyTrack) {
        tracksByVideo[song.videoId] = track
        videosByTrack[track.id] = song.videoId
        mapping.update { current ->
            if (current[song.videoId] == track.id) current else current + (song.videoId to track.id)
        }
    }

    fun trackFor(videoId: String): SpotifyTrack? = tracksByVideo[videoId]

    /** A Spotify row's counterpart, when the row has been matched in this process. */
    fun videoFor(trackId: String): String? = videosByTrack[trackId]

    /**
     * Adds or removes [song] on Spotify. A failure is returned rather than
     * thrown: liking is a local action first and Spotify is a second copy.
     */
    suspend fun setLiked(song: Song, liked: Boolean): Result<Unit> {
        if (!AppSettings.spotifyLikeSyncEnabled.value) {
            _status.value = "Two-way likes is off"
            return Result.success(Unit)
        }
        if (SpotifyToken.accessToken() == null) {
            _status.value = "Spotify sign-in expired (check sp_dc)"
            return Result.failure(IllegalStateException("Spotify sign-in expired"))
        }
        _status.value = "Sending ${if (liked) "like" else "unlike"} to Spotify..."
        val track = trackFor(song.videoId) ?: resolve(song)
        if (track == null) {
            _status.value = "No Spotify match for ${song.title}"
            return Result.failure(IllegalStateException("No Spotify match for ${song.title}"))
        }
        val result = SpotifyLibrary.setLiked(track.id, liked)
        if (result.isSuccess) {
            remember(song, track)
            likedIds.value = if (liked) likedIds.value + track.id else likedIds.value - track.id
            _status.value = "Spotify: ${if (liked) "liked" else "unliked"} ${song.title}"
            Log.d(TAG, "${if (liked) "Liked" else "Unliked"} ${song.title} on Spotify")
        } else {
            _status.value = "Spotify like failed: ${result.exceptionOrNull()?.message}"
            Log.w(TAG, "Spotify like write failed for ${song.title}: ${result.exceptionOrNull()?.message}")
        }
        return result
    }

    /**
     * The settings screen's test: read the token, the client token and the
     * liked set, and report each. Reads are enough to tell a broken sign-in
     * from a broken write, and the write itself is exercised by the heart.
     */
    suspend fun testConnection(): String {
        _status.value = "Testing Spotify..."
        val message = runCatching {
            val token = SpotifyToken.accessToken()
                ?: error("no access token (is sp_dc set?)")
            val client = SpotifyToken.clientToken()
            val ids = SpotifyLibrary.likedTrackIds()
            "Spotify OK: token yes, client ${if (client == null) "no" else "yes"}, ${ids.size} liked songs"
        }.getOrElse { "Spotify test failed: ${it.message}" }
        _status.value = message
        return message
    }

    /**
     * The Spotify counterpart of [song], from a page it was opened on or from
     * one catalogue search. Searches are serialized so a burst of taps does
     * not send the same query several times.
     */
    suspend fun resolve(song: Song): SpotifyTrack? {
        trackFor(song.videoId)?.let { return it }
        if (song.localUri != null) return null
        if (song.videoId in unresolved) return null
        return resolveMutex.withLock {
            trackFor(song.videoId)?.let { return@withLock it }
            if (song.videoId in unresolved) return@withLock null
            val target = TrackMatcher.targetOf(song)
            val queries = TrackMatcher.queries(target).ifEmpty { listOf(song.title) }
            for (query in queries) {
                val hits = runCatching { SpotifyLibrary.searchTracks(query) }.getOrElse {
                    Log.w(TAG, "Spotify search failed for $query: ${it.message}")
                    return@withLock null
                }
                val best = bestSpotifyMatch(song, hits)
                if (best != null) {
                    remember(song, best)
                    return@withLock best
                }
            }
            unresolved += song.videoId
            null
        }
    }

    /**
     * The [hits] entry that is the same recording as [song], or null. Exposed
     * for the test that pins the matcher's behaviour; [resolve] wraps it in a
     * search and a cache.
     */
    internal fun bestSpotifyMatch(song: Song, hits: List<SpotifyTrack>): SpotifyTrack? {
        if (hits.isEmpty()) return null
        val found = TrackMatcher.best(hits.map { it.asSong() }, TrackMatcher.targetOf(song)) ?: return null
        return hits.firstOrNull { it.id == found.videoId }
    }

    /** A Spotify row as the matcher's candidate type. The id stays on [SpotifyTrack]. */
    private fun SpotifyTrack.asSong() = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = imageUrl,
        durationText = durationMs.takeIf { it > 0 }?.let { ms ->
            "%d:%02d".format(ms / 60000, ms / 1000 % 60)
        },
        albumName = album,
    )
}
