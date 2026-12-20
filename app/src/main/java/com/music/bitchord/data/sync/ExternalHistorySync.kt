package com.music.bitchord.data.sync

import android.content.Context
import com.music.bitchord.data.importer.ImportSource
import com.music.bitchord.data.importer.ImportedPlay
import com.music.bitchord.data.listenbrainz.ListenBrainzExport
import com.music.bitchord.data.listenbrainz.ListenBrainzPlaylistClient
import com.music.bitchord.data.listenbrainz.LbListen
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.HistoryImporter
import kotlinx.coroutines.delay
import java.io.File
import java.time.OffsetDateTime
import java.util.zip.ZipInputStream

/**
 * Manual "bring my history in" actions for the two services that expose one.
 *
 * Nothing here runs at launch: the user chooses it from the account screen.
 * The file importer and these API paths share [HistoryImporter.importPlays],
 * so fingerprints and cross-source dedupe apply to both, and a repeated sync
 * adds nothing.
 *
 * ListenBrainz's full history is fetched through its asynchronous export API.
 * `/listens` is only used for incremental updates after a completed import;
 * the client itself enforces one request per second and retries transient
 * 5xx responses, so a large history cannot turn into a burst of API calls.
 *
 * Spotify is deliberately absent. The app only reads playlists and likes from
 * it; it never asks Spotify for streaming history.
 */
object ExternalHistorySync {

    enum class Stage {
        REQUESTING_EXPORT,
        WAITING_EXPORT,
        DOWNLOADING_EXPORT,
        READING_EXPORT,
        IMPORTING,
    }

    private const val MAX_PLAYS = 50_000
    private const val LASTFM_PAGE_SIZE = 200
    private const val LISTENBRAINZ_PAGE_SIZE = 1_000
    private const val MAX_PAGES = 250
    private const val PREF = "bitchord_external_history"
    private const val KEY_LB_LAST_TS = "listenbrainz_last_ts"
    private const val EXPORT_POLL_INITIAL_SEC = 30L
    private const val EXPORT_POLL_MAX_SEC = 120L
    private const val EXPORT_MAX_WAIT_SEC = 15 * 60L

    data class Summary(
        val plays: Int,
        val months: Int,
        val skipped: Int,
        val unmatched: Int,
    )

