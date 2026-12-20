package com.music.bitchord.data.sync

import android.content.Context
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listenbrainz.ListenBrainzPlaylistClient
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.delay
import java.security.MessageDigest

/**
 * One-way "love" sync from the account's Liked Music to Last.fm and
 * ListenBrainz. Manual only; each service remembers what it already accepted
 * so tapping the action again does not resend the whole list.
 *
 * Spotify is deliberately not a target: the app takes playlists and likes from
 * Spotify and never writes to it.
 */
object LovedSync {

    private const val PREFS = "bitchord_loved_sync"
    private const val KEY_LASTFM = "lastfm_done"
    private const val KEY_LISTENBRAINZ = "listenbrainz_done"

    data class Summary(
        val pushed: Int,
        val skipped: Int,
        val failed: Int,
    )

    suspend fun pushToLastFm(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Summary> = runCatching {
        val session = AppSettings.lastfmSessionKey.value.trim()
        require(session.isNotBlank()) { "Sign in to Last.fm first" }
        val songs = YtMusicRepository.likedSongs().getOrThrow()
        pushLastFm(context, songs, onProgress)
    }

    suspend fun pushToListenBrainz(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Summary> = runCatching {
        val token = AppSettings.listenBrainzToken.value.trim()
        require(token.isNotBlank()) { "Add a ListenBrainz token first" }
        val songs = YtMusicRepository.likedSongs().getOrThrow()
        pushListenBrainz(context, songs, token, onProgress)
    }

    private suspend fun pushLastFm(
        context: Context,
        songs: List<Song>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Summary {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val done = prefs.getStringSet(KEY_LASTFM, emptySet()).orEmpty().toMutableSet()
        val pending = songs.filter { fingerprint(it) !in done }
        var pushed = 0
        var failed = 0
        for ((index, song) in pending.withIndex()) {
            val artist = if (AppSettings.lastfmPrimaryArtistOnly.value) {
                TrackMatcher.primaryArtist(song.artist)
            } else {
                song.artist
            }
            if (LastFM.loveTrack(artist, song.title).isSuccess) {
                done += fingerprint(song)
                pushed++
            } else {
                failed++
            }
            onProgress(index + 1, pending.size)
            if (index + 1 < pending.size) delay(250)
        }
        prefs.edit().putStringSet(KEY_LASTFM, done).apply()
        return Summary(pushed = pushed, skipped = songs.size - pending.size, failed = failed)
    }

    private suspend fun pushListenBrainz(
        context: Context,
        songs: List<Song>,
        token: String,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Summary {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val done = prefs.getStringSet(KEY_LISTENBRAINZ, emptySet()).orEmpty().toMutableSet()
        val pending = songs.filter { fingerprint(it) !in done }
        val client = ListenBrainzPlaylistClient()
        var pushed = 0
        var skipped = songs.size - pending.size
        var failed = 0
        for ((index, song) in pending.withIndex()) {
            val artist = if (AppSettings.listenBrainzPrimaryArtistOnly.value) {
                TrackMatcher.primaryArtist(song.artist)
            } else {
                song.artist
            }
            val mbid = client.recordingMbid(artist, song.title, song.albumName, token).getOrNull()
            if (mbid == null) {
                skipped++
            } else if (client.submitFeedback(token, mbid, 1).isSuccess) {
                done += fingerprint(song)
                pushed++
            } else {
                failed++
            }
            onProgress(index + 1, pending.size)
            if (index + 1 < pending.size) delay(300)
        }
        prefs.edit().putStringSet(KEY_LISTENBRAINZ, done).apply()
        return Summary(pushed = pushed, skipped = skipped, failed = failed)
    }

    private fun fingerprint(song: Song): String {
        val raw = "${song.videoId}\u0000${song.title.lowercase()}\u0000${song.artist.lowercase()}"
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
