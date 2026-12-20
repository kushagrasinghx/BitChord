package com.music.bitchord.data.sync

import android.content.Context
import com.music.bitchord.data.importer.ImportSource
import com.music.bitchord.data.importer.ImportedPlay
import com.music.bitchord.data.listenbrainz.ListenBrainzPlaylistClient
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.HistoryImporter
import kotlinx.coroutines.delay

/**
 * Manual "bring my history in" actions for the two services that expose one.
 *
 * Nothing here runs at launch: the user chooses it from the account screen.
 * The file importer and these API paths share [HistoryImporter.importPlays],
 * so fingerprints and cross-source dedupe apply to both, and a repeated sync
 * adds nothing.
 *
 * Spotify is deliberately absent. The app only reads playlists and likes from
 * it; it never asks Spotify for streaming history.
 */
object ExternalHistorySync {

    private const val MAX_PLAYS = 50_000
    private const val LASTFM_PAGE_SIZE = 200
    private const val LISTENBRAINZ_PAGE_SIZE = 1_000
    private const val MAX_PAGES = 250

    data class Summary(
        val plays: Int,
        val months: Int,
        val skipped: Int,
        val unmatched: Int,
    )

    /** Pulls `user.getRecentTracks` and merges it into Replay stats. */
    suspend fun importLastFm(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Summary> = runCatching { importLastFmInternal(context, onProgress) }

    private suspend fun importLastFmInternal(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Summary {
        val config = LastFM.currentConfig()
        require(config.apiKey.isNotBlank()) { "Last.fm API key is not configured" }
        val user = AppSettings.lastfmUsername.value.trim()
        require(user.isNotBlank()) { "Sign in to Last.fm first" }

        val plays = mutableListOf<ImportedPlay>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && page <= MAX_PAGES && plays.size < MAX_PLAYS) {
            val result = LastFM.recentTracksPage(
                apiKey = config.apiKey,
                user = user,
                page = page,
                limit = LASTFM_PAGE_SIZE,
            )
            if (result.tracks.isEmpty()) break
            totalPages = result.totalPages.takeIf { it > 0 } ?: page
            for (track in result.tracks) {
                val timestamp = track.lovedAt ?: continue
                plays += ImportedPlay(
                    timestamp = timestamp,
                    title = track.title,
                    artist = track.artist,
                    ms = track.durationSec?.toLong()?.times(1000L) ?: 0L,
                    source = ImportSource.LASTFM,
                    album = track.album,
                    durationSec = track.durationSec,
                    recordingMbid = track.mbid,
                )
                if (plays.size >= MAX_PLAYS) break
            }
            page++
            if (page <= totalPages) delay(120)
        }
        HistoryImporter.importPlays(context, plays, onProgress).let {
            Summary(it.plays, it.months, it.skipped, it.unmatched)
        }
    }

    /** Pulls `/1/user/{user}/listens` and merges it into Replay stats. */
    suspend fun importListenBrainz(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<Summary> = runCatching { importListenBrainzInternal(context, onProgress) }

    private suspend fun importListenBrainzInternal(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Summary {
        val token = AppSettings.listenBrainzToken.value.trim()
        require(token.isNotBlank()) { "Add a ListenBrainz token first" }
        val client = ListenBrainzPlaylistClient()
        val user = client.validateToken(token).getOrThrow()
            ?: error("ListenBrainz rejected the token")

        val plays = mutableListOf<ImportedPlay>()
        var maxTs: Long? = null
        var pages = 0
        while (pages < MAX_PAGES && plays.size < MAX_PLAYS) {
            val page = client.listens(
                user = user,
                token = token,
                count = LISTENBRAINZ_PAGE_SIZE,
                maxTs = maxTs,
            ).getOrThrow()
            if (page.listens.isEmpty()) break
            for (listen in page.listens) {
                plays += ImportedPlay(
                    timestamp = listen.listenedAt,
                    title = listen.title,
                    artist = listen.artist,
                    ms = listen.durationMs ?: 0L,
                    source = ImportSource.LISTENBRAINZ,
                    album = listen.album,
                    durationSec = listen.durationMs?.div(1000L)?.toInt(),
                    recordingMbid = listen.recordingMbid,
                )
                if (plays.size >= MAX_PLAYS) break
            }
            pages++
            maxTs = page.listens.minOf { it.listenedAt } - 1
            if (page.listens.size < LISTENBRAINZ_PAGE_SIZE) break
            delay(200)
        }
        HistoryImporter.importPlays(context, plays, onProgress).let {
            Summary(it.plays, it.months, it.skipped, it.unmatched)
        }
    }
}