    private fun com.music.bitchord.data.listenbrainz.LbExportJob.isFresh(): Boolean {
        val until = availableUntil ?: return true
        return runCatching { OffsetDateTime.parse(until).isAfter(OffsetDateTime.now()) }.getOrDefault(true)
    }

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
        return HistoryImporter.importPlays(context, plays, onProgress).let {
            Summary(it.plays, it.months, it.skipped, it.unmatched)
        }
    }

    /**
     * Imports ListenBrainz history. The first import uses a queued export
     * archive; later imports only ask `/listens` for plays after the last
     * imported timestamp.
     */
    suspend fun importListenBrainz(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onStage: (Stage) -> Unit = {},
    ): Result<Summary> = runCatching {
        importListenBrainzInternal(context, onProgress, onStage)
    }

    private suspend fun importListenBrainzInternal(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit,
        onStage: (Stage) -> Unit,
    ): Summary {
        val token = AppSettings.listenBrainzToken.value.trim()
        require(token.isNotBlank()) { "Add a ListenBrainz token first" }
        val client = ListenBrainzPlaylistClient()
        val user = client.validateToken(token).getOrThrow()
            ?: error("ListenBrainz rejected the token")

        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val lastTs = prefs.getLong(KEY_LB_LAST_TS, 0L)
        val plays = if (lastTs <= 0L) {
            fetchExport(context, client, token, onStage)
        } else {
            fetchIncremental(client, user, token, lastTs)
        }

        onStage(Stage.IMPORTING)
        val summary = HistoryImporter.importPlays(context, plays, onProgress)
        if (plays.isNotEmpty()) {
            prefs.edit()
                .putLong(KEY_LB_LAST_TS, plays.maxOf { it.timestamp })
                .apply()
        }
        return Summary(summary.plays, summary.months, summary.skipped, summary.unmatched)
    }

    private suspend fun fetchExport(
        context: Context,
        client: ListenBrainzPlaylistClient,
        token: String,
        onStage: (Stage) -> Unit,
    ): List<ImportedPlay> {
        onStage(Stage.REQUESTING_EXPORT)
        val listed = runCatching { client.exportList(token).getOrThrow() }.getOrNull()
        val existing = listed?.firstOrNull { it.status == "completed" && it.isFresh() }
        var job = existing ?: run {
            val requested = runCatching { client.requestExport(token).getOrThrow() }.getOrElse { error ->
                // A request can fail with "already pending"; reuse that job
                // rather than creating another one.
                val pending = runCatching { client.exportList(token).getOrThrow() }.getOrNull()
                    ?.firstOrNull { it.status == "waiting" || it.status == "in_progress" }
                pending ?: throw error
            }
            pollExport(client, token, requested, onStage)
        }
        if (job.status != "completed") {
            job = pollExport(client, token, job, onStage)
        }

        val archive = File(context.cacheDir, "listenbrainz-export-${job.id}.zip")
        onStage(Stage.DOWNLOADING_EXPORT)
        try {
            client.downloadExport(token, job.id, archive).getOrThrow()
            onStage(Stage.READING_EXPORT)
            return readExport(archive).map { it.toImportedPlay() }
        } finally {
            archive.delete()
        }
    }

    private suspend fun pollExport(
        client: ListenBrainzPlaylistClient,
        token: String,
        initial: com.music.bitchord.data.listenbrainz.LbExportJob,
        onStage: (Stage) -> Unit,
    ): com.music.bitchord.data.listenbrainz.LbExportJob {
        var job = initial
        var wait = EXPORT_POLL_INITIAL_SEC
        var waited = 0L
        while (job.status != "completed") {
            if (job.status == "failed") error("ListenBrainz export failed")
            if (waited >= EXPORT_MAX_WAIT_SEC) error("ListenBrainz export is still queued")
            onStage(Stage.WAITING_EXPORT)
            delay(wait * 1000L)
            waited += wait
            job = client.exportStatus(token, job.id).getOrThrow()
            wait = (wait * 2).coerceAtMost(EXPORT_POLL_MAX_SEC)
        }
        return job
    }

    private fun readExport(archive: File): List<LbListen> {
        val listens = mutableListOf<LbListen>()
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            val reader = zip.bufferedReader(Charsets.UTF_8)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.startsWith("listens/") || !entry.name.endsWith(".jsonl")) continue
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    ListenBrainzExport.parseListenLine(line)?.let {
                        listens += it
                        if (listens.size >= MAX_PLAYS) return listens
                    }
                }
            }
        }
        return listens
    }

    private suspend fun fetchIncremental(
        client: ListenBrainzPlaylistClient,
        user: String,
        token: String,
        lastTs: Long,
    ): List<ImportedPlay> {
        val plays = mutableListOf<ImportedPlay>()
        var maxTs: Long? = null
        var pages = 0
        while (pages < MAX_PAGES && plays.size < MAX_PLAYS) {
            val page = client.listens(
                user = user,
                token = token,
                count = LISTENBRAINZ_PAGE_SIZE,
                minTs = lastTs + 1,
                maxTs = maxTs,
            ).getOrThrow()
            if (page.listens.isEmpty()) break
            plays += page.listens.map { it.toImportedPlay() }
            if (plays.size >= MAX_PLAYS) break
            pages++
            maxTs = page.listens.minOf { it.listenedAt } - 1
            if (page.listens.size < LISTENBRAINZ_PAGE_SIZE) break
        }
        return plays
    }

    private fun LbListen.toImportedPlay(): ImportedPlay = ImportedPlay(
        timestamp = listenedAt,
        title = title,
        artist = artist,
        ms = durationMs ?: 0L,
        source = ImportSource.LISTENBRAINZ,
        album = album,
        durationSec = durationMs?.div(1000L)?.toInt(),
        recordingMbid = recordingMbid,
    )
}
