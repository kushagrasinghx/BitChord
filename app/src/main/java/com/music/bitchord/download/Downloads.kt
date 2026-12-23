package com.music.bitchord.download

import android.os.SystemClock
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.music.bitchord.data.DebugLog as Log
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Where a track is between "not on this device" and "on it". */
sealed interface DownloadState {

    /** Accepted, waiting for the one in front of it. */
    data object Queued : DownloadState

    /** [fraction] is 0f until the length is known, which is the first thing asked for. */
    data class Running(val fraction: Float) : DownloadState

    data class Failed(val reason: String) : DownloadState
}

/**
 * The download queue, and the record of what came out of it.
 *
 * Split deliberately into two pieces of state that look similar and behave
 * nothing alike:
 *
 *  - [active] is what is happening now — queued, running, just failed. It lives
 *    in memory, is driven by [DownloadService], and is empty on a cold start
 *    because a download interrupted by the process dying did not happen.
 *  - [saved] is what exists on disk, keyed by videoId and remembered across
 *    launches. It is the only way the app can answer "do I already have this?"
 *    without a media-store query per row, and the only way it knows *which*
 *    file a track corresponds to when asked to delete it.
 *
 * [saved] is a claim about a folder this app does not own. The user is expected
 * to manage Downloads with a file manager, so an entry here can outlive the
 * file it names — which is why every read of it goes through [savedUri], and
 * why that verifies before it answers.
 */
object Downloads {

    private const val TAG = "BitChord"
    private const val KEY_SAVED_METADATA = "downloaded_tracks_metadata"
    private const val KEY_SAVED_COLLECTIONS = "downloaded_collections"
    private const val KEY_PENDING_JOBS = "pending_download_jobs_v1"
    private const val RECOVERY_WORK = "download-recovery"
    private const val RECOVERY_PERIODIC_WORK = "download-recovery-periodic"

    private lateinit var prefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val metadataSerializer = MapSerializer(String.serializer(), SavedSongMetadata.serializer())
    private val collectionSerializer = MapSerializer(String.serializer(), SavedCollection.serializer())

    private val _active = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val active: StateFlow<Map<String, DownloadState>> = _active.asStateFlow()

    /**
     * Ids asked for as part of a release's own download tap, by the browseId
     * that was tapped.
     *
     * [active] is one flat map for the whole app — a track queued from one
     * release is still the same row if it happens to sit in another release
     * too, and correctly so. But that means a release page can't tell "one of
     * my tracks is queued" apart from "one of my tracks is queued *because I
     * was asked for*" just by scanning [active] for its own ids: two releases
     * that happen to share a track would both read as downloading the moment
     * either one is. This is what lets a release's header ask the narrower
     * question instead — never pruned explicitly, since a stale id here is
     * harmless once it drops out of [active].
     */
    private val _requested = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val requested: StateFlow<Map<String, Set<String>>> = _requested.asStateFlow()

    /** Record that [videoIds] were asked for as [browseId]'s own release. */
    fun markRequested(browseId: String, videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        _requested.update { it + (browseId to (it[browseId].orEmpty() + videoIds)) }
    }

    private val pendingJobs = LinkedHashMap<String, PendingDownload>()

    private val _saved = MutableStateFlow<Map<String, String>>(emptyMap())

    /** videoId to the uri of the file saved for it. */
    val saved: StateFlow<Map<String, String>> = _saved.asStateFlow()

    private val _savedMetadata = MutableStateFlow<Map<String, SavedSongMetadata>>(emptyMap())

    private val _collections = MutableStateFlow<Map<String, SavedCollection>>(emptyMap())

    /**
     * The releases that were downloaded *as* releases, by the id they were asked
     * for under.
     *
     * Read by the Downloads page so a batch download reads back as the thing
     * that was tapped. Exposed rather than kept private because the page is a
     * snapshot and has to be retaken when this changes — see
     * [collectionsAmong], which is what turns it into something drawable.
     */
    val collections: StateFlow<Map<String, SavedCollection>> = _collections.asStateFlow()

    /** Waiting, in the order asked for. Guarded by [lock]. */
    private val pending = LinkedHashMap<String, Song>()

    private val lock = Any()

    /**
     * The tracks taken off the queue and not yet finished, to the job fetching
     * each — null in the gap between a worker claiming a track and its job
     * existing.
     *
     * A map rather than the single slot this used to be, because several
     * downloads run at once now. That plurality is the only reason it is here:
     * [cancel] has to find *this* track's job among several, and a worker
     * claiming the next track must not be able to step on another worker's.
     * Guarded by [lock].
     */
    private val running = LinkedHashMap<String, Job?>()

    /**
     * Where the decision to accept a download is made.
     *
     * Deliberately not the caller's thread, which is the UI thread for every
     * tap. Accepting a track asks the saved record whether the file is still
     * there, and that question is a `stat()` for a file URI or a MediaStore
     * round trip for a content URI — per track, in a loop of forty when an
     * album is downloaded. Doing that between the tap and the frame that
     * acknowledges it is what made a batch feel like a freeze.
     */
    private val enqueueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Exposed so a regression test can prove enqueue never moves work back to Main. */
    internal val enqueueDispatcher: CoroutineDispatcher
        get() = enqueueScope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        _saved.value = runCatching {
            json.decodeFromString(serializer, prefs.getString(KEY_SAVED, null) ?: "{}")
        }.getOrDefault(emptyMap())
        _savedMetadata.value = runCatching {
            json.decodeFromString(metadataSerializer, prefs.getString(KEY_SAVED_METADATA, null) ?: "{}")
        }.getOrDefault(emptyMap())
        _collections.value = runCatching {
            json.decodeFromString(collectionSerializer, prefs.getString(KEY_SAVED_COLLECTIONS, null) ?: "{}")
        }.getOrDefault(emptyMap())

        val restored = DownloadJobCodec.decode(prefs.getString(KEY_PENDING_JOBS, null))
        if (restored.isNotEmpty()) {
            synchronized(lock) {
                pendingJobs.clear()
                pending.clear()
                restored.forEach { job ->
                    pendingJobs[job.videoId] = job
                    pending[job.videoId] = job.toSong()
                }
            }
            _active.update { active -> active + restored.associate { it.videoId to DownloadState.Queued } }
            restored.forEach { DownloadSession.queued(it.toSong(), it.from) }
            scheduleRecovery(context.applicationContext)
            Log.d(TAG, "restored ${restored.size} pending download job(s)")
        }
    }

    internal fun hasPersistedJobs(): Boolean = synchronized(lock) { pendingJobs.isNotEmpty() }

    /** Set by [DownloadService] for its lifetime. */
    @Volatile
    internal var serviceAlive = false

    /** When this process last asked for the service; 0 when that ask failed. */
    @Volatile
    private var serviceStartRequestedAtMs = 0L

    /**
     * Whether this process is already draining the queue, or has just asked to.
     *
     * The recovery worker exists for a queue that outlived its process. Every
     * enqueue also schedules it (so a death right after a tap is recoverable),
     * and without this it would promote itself with its own notification and
     * start the service a second time on every ordinary download.
     */
    internal fun serviceDrainingHere(now: Long = SystemClock.elapsedRealtime()): Boolean =
        shouldSkipRecovery(serviceAlive, serviceStartRequestedAtMs, now)

    /** The service is going away: nothing in this process drains the queue now. */
    internal fun onServiceGone() {
        serviceAlive = false
        serviceStartRequestedAtMs = 0L
    }

    private var appContext: Context? = null

    private fun persistPendingLocked() {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putString(KEY_PENDING_JOBS, DownloadJobCodec.encode(pendingJobs.values))
            .commit()
        // Nothing left to recover: stop the 15-minute safety net, or it would
        // wake the app for the rest of the install after the first download.
        if (pendingJobs.isEmpty()) {
            appContext?.let { context ->
                runCatching { WorkManager.getInstance(context).cancelUniqueWork(RECOVERY_PERIODIC_WORK) }
            }
        }
    }

    private fun scheduleRecovery(context: Context) {
        runCatching {
            val work = WorkManager.getInstance(context)
            work.enqueueUniqueWork(
                RECOVERY_WORK,
                // REPLACE resets a stale backoff left by a previous process.
                // KEEP would let a background start that Android refused keep
                // the work delayed after the app is visible and able to start
                // the download service again.
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
                    // Recovery starts a foreground service. Expedited work is
                    // allowed to do that on Android 12+; ordinary background
                    // work is not. If the expedited quota is exhausted, the
                    // OS falls back rather than dropping the job.
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .build(),
            )
            work.enqueueUniquePeriodicWork(
                RECOVERY_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DownloadRecoveryWorker>(15, TimeUnit.MINUTES).build(),
            )
        }.onFailure { Log.w(TAG, "could not schedule download recovery: ${it.message}") }
    }

    // ---- Asking -------------------------------------------------------------

    /**
     * Queue [song], and make sure something is draining the queue.
     *
     * A track already saved, queued or running is left alone rather than
     * doubled — the menu row shows which of those it is, but a second tap
     * before the sheet updates should still be a no-op.
     *
     * The Wi-Fi-only check is here rather than only at the tap because this is
     * the one door into the queue, and a setting that can be bypassed by a
     * caller that forgot about it is not a setting. Callers that can say
     * something better than a failed row — a single toast for a whole album, say
     * — check [AppSettings.downloadsAllowedNow] themselves first; this is what
     * catches the rest.
     *
     * @param from what release this track was asked for as part of, when it was
     *   one of many. Carried no further than [DownloadSession], which is the
     *   only thing that has to say *why* forty tracks are in the queue.
     */
    fun enqueue(context: Context, song: Song, from: String? = null) {
        // Returns before anything is decided, so a tap can never wait on the
        // disk. Everything that decides is below, on [enqueueScope]; the queue
        // itself is still mutated under [lock], so two fast taps for one track
        // still resolve to one download.
        val app = context.applicationContext
        enqueueScope.launch { enqueueNow(app, song, from) }
    }

    private fun enqueueNow(app: Context, song: Song, from: String?) {
        val id = song.videoId
        // A track already on disk is never re-queued: re-tapping Download is a
        // no-op, not a second file with a second format or a second row.
        if (alreadyDownloaded(_saved.value, id) { DownloadStore.exists(app, it.toUri()) }) return
        // A copy straight out of the song cache spends no data, so the Wi-Fi
        // rule has nothing to say about it.
        if (!AppSettings.downloadsAllowedNow && !servableFromCache(id)) {
            // Distinct from the duplicate-tap no-op below: nothing is in flight
            // here to leave alone, and a refusal nobody is told about reads as a
            // dead button. A download already queued or running started on a
            // connection that allowed it and is none of this check's business.
            val inFlight = _active.value[id]
            if (inFlight !is DownloadState.Queued && inFlight !is DownloadState.Running) {
                DownloadSession.queued(song, from)
                fail(id, WIFI_ONLY_REFUSAL)
            }
            return
        }
        synchronized(lock) {
            if (id in pending || id in running) return
            pending[id] = song
            // Persist before scheduling. A process death between these two
            // operations leaves recoverable work, never an invisible queued row.
            pendingJobs[id] = PendingDownload.from(song, from)
            persistPendingLocked()
        }
        _active.update { it + (id to DownloadState.Queued) }
        DownloadSession.queued(song, from)
        // Marked before the recovery work is enqueued, so the worker it starts
        // sees this process already starting the service (see
        // [serviceDrainingHere]) instead of racing onCreate with a second,
        // "Resuming downloads" foreground notification on every tap.
        serviceStartRequestedAtMs = SystemClock.elapsedRealtime()
        scheduleRecovery(app)

        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }.onFailure {
            serviceStartRequestedAtMs = 0L
            // Refused only when the app has no window and no exemption, which
            // means the queue has nothing to drain it and would sit there
            // looking accepted forever.
            Log.w(TAG, "could not start the download service: ${it.message}")
            synchronized(lock) {
                pending.remove(id)
                pendingJobs.remove(id)
                persistPendingLocked()
            }
            fail(id, "Downloads can't start right now")
        }
    }

    /**
     * Tracks asked for from the Cached songs folder, which are saved from the
     * cache's own complete copy when it holds one — see [AudioCache.completeCopyOf].
     *
     * Kept apart from every other download on purpose. Anywhere else the
     * listener is asking for the Download quality setting, which can be a
     * lossless file a source holds; from the folder they are asking for the
     * song they already have, and taking that copy is instant and works
     * offline. Any download still falls back to the cache when the network
     * route fails — see [prepare].
     */
    private val fromCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Marks [videoIds] as wanted from the song cache; see [fromCache]. Call before [enqueue]. */
    fun preferCachedCopy(videoIds: Collection<String>) {
        fromCache += videoIds
    }

    /**
     * Whether [videoId] was asked for from the cache and the cache can serve
     * it whole — a download that needs no network at all. Reads the cache's
     * index and the first bytes of one file.
     */
    fun servableFromCache(videoId: String): Boolean =
        videoId in fromCache && AudioCache.completeCopyOf(videoId)?.let(::cachedRoute) != null

    /**
     * Drop [videoId] from the queue, or stop it if it is one of the ones
     * running.
     *
     * Dropping it from [running] is what makes this safe in the gap between a
     * track being dequeued and its job existing: a cancel landing in that
     * window finds no job to stop, but [onRunning] then finds the id it was
     * told to run is no longer wanted, and stops it on arrival.
     */
    fun cancel(videoId: String) {
        val job = synchronized(lock) {
            pending.remove(videoId)
            if (videoId !in running) return@synchronized null
            running.remove(videoId)
        }
        job?.cancel()
        clear(videoId)
        // A download the user called off is not something they need reminding to
        // check on, so it leaves the manager rather than sitting in it as a
        // permanent "cancelled" row.
        DownloadSession.forget(videoId)
    }

    /**
     * Fetch [songs] here and now, for a caller with no window to start
     * [DownloadService] from: Android refuses a background job that, so
     * [PlaylistSync] does the work inside the job itself instead.
     *
     * Claims the tracks in [running] rather than queueing them in [pending], so
     * the service can't pick up a track only to have it die with this job. They
     * still show in the manager, and [cancel] still stops them.
     *
     * Holds its caller until every track has settled, and cancelling the caller
     * abandons what is unfinished without trace.
     *
     * @return the ids nobody needs to come back to: saved, called off by the
     *   listener, or already in flight from a tap. A track that failed, or was
     *   never reached, is not among them.
     */
    internal suspend fun downloadNow(context: Context, songs: List<Song>, from: String?): Set<String> {
        val handled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val claimed = synchronized(lock) {
            songs.filter { song ->
                val id = song.videoId
                if (id in pending || id in running) {
                    handled += id
                    false
                } else {
                    running[id] = null
                    true
                }
            }
        }
        claimed.forEach { song ->
            _active.update { it + (song.videoId to DownloadState.Queued) }
            DownloadSession.queued(song, from)
        }
        val slots = Semaphore(BATCH_WORKERS)
        try {
            coroutineScope {
                claimed.forEach { song ->
                    launch {
                        slots.withPermit {
                            val id = song.videoId
                            if (synchronized(lock) { id !in running }) {
                                handled += id
                                return@withPermit
                            }
                            if (!AppSettings.downloadsAllowedNow) return@withPermit
                            val job = launch { run(context, song) }
                            onRunning(id, job)
                            job.join()
                            val calledOff = synchronized(lock) { id !in running }
                            if (calledOff || id in _saved.value) handled += id
                        }
                    }
                }
            }
        } finally {
            claimed.forEach { song ->
                val id = song.videoId
                onIdle(id)
                // A failure stays up to be read; a track this batch never got
                // to the end of has nothing to report.
                val state = _active.value[id]
                if (state is DownloadState.Queued || state is DownloadState.Running) {
                    clear(id)
                    DownloadSession.forget(id)
                }
            }
        }
        return handled
    }

    // ---- The record ---------------------------------------------------------

    /**
     * The file saved for [videoId], or null — pruning the record if the file
     * has been deleted from under it.
     *
     * Touches the filesystem, so call it off the main thread.
     */
    suspend fun savedUri(context: Context, videoId: String): Uri? = withContext(Dispatchers.IO) {
        val recorded = _saved.value[videoId] ?: return@withContext null
        val uri = recorded.toUri()
        if (DownloadStore.exists(context, uri)) return@withContext uri
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forget(videoId)
        null
    }

    /**
     * True when [uriString] names a `file://` path that is not there.
     *
     * Deliberately answers only for `file://`, and deliberately cheaply: this is
     * called from [Song.toMediaItem], which runs on the main thread once per
     * item for a whole queue. A `stat` is a few microseconds and safe at that
     * rate; the `openFileDescriptor` a `content://` uri would need is a binder
     * round trip, and three hundred of those while building a queue is a frame
     * budget gone. Stale `content://` records are left to
     * [PlaybackService.recoverFrom], which catches every scheme at the moment a
     * read actually fails and costs nothing until then.
     *
     * False for anything unparseable, which keeps "I could not tell" out of the
     * "the file is missing" answer — the caller drops a uri on a true here.
     */
    fun isMissingLocalFile(uriString: String): Boolean {
        if (!uriString.startsWith("file://")) return false
        val path = runCatching { uriString.toUri().path }.getOrNull() ?: return false
        return !File(path).exists()
    }

    /**
     * As [savedUri], but synchronous and without a [Context] parameter — for
     * [Song.toMediaItem], which builds a [MediaItem] on whatever thread that
     * happens to run on and has neither a suspend context nor a [Context] in
     * hand to reach [DownloadStore.exists] with.
     *
     * Without this, a record surviving the file it names — deleted by a file
     * manager, or a folder wiped out from under the app — sent the player a
     * `file://` uri to a path that is simply not there. Nothing downstream
     * checks that either: [AudioCache.playbackFactory] hands `file://` and
     * `content://` uris straight to [androidx.media3.datasource.FileDataSource],
     * which fails with `ERROR_CODE_IO_FILE_NOT_FOUND` — retried a handful of
     * times and then given up on, so the track just refuses to play, with
     * nothing to say why.
     *
     * Prunes the record on the way past, the same as [savedUri]: a claim that
     * has just been shown to be false is not worth keeping to be shown false
     * again on the next play.
     */
    fun verifiedSavedUri(videoId: String): String? {
        val recorded = _saved.value[videoId] ?: return null
        if (!isMissingLocalFile(recorded)) return recorded
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forget(videoId)
        return null
    }

    /** Delete the file saved for [videoId] and forget it. */
    suspend fun delete(context: Context, videoId: String): Boolean = withContext(Dispatchers.IO) {
        val recorded = _saved.value[videoId] ?: return@withContext false
        val uri = recorded.toUri()
        val deleted = DownloadStore.delete(context, uri)
        if (deleted || isConfirmedMissingFile(uri)) forgetFile(recorded)
        deleted
    }

    private fun forget(videoId: String) {
        record(saved = { it - videoId }, meta = { it - videoId })
    }

    /** A file can be recorded under both the requested and downloaded track IDs. */
    private fun forgetFile(uri: String) {
        record(
            saved = { entries -> entries.filterValues { it != uri } },
            meta = { entries -> entries.filterValues { it.uri != uri } },
        )
    }

    /** A failed provider open or an inaccessible path does not prove a download is gone. */
    private fun isConfirmedMissingFile(uri: Uri): Boolean =
        uri.takeIf { it.scheme == "file" }?.path?.let { path ->
            runCatching { Files.notExists(File(path).toPath()) }.getOrDefault(false)
        } == true

    /**
     * Drop the record for [videoId] because a read of the file it names has
     * just failed.
     *
     * The public counterpart to [forget], for [PlaybackService.recoverFrom] —
     * the one caller that does not need to check anything first, because the
     * player has already done better than a check: it opened the file and got
     * `ENOENT`. That covers the `content://` records [isMissingLocalFile]
     * deliberately declines to answer for, which is the whole reason this is
     * reachable from outside.
     *
     * Named for what it asserts rather than what it does, so a caller that has
     * *not* established the file is missing has no business calling it.
     */
    fun forgetMissing(videoId: String) {
        if (videoId !in _saved.value) return
        Log.d(TAG, "$videoId could not be opened; forgetting the download")
        forget(videoId)
    }

    // ---- Releases -----------------------------------------------------------

    /**
     * Remember that [songs] were asked for as one release rather than one at a
     * time.
     *
     * The reason this exists at all: a batch download used to be indistinguishable
     * from forty separate ones the moment it finished. What reached the Downloads
     * page was forty rows, and the only thing that could group them back up was
     * whatever album tag each row happened to carry — which an album page's rows
     * don't carry at all (the release is billed once, in the header) and a
     * playlist's rows *never* can, because a playlist is not an album and its
     * tracks are off forty different ones. So the thing the user tapped was the
     * one thing not written down anywhere.
     *
     * Recorded at the tap rather than on completion, and keyed by the id that
     * was tapped, so re-downloading the same release updates one entry instead
     * of accumulating near-duplicates. The order is the running order the page
     * had, which is what makes the entry read back as the release rather than as
     * a bag of tracks.
     *
     * Nothing here asserts the files exist. That is deliberate and matches
     * [saved]: this is a record of what was *asked* for, and which of those
     * tracks is actually on disk is answered where it is read — see
     * [collectionsAmong].
     *
     * @param playlistOrder The known running order, even when only a subset was downloaded.
     */
    fun rememberCollection(target: DownloadTarget, songs: List<Song>, playlistOrder: List<Song> = songs) {
        if (songs.isEmpty()) return
        val ids = songs.map { it.videoId }.distinct()
        recordCollections { current ->
            val id = if (target.playlist) collectionIdFor(target.id, current) ?: target.id else target.id
            val existing = current[id]
            val requested = (ids + existing?.videoIds.orEmpty()).distinct()
            val offline = if (target.playlist) {
                (playlistOrder.map { it.videoId } + existing?.recordedOrder.orEmpty() + ids).distinct()
            } else requested
            val record = SavedCollection(
                id = id,
                title = target.title,
                subtitle = target.subtitle,
                // Once the remote cover has been cached, do not replace it with
                // the YouTube URL when the same collection is downloaded again.
                thumbnailUrl = existing?.thumbnailUrl?.takeIf(::isLocalArtwork)
                    ?: target.thumbnailUrl
                    ?: existing?.thumbnailUrl,
                playlist = target.playlist,
                // A release fetched in pages can be downloaded twice from two
                // different depths of the same page, so the two asks are merged
                // rather than the second replacing the first — but the new order
                // leads, since it is the one just seen on screen.
                videoIds = requested,
                observedVideoIds = if (offline == requested) emptyList() else offline,
                playlistRemovals = existing?.playlistRemovals.orEmpty(),
            )
            current + (id to record)
        }
    }

    /** Match YouTube's two spellings without changing the already persisted identity. */
    internal fun collectionIdFor(
        browseId: String,
        records: Map<String, SavedCollection> = _collections.value,
    ): String? = browseId.takeIf { it in records }
        ?: playlistRecordIds(browseId).firstOrNull { records[it]?.playlist == true }

    private fun playlistRecordIds(browseId: String): List<String> {
        if (':' in browseId) return listOf(browseId)
        val bareId = browseId.removePrefix("VL")
        return listOf(bareId, "VL$bareId")
    }

    /**
     * Record membership already learned from a playlist's own page or a confirmed add.
     * A listing may be a prefix: keep unseen IDs, including previously saved tracks.
     * Keep this separate from download requests so PlaylistSync can still fetch new tracks.
     */
    internal fun observePlaylistSongs(browseId: String, songs: List<Song>, append: Boolean = false) {
        if (songs.isEmpty() || _collections.value.isEmpty()) return
        recordCollections { current ->
            val records = playlistRecordIds(browseId).mapNotNull { current[it]?.takeIf { it.playlist } }
            if (records.isEmpty()) return@recordCollections current
            val ids = songs.map { it.videoId }
            records.fold(current) { updated, existing ->
                val previous = existing.recordedOrder
                val ordered = (if (append) previous + ids else ids + previous).distinct()
                if (ordered == previous) updated
                else updated + (existing.id to existing.copy(observedVideoIds = ordered))
            }
        }
    }

    internal class PlaylistRemovalRequest(val playlistId: String, val videoId: String, val occurrence: String)

    // Only in-flight requests, guarded by collectionLock. An ambiguous or different add invalidates absence proof.
    private val activePlaylistRemovals = mutableSetOf<PlaylistRemovalRequest>()

    internal fun beginPlaylistRemoval(browseId: String, videoId: String, occurrence: String): PlaylistRemovalRequest =
        synchronized(collectionLock) {
            PlaylistRemovalRequest(browseId.removePrefix("VL"), videoId, occurrence).also { activePlaylistRemovals.add(it) }
        }

    internal fun endPlaylistRemoval(request: PlaylistRemovalRequest) {
        synchronized(collectionLock) { activePlaylistRemovals.remove(request) }
    }

    /** Acknowledgment records the exact occurrence, even if an overlapping add bars hiding. */
    internal fun notePlaylistRemoval(request: PlaylistRemovalRequest): Map<String, PlaylistRemoval> {
        val videoId = request.videoId
        val pending = mutableMapOf<String, PlaylistRemoval>()
        recordCollections { current ->
            playlistRecordIds(request.playlistId).fold(current) { updated, id ->
                val record = current[id]?.takeIf { it.playlist && videoId in it.recordedOrder } ?: return@fold updated
                val old = record.playlistRemovals[videoId] ?: PlaylistRemoval()
                val edit = old.copy(occurrences = old.occurrences + request.occurrence, revision = old.revision + 1)
                if (request in activePlaylistRemovals) pending[id] = edit
                updated + (id to record.copy(playlistRemovals = record.playlistRemovals + (videoId to edit)))
            }
        }
        return pending
    }

    /** Absence changes display membership only, not the file or its download history. */
    internal fun hideRemovedPlaylistSong(
        request: PlaylistRemovalRequest, pending: Map<String, PlaylistRemoval>, entries: Map<String, String>?,
    ) {
        val videoId = request.videoId
        if (entries == null) return
        // A complete read can still echo the exact row this edit just removed.
        // A different occurrence of the song (or a conflicting ID) is not that echo.
        if (entries[request.occurrence]?.let { it != videoId } == true ||
            entries.any { (occurrence, id) -> occurrence != request.occurrence && id == videoId }
        ) return
        recordCollections { current ->
            if (request !in activePlaylistRemovals) return@recordCollections current
            pending.entries.fold(current) { updated, (id, edit) ->
                val record = current[id] ?: return@fold updated
                if (record.playlistRemovals[videoId] !== edit || edit.hidden ||
                    edit.occurrences.any { it != request.occurrence && it in entries }
                ) return@fold updated
                updated + (id to record.copy(playlistRemovals = record.playlistRemovals + (videoId to edit.copy(hidden = true))))
            }
        }
    }

    /** Only a successful add with a new occurrence ID can undo verified suppression. */
    internal fun notePlaylistAdditions(browseId: String, songs: List<Song>, addedOccurrences: Map<String, String>) {
        recordCollections { current ->
            val playlistId = browseId.removePrefix("VL")
            activePlaylistRemovals.removeAll { request ->
                request.playlistId == playlistId && addedOccurrences[request.videoId] != request.occurrence &&
                    songs.any { it.videoId == request.videoId }
            }
            playlistRecordIds(browseId).fold(current) { updated, id ->
                val record = current[id]?.takeIf { it.playlist } ?: return@fold updated
                val removals = songs.fold(record.playlistRemovals) add@{ edits, song ->
                    val edit = edits[song.videoId] ?: return@add edits
                    val occurrence = addedOccurrences[song.videoId]?.takeIf { it.isNotBlank() }
                    if (occurrence != null && occurrence in edit.occurrences) edits
                    else edits + (song.videoId to edit.copy(hidden = edit.hidden && occurrence == null, revision = edit.revision + 1))
                }
                if (removals === record.playlistRemovals) updated
                else updated + (id to record.copy(playlistRemovals = removals))
            }
        }
    }

    /** Replace a collection's remote artwork URL with its durable local copy. */
    fun rememberCollectionArtwork(id: String, thumbnailUrl: String) {
        recordCollections { current ->
            val key = collectionIdFor(id, current) ?: return@recordCollections current
            val existing = current[key] ?: return@recordCollections current
            if (existing.thumbnailUrl == thumbnailUrl) current
            else current + (key to existing.copy(thumbnailUrl = thumbnailUrl))
        }
    }

    private fun isLocalArtwork(url: String): Boolean =
        url.startsWith("file:") || url.startsWith("content:")

    /** Drop a release from the record without touching the files under it. */
    fun forgetCollection(id: String) {
        if (id !in _collections.value) return
        recordCollections { it - id }
    }

    /**
     * Delete every file downloaded for release [id] and drop the record of it.
     *
     * The counterpart to [forgetCollection]: that one is for a record whose
     * files are already gone, this one is what actually takes them off the
     * device — the "delete download" a whole album or playlist card offers,
     * where a single track only ever offers [delete].
     *
     * A file another downloaded release also lists stays, since deleting it
     * would take it out of that release as well.
     */
    suspend fun deleteCollection(context: Context, id: String): Boolean {
        // Deleting the liked songs while they are kept downloaded would have
        // the next check fetch every one of them again. Taking them off the
        // device says the listener no longer wants that, so it ends here.
        if (id in playlistRecordIds(com.music.bitchord.data.YtMusicRepository.LIKED_MUSIC)) {
            AppSettings.setDownloadLikedSongs(false)
        }
        var any = false
        tracksOnlyIn(id, _collections.value, _saved.value)
            .forEach { videoId -> if (delete(context, videoId)) any = true }
        forgetCollection(id)
        return any
    }

    /**
     * The tracks requested with release [id] whose file no other release lists.
     * Observation alone does not make a separately downloaded file this release's to delete.
     *
     * Compared by file as well as by id, because one file answers to two ids
     * when a music video was swapped for its catalogue track — see [remember].
     */
    internal fun tracksOnlyIn(
        id: String,
        collections: Map<String, SavedCollection>,
        saved: Map<String, String>,
    ): List<String> {
        val record = collections[id] ?: return emptyList()
        val others = collections.values.filter { it.id != id }.flatMapTo(HashSet()) { it.recordedOrder }
        val otherFiles = others.mapNotNullTo(HashSet()) { saved[it] }
        return record.videoIds.filter { it !in others && saved[it] !in otherFiles }
    }

    /**
     * How one downloaded playlist is addressed as a page of its own.
     *
     * Under `local:` deliberately: that prefix is how the rest of the app asks
     * "is this already on the device?", and it is what keeps the download button
     * off such a page's header and out of its menu. What it must not be taken
     * for is one of the two device *folders* — `local:downloads` and `local:all`
     * open the tabbed Songs / Artists / Albums view, and this opens a plain
     * track listing — so it gets a segment of its own rather than an id in the
     * same namespace.
     *
     * Built for playlists, which is why the word is in the prefix: a playlist's
     * tracks are off forty different releases and no tag on any of them names
     * it, so it is the one that needs a page. A downloaded album opens through
     * it as well, from its card on the Library's On Device shelf — the record
     * is the same either way — though the Albums tab still groups one up on
     * its own.
     */
    const val PLAYLIST_PREFIX = "local:playlist:"

    /** The page id for the release recorded under [id]. */
    fun pageIdFor(id: String): String = PLAYLIST_PREFIX + id

    /** The release [pageIdFor] built [browseId] from, or null if it didn't. */
    fun recordIdOf(browseId: String): String? =
        browseId.removePrefix(PLAYLIST_PREFIX).takeIf { it != browseId && it.isNotEmpty() && !it.startsWith("sp_local_") }

    /**
     * The playlists and albums downloaded whole, in name order, without their
     * tracks.
     *
     * What the Library page's On Device shelf draws a card from. Unlike
     * [collectionsAmong] there is no track list here to prune against — that
     * page never reads the folder — so this prunes against [onDisk] instead,
     * which drops a playlist once the last file recorded for it has been deleted
     * *through this app* and keeps the rest. That is the same claim [saved] makes
     * everywhere else, and opening the card is what settles it either way.
     *
     * It is also what keeps a playlist off the shelf between the tap that queues
     * it and the first track landing: [rememberCollection] writes the record at
     * the tap, and a playlist with nothing downloaded yet is not on the device.
     *
     * Each result carries just the available track IDs, skipping aliases of the same file.
     */
    fun savedReleases(onDisk: Map<String, String> = _saved.value): List<SavedCollection> {
        if (_collections.value.isEmpty()) return emptyList()
        return _collections.value.values
            .mapNotNull { record ->
                val seenUris = HashSet<String>()
                val ids = record.offlineOrder.filter { id -> onDisk[id]?.let(seenUris::add) == true }
                if (ids.isEmpty()) null else record.copy(videoIds = ids, observedVideoIds = emptyList(), playlistRemovals = emptyMap())
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /**
     * The releases at least one of [songs] belongs to, each with its own tracks
     * picked out of that list.
     *
     * Given the page's own songs rather than reading the disk itself, because
     * the page has already done that work — every row in it is a file that was
     * there when it was taken — and a release is only worth drawing for the
     * tracks that survived. A release whose files have all been deleted from a
     * file manager therefore disappears from the page without anything having to
     * notice it went.
     *
     * The lookup goes through [saved] as well as by id because one file answers
     * to two of them: a music video is swapped for its catalogue track on the
     * way down (see [remember]) and the page keeps whichever of the pair it
     * listed first, which is not necessarily the id the release named.
     */
    fun collectionsAmong(songs: List<Song>): List<DownloadedCollection> {
        if (songs.isEmpty() || _collections.value.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.videoId }
        val byUri = songs.mapNotNull { song -> song.localUri?.let { it to song } }.toMap()
        val uris = _saved.value
        return _collections.value.values
            .mapNotNull { record ->
                val tracks = record.offlineOrder
                    .mapNotNull { id -> byId[id] ?: uris[id]?.let(byUri::get) }
                    .distinctBy { it.localUri ?: it.videoId }
                if (tracks.isEmpty()) {
                    null
                } else {
                    DownloadedCollection(
                        id = record.id,
                        title = record.title,
                        subtitle = record.subtitle,
                        thumbnailUrl = record.thumbnailUrl ?: tracks.firstNotNullOfOrNull { it.thumbnailUrl },
                        playlist = record.playlist,
                        songs = tracks,
                    )
                }
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun recordCollections(update: (Map<String, SavedCollection>) -> Map<String, SavedCollection>) {
        synchronized(collectionLock) {
            val before = _collections.value
            val map = update(before)
            if (map === before) return
            _collections.value = map
            if (::prefs.isInitialized) {
                prefs.edit()
                    .putString(KEY_SAVED_COLLECTIONS, json.encodeToString(collectionSerializer, map))
                    .apply()
            }
        }
    }

    private val collectionLock = Any()

    /**
     * Record one file under every id it could be asked about.
     *
     * [asked] is the row the user tapped and [fetched] is what was actually
     * downloaded, and for a music video those are two different tracks. Filing
     * it under both is what lets the same song, found later through search,
     * still know it is already on the device. A stale id costs nothing: the
     * verification in [savedUri] prunes whichever one stops resolving.
     */
    private fun remember(
        asked: Song,
        fetched: Song,
        uri: Uri,
        downloadFormat: String? = null,
        artworkUri: String? = null,
    ) {
        val ids = setOf(asked.videoId, fetched.videoId)
        // MediaStore supplies this for exported downloads, but app-private and
        // legacy file:// downloads never pass through that index. Keep the
        // creation time in our own record so "Date added" remains stable if a
        // file is subsequently retagged or otherwise modified. An adopted file
        // predating this field falls back to its last-modified time.
        val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
            ?.path
            ?.let(::File)
            ?.lastModified()
            ?.takeIf { it > 0 }
        val existingAdded = ids.firstNotNullOfOrNull { _savedMetadata.value[it]?.dateAddedSeconds }
        val dateAddedSeconds = resolvedDownloadDates(existingAdded, fileModifiedMillis).first
            ?: System.currentTimeMillis() / 1_000
        // HLS packages cannot carry MP4 tags. Point the app's own metadata at
        // the cover saved beside their playlist so Downloads remains fully
        // offline even though another player cannot open that package.
        val savedArtwork = uri.takeIf { it.scheme == "file" && it.lastPathSegment == "playlist.m3u8" }
            ?.path?.let(::File)?.parentFile
            ?.listFiles()?.firstOrNull { it.nameWithoutExtension == "cover" }
            ?.let(Uri::fromFile)?.toString()
        // Either row may be the one that knew the release: a music video is
        // swapped for the catalogue track before this, and it is the catalogue
        // row that usually carries the album — but a search hit tapped directly
        // is both, and an album page's rows are neither.
        val album = fetched.albumName?.takeIf { it.isNotBlank() }
            ?: asked.albumName?.takeIf { it.isNotBlank() }
        val metaAsked = SavedSongMetadata(
            videoId = asked.videoId,
            title = asked.title,
            artist = asked.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: asked.thumbnailUrl,
            durationText = asked.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        val metaFetched = SavedSongMetadata(
            videoId = fetched.videoId,
            title = fetched.title,
            artist = fetched.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: fetched.thumbnailUrl,
            durationText = fetched.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        record(
            saved = { it + ids.associateWith { id -> uri.toString() } },
            meta = {
                it + mapOf(asked.videoId to metaAsked, fetched.videoId to metaFetched)
            },
        )
    }

    /**
     * Apply [saved] and [meta] to the two records and write the result down.
     *
     * Takes transforms rather than finished maps because several downloads
     * finish at once now, and "read the map, add my track, store it back" run
     * from two threads loses one of the two tracks. Serialize the transforms
     * with the write so an older snapshot cannot overwrite a newer one on disk.
     */
    private fun record(
        saved: (Map<String, String>) -> Map<String, String>,
        meta: (Map<String, SavedSongMetadata>) -> Map<String, SavedSongMetadata>,
    ) {
        synchronized(recordLock) {
            val metaMap = _savedMetadata.updateAndGet(meta)
            val savedMap = _saved.updateAndGet(saved)
            if (!::prefs.isInitialized) return
            prefs.edit()
                .putString(KEY_SAVED, json.encodeToString(serializer, savedMap))
                .putString(KEY_SAVED_METADATA, json.encodeToString(metadataSerializer, metaMap))
                .apply()
        }
    }

    private val recordLock = Any()

    /** Returns all downloaded songs whose files still exist on disk. */
    suspend fun getDownloadedSongs(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val metaMap = _savedMetadata.value
        val result = mutableListOf<Song>()
        val seenUris = mutableSetOf<String>()
        val migratedAddedByUri = mutableMapOf<String, Long>()
        val migratedFormatByUri = mutableMapOf<String, String>()

        for ((_, meta) in metaMap) {
            // A downloaded music video and the catalogue track it resolved to
            // are deliberately recorded as two ids for one file. Verify and
            // materialise that file once, not once per alias.
            if (!seenUris.add(meta.uri)) continue
            val uri = meta.uri.toUri()
            if (DownloadStore.exists(context, uri)) {
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                if (meta.dateAddedSeconds == null && dateAddedSeconds != null) {
                    migratedAddedByUri[meta.uri] = dateAddedSeconds
                }
                val downloadFormat = meta.downloadFormat
                    ?: legacyYoutubeDownloadBadge(context, uri)?.also {
                        migratedFormatByUri[meta.uri] = it
                    }
                result.add(
                    Song(
                        videoId = meta.videoId,
                        title = meta.title,
                        artist = meta.artist,
                        thumbnailUrl = meta.thumbnailUrl,
                        durationText = meta.durationText,
                        albumName = meta.albumName,
                        localUri = meta.uri,
                        downloadFormat = downloadFormat,
                        localDateAddedSeconds = dateAddedSeconds,
                        localDateModifiedSeconds = dateModifiedSeconds,
                    )
                )
            } else {
                // Clear every id for the shared file. Leaving its second alias
                // behind would make a later menu claim the missing download
                // still exists.
                metaMap.filterValues { it.uri == meta.uri }.keys.forEach(::forget)
            }
        }
        if (migratedAddedByUri.isNotEmpty() || migratedFormatByUri.isNotEmpty()) {
            record(
                saved = { it },
                meta = { current ->
                    current.mapValues { (_, saved) ->
                        saved.copy(
                            dateAddedSeconds = saved.dateAddedSeconds
                                ?: migratedAddedByUri[saved.uri],
                            downloadFormat = saved.downloadFormat
                                ?: migratedFormatByUri[saved.uri],
                        )
                    }
                },
            )
        }
        result
    }

    /**
     * Returns the available files for one downloaded collection, in its saved
     * running order.
     *
     * Opening one downloaded playlist used to call [getDownloadedSongs] and
     * then build every saved collection merely to discard all but this one.
     * That makes the cost of opening a ten-track playlist proportional to the
     * listener's entire Downloads folder, including a ContentResolver open for
     * every recorded id.  The collection record already says exactly which
     * files can belong here, so only those files need to be verified.
     */
    suspend fun getCollectionSongs(context: Context, collectionId: String): List<Song> =
        withContext(Dispatchers.IO) {
            val record = _collections.value[collectionId] ?: return@withContext emptyList()
            val metadata = _savedMetadata.value
            val saved = _saved.value
            val metadataByUri = metadata.values.associateBy { it.uri }
            val seenUris = HashSet<String>()

            record.offlineOrder.mapNotNull { videoId ->
                val uriString = saved[videoId] ?: metadata[videoId]?.uri ?: return@mapNotNull null
                if (!seenUris.add(uriString)) return@mapNotNull null
                val uri = uriString.toUri()
                if (!DownloadStore.exists(context, uri)) {
                    // This also runs during membership refresh. An unreadable
                    // provider URI must not erase any download aliases.
                    if (isConfirmedMissingFile(uri)) forgetFile(uriString)
                    return@mapNotNull null
                }

                val meta = metadata[videoId] ?: metadataByUri[uriString] ?: return@mapNotNull null
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                Song(
                    videoId = videoId,
                    title = meta.title,
                    artist = meta.artist,
                    thumbnailUrl = meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = uriString,
                    downloadFormat = meta.downloadFormat ?: legacyYoutubeDownloadBadge(context, uri),
                    localDateAddedSeconds = dateAddedSeconds,
                    localDateModifiedSeconds = dateModifiedSeconds,
                )
            }
        }

    /**
     * The offline package directories the records point at.
     *
     * A saved uri for an HLS or DASH download is `…/offline-hls/<name>/playlist.m3u8`,
     * and its `<name>` is what must survive reclamation. Extracted from the
     * record rather than from the manifests, because the record is the only
     * thing that says a package is still wanted.
     */
    internal fun referencedPackageNames(saved: Map<String, String> = _saved.value): Set<String> {
        val names = HashSet<String>()
        for (uri in saved.values) {
            if (!uri.endsWith("/playlist.m3u8")) continue
            val name = uri.substringBeforeLast('/').substringAfterLast('/')
            if (name.isNotEmpty()) names += name
        }
        return names
    }

    /**
     * Delete packages nothing points at; see [DownloadStore.orphanedPackages].
     *
     * Touches the filesystem, so it is called from a background thread at
     * startup rather than from [init], which runs on the main thread.
     */
    internal suspend fun reclaimOrphanedPackages(context: Context) = withContext(Dispatchers.IO) {
        runCatching { DownloadStore.reclaimOrphanedPackages(context, referencedPackageNames()) }
            .onFailure { Log.w(TAG, "could not reclaim orphaned download packages: ${it.message}") }
        Unit
    }

    /** Artwork sidecars the track and collection records still name. */
    internal fun referencedArtworkNames(
        metadata: Map<String, SavedSongMetadata> = _savedMetadata.value,
        collections: Map<String, SavedCollection> = _collections.value,
    ): Set<String> = (metadata.values.mapNotNull { it.thumbnailUrl } +
        collections.values.mapNotNull { it.thumbnailUrl })
        .asSequence()
        .filter { it.startsWith("file:") }
        .map { it.substringAfterLast('/') }
        .filter { it.isNotBlank() }
        .toSet()

    internal suspend fun reclaimOrphanedArtwork(context: Context) = withContext(Dispatchers.IO) {
        runCatching { MediaTagger.reclaimOrphanedArtwork(context, referencedArtworkNames()) }
            .onFailure { Log.w(TAG, "could not reclaim orphaned artwork: ${it.message}") }
        Unit
    }

    private fun String.toUri(): Uri = Uri.parse(this)

    // ---- Driven by DownloadService -----------------------------------------

    /**
     * The next track to fetch, or null when the queue is empty.
     *
     * Claims it as running under the same lock that removed it, so there is no
     * instant where a track is in neither the queue nor the running slot and a
     * [cancel] for it would quietly do nothing.
     */
    internal fun takeNext(): Song? = synchronized(lock) {
        val entry = pending.entries.firstOrNull() ?: return null
        pending.remove(entry.key)
        running[entry.key] = null
        entry.value
    }

    /** Attach the job fetching [videoId], unless it has been cancelled meanwhile. */
    internal fun onRunning(videoId: String, job: Job) {
        val cancelled = synchronized(lock) {
            if (videoId !in running) return@synchronized true
            running[videoId] = job
            false
        }
        if (cancelled) job.cancel()
    }

    /** [videoId] is finished, one way or another, and no longer holds a worker. */
    internal fun onIdle(videoId: String) {
        synchronized(lock) { running.remove(videoId) }
    }

    /** Whether anything is still queued or in flight — see [DownloadService]'s workers. */
    internal fun busy(): Boolean = synchronized(lock) { pending.isNotEmpty() || running.isNotEmpty() }

    /**
     * The service is gone, so nothing is running any more.
     *
     * Distinct from [onIdle], which is one worker reporting one finished track.
     * This is the whole drain going away at once — every claim in [running] is
     * void, and leaving one behind would have [enqueue] refuse that track
     * forever as already in flight.
     *
     * A track with a durable job is put back in the queue rather than declared
     * failed: a service can be destroyed by the system while the process stays
     * alive, and until the platform takes the process too the next start must
     * be able to drain that work. Its row stays queued and recovery is
     * scheduled; discarding the journal here would make a normal shutdown
     * indistinguishable from a completed download. Work without a durable job
     * (see [downloadNow]) has nowhere to be restored from and is reported as
     * interrupted as before.
     */
    internal fun onStopped(context: Context) {
        val (recoverable, abandoned) = synchronized(lock) {
            val ids = LinkedHashSet(pending.keys)
            ids += running.keys
            pending.clear()
            running.clear()
            // Restore the queue in the journal's order. pendingJobs is a
            // LinkedHashMap and survives both this call and process death, so
            // the restarted drain picks up where this one stopped rather than
            // in whatever order the old workers happened to be holding.
            val durable = recoverableDownloads(ids, pendingJobs)
            durable.forEach { job -> pending[job.videoId] = job.toSong() }
            durable to (ids - durable.map { it.videoId }.toSet())
        }
        if (recoverable.isNotEmpty()) {
            recoverable.forEach { job ->
                _active.update { it + (job.videoId to DownloadState.Queued) }
                DownloadSession.queued(job.toSong(), job.from)
            }
            scheduleRecovery(context.applicationContext)
            Log.d(TAG, "kept ${recoverable.size} interrupted download(s) for recovery")
        }
        abandoned.forEach { fail(it, "Download stopped — tap to retry") }
    }

    /**
     * Fetch one track, start to finish.
     *
     * Two halves, and the split is what lets a queue go at any speed: [prepare]
     * decides where the bytes come from and [transfer] moves them. Everything
     * that can go wrong past the point of reserving a destination has to
     * unreserve it — a cancelled or failed download must not leave a partial
     * file behind pretending to be a whole one, which is what
     * [DownloadStore.Pending] exists to make hard to get wrong.
     *
     * Pinned to [Dispatchers.IO] here rather than trusted to arrive on it.
     * Resolving a stream blocks on HTTP and runs YouTube's player JavaScript
     * through Rhino, and [DownloadService] drives this from a main-thread scope
     * so its notification work stays where it belongs — inheriting that would
     * put every network call in the resolve on the main thread, where they
     * don't fail loudly so much as fail *uniformly*: `NetworkOnMainThreadException`
     * is caught by the same per-client `runCatching` that exists to tolerate a
     * client being turned away, so every client appears to be refused and the
     * whole thing reads as a network outage.
     *
     * Several of these run at once — see [DownloadService]. Nothing in here is
     * shared between them but the two state flows, and both are written through
     * atomic updates for exactly that reason.
     */
    internal suspend fun run(context: Context, song: Song) = withContext(Dispatchers.IO) {
        val id = song.videoId
        // Set before the lookup, not after it. Resolving where a lossless track
        // comes from is the long part of a download, and leaving the row on
        // "Queued" for all of it reads as a queue that has stopped rather than
        // one that is working.
        _active.update { it + (id to DownloadState.Running(0f)) }
        DownloadSession.running(id, 0f)

        try {
            val plan = prepare(context, song)
            // The manager is showing the row that was tapped, which for a music
            // video is the wrong title and the wrong cover for the file actually
            // being written. Corrected here rather than left to disagree with
            // the notification and with the Downloads page afterwards.
            DownloadSession.retitle(id, plan.track)
            transfer(context, song, plan)
        } catch (e: CancellationException) {
            clear(id)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download failed for $id: ${e.message}", e)
            fail(id, e.friendly())
        }
    }

    /**
     * Everything that has to be known before a byte can be asked for, and
     * nothing that touches the destination.
     *
     * Split out of [run] so it *can* be done ahead of time. Nothing does yet —
     * [DownloadService] still calls it inline, and the overlap that used to be
     * the point of the split is bought by running four workers instead. Kept
     * apart anyway, because the split is what makes the expensive half
     * separately measurable and separately cancellable.
     *
     * On a lossless queue this is the expensive half by a wide margin: a module
     * search fans out across a whole index and then a stream endpoint is
     * opened, tens of seconds against the few the transfer itself takes on a
     * fast connection. Run between transfers, as it used to be, that time was
     * simply the connection standing idle once per track, which is what a long
     * queue spent most of its life doing.
     *
     * Nothing here writes to [_active] or to [DownloadSession]. It may be
     * running for a track that is still queued — or for one that gets cancelled
     * before its turn — and a preparation is not a download.
     */
    internal suspend fun prepare(context: Context, song: Song): Prepared = withContext(Dispatchers.IO) {
        // Downloads preserve the exact item the listener picked. Catalogue
        // matching is a manual playback action and must not silently change a
        // download or its filename.
        val track = song
        // Read once, here, for the whole of this track. Both routes below
        // and the re-resolve inside [Downloader.fetch] have to agree on
        // which rung they are fetching, and re-reading the setting per call
        // would let a change made mid-download splice two renditions into
        // one file.
        val quality = AppSettings.downloadQuality.value

        // Asked before the lookup rather than after it, unlike the check on the
        // route's own filename below. A file already sitting in Music under a
        // lossless extension is the answer to the whole question, and spending
        // a twenty-second module search to arrive at a name we could have
        // guessed is the difference between re-running a 300-track queue in
        // seconds and re-running it in hours. Only the extensions that can only
        // be lossless are worth guessing at: an `.m4a` may be this app's ALAC
        // or its AAC, and adopting the wrong one would quietly answer a request
        // for lossless with a transcode.
        //
        // Asked on every rung, not just Lossless: High keeps an addon's FLAC
        // when nothing lossy beats YouTube (see [SourceResolver.forDownload]),
        // and a FLAC already on disk is the song whatever the setting.
        LOSSLESS_EXTENSIONS.firstNotNullOfOrNull { extension ->
            DownloadStore.existing(context, DownloadStore.fileNameFor(track, extension))
        }?.takeIf { uri -> isOwnedDownload(song.videoId, uri.toString(), _saved.value) }?.let { uri ->
            return@withContext Prepared(song.videoId, track, route = null, alreadyAt = uri)
        }

        // Asked for from the Cached songs folder: the copy already on disk is
        // the answer, if it is whole. See [fromCache].
        if (fromCache.remove(song.videoId)) {
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)?.let { route ->
                Log.d(TAG, "downloading ${song.videoId} from the song cache as .${route.extension}")
                return@withContext Prepared(song.videoId, track, route = route, alreadyAt = null)
            }
        }
        DownloadTestRoute.routeFor(context, track)?.let { route ->
            return@withContext Prepared(song.videoId, track, route = route, alreadyAt = null)
        }
        val route = try {
            routeFor(context, track, quality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No connection, or nothing would resolve. A complete copy in the
            // song cache is still the song, and better saved than refused.
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)
                ?.also { Log.w(TAG, "${song.videoId} could not be fetched (${e.message}); saving the cached copy") }
                ?: throw e
        }
        Log.d(TAG, "downloading ${song.videoId} as .${route.extension} (${route.describe}, ${quality.label})")
        Prepared(song.videoId, track, route = route, alreadyAt = null)
    }

    /**
     * What [prepare] worked out, ready for a transfer to be run against it.
     *
     * [videoId] rides along so a look-ahead can be checked against the track
     * actually taken off the queue: the two diverge whenever something is
     * cancelled while its route is being resolved, and a plan applied to the
     * wrong track would write one song's bytes under another's name.
     */
    internal class Prepared(
        val videoId: String,
        /** The catalogue track behind the row, which may not be the row. */
        val track: Song,
        /** Null when [alreadyAt] answered the question instead. */
        val route: Route?,
        /** A file already in Music that is this download, if there is one. */
        val alreadyAt: Uri?,
    )

    /**
     * Fetch the bytes [plan] points at and publish them.
     *
     * Owns the destination from end to end: every exit out of here either
     * commits or aborts, so a caller is free to call it a second time with a
     * freshly resolved plan without the first attempt leaving anything behind.
     */
    /**
     * How many bytes apart the mid-transfer storage check runs.
     *
     * Frequent enough that a doomed album fails after megabytes rather than
     * gigabytes, rare enough that a `StatFs` per write chunk is not the cost of
     * the download.
     */
    private const val SPACE_RECHECK_BYTES = 8L * 1024 * 1024

    private suspend fun transfer(context: Context, song: Song, plan: Prepared) {
        val id = song.videoId
        val track = plan.track

        // Already there from a previous run the record lost track of — adopt it
        // rather than writing a second copy beside it.
        plan.alreadyAt?.let { uri ->
            remember(song, track, uri)
            DownloadSession.done(id)
            clear(id)
            return
        }
        val route = plan.route ?: error("Nothing to download")

        var pending: DownloadStore.Pending? = null
        var lyrics: Deferred<LyricsTag.Embeddable?>? = null
        var artwork: Deferred<MediaTagger.Artwork?>? = null
        try {
            coroutineScope {
                // Started before the transfer rather than after it, so four lyric
                // services are being raced while the bytes are already moving. Done
                // after the commit instead, every download would pay the slowest of
                // them in dead time — and it is a *suspending* wait, so it would sit
                // in the one stretch of this function that has no way back: past the
                // commit, [pending] is null and a cancellation there would abandon a
                // finished file that nothing has recorded yet. Awaited below while
                // there is still a pending destination to abort.
                //
                // [LyricsTag.forTrack] is contracted not to throw for anything but
                // cancellation, and that contract is load-bearing here: this is a
                // plain child of the scope, so a failure inside it would cancel the
                // download it was only meant to decorate.
                // HLS has no tag container, but its private offline package has
                // sidecars for exactly the same lyrics and full-resolution cover.
                if (route.taggable && (route.offlineHls != null || MediaTagger.carriesTags(route.extension))) {
                    lyrics = async { LyricsTag.forTrack(track) }
                    artwork = async { MediaTagger.artworkFor(context, track) }
                }

                val name = DownloadStore.fileNameFor(track, route.extension)
                val alreadyThere = DownloadStore.existing(context, name)
                if (alreadyThere != null && isOwnedDownload(id, alreadyThere.toString(), _saved.value)) {
                    // Only this song's own earlier file may be adopted. Two
                    // different recordings can sanitise to the same name.
                    Log.d(TAG, "$name is already in Music; adopting it")
                    remember(song, track, alreadyThere)
                    DownloadSession.done(id)
                    clear(id)
                    return@coroutineScope
                }

                val manifest = route.offlineHls
                if (manifest != null) {
                    val onSegment: (Long, Long) -> Unit = { written, total ->
                        val fraction = written.toFloat() / total
                        _active.update { it + (id to DownloadState.Running(fraction)) }
                        DownloadSession.running(id, fraction)
                    }
                    val savedUri = if (manifest.dash) {
                        OfflineDash.save(
                            context = context,
                            id = id,
                            url = manifest.url,
                            headers = manifest.headers,
                            onProgress = onSegment,
                            lyrics = lyrics?.await(),
                            artwork = artwork?.await(),
                        )
                    } else {
                        OfflineHls.save(
                            context = context,
                            id = id,
                            url = manifest.url,
                            headers = manifest.headers,
                            onProgress = onSegment,
                            lyrics = lyrics?.await(),
                            artwork = artwork?.await(),
                        )
                    }
                    remember(song, track, savedUri, route.downloadFormat)
                    DownloadSession.done(id)
                    clear(id)
                    Log.d(TAG, "saved offline ${if (manifest.dash) "DASH" else "HLS"} package for $name")
                    return@coroutineScope
                }

                // Reservation and allocation happen together, so two workers
                // finishing the same artist/title cannot choose one name.
                val destination = DownloadStore.reserveAndBegin(context, name, route.mimeType)
                pending = destination
                destination.openStream().use { sink ->
                    var checkedAt = 0L
                    route.write(sink) { written, total ->
                        val fraction = written.toFloat() / total
                        _active.update { it + (id to DownloadState.Running(fraction)) }
                        DownloadSession.running(id, fraction)
                        // The length is known here, so the remainder is exact
                        // rather than estimated: this is the one place a doomed
                        // transfer can be stopped with a real number to report.
                        if (written - checkedAt >= SPACE_RECHECK_BYTES) {
                            checkedAt = written
                            DownloadStore.requireTransferSpace(
                                context,
                                (total - written).takeIf { it > 0 },
                            )
                        }
                    }
                }
                val words = lyrics?.await()
                val cover = artwork?.await()
                // Publish only after metadata is part of the file. This keeps
                // concurrent album workers from exposing untagged tracks.
                MediaTagger.embed(context, destination.tagUri, track, route.extension, words, cover)
                val artworkUri = MediaTagger.persistArtwork(context, track.thumbnailUrl, cover)
                val savedUri = destination.commit()
                pending = null
                remember(song, track, savedUri, route.downloadFormat, artworkUri)
                DownloadSession.done(id)
                clear(id)
                Log.d(TAG, "saved $name")
            }
        } catch (e: Throwable) {
            pending?.abort()
            throw e
        } finally {
            // Every exit needs this, not just the failing ones: the adopt-it
            // path above returns with the lookup still in flight, and
            // [coroutineScope] does not return while a child of it is running —
            // so an unwaited job would hold the whole queue up for the length of
            // a lyrics search per already-downloaded track.
            lyrics?.cancel()
            artwork?.cancel()
        }
    }

    /**
     * One resolved download: what to call the file, what to tell the store it
     * is, and how to fill it.
     *
     * Exists so [run] has one linear body rather than two nearly-identical
     * ones. Everything after the bytes are chosen — the duplicate check, the
     * pending row, the commit, the tagging, the abort on failure — is the same
     * work whichever server the audio came from, and the two routes differ only
     * in these four answers.
     */
    internal class Route(
        val extension: String,
        val mimeType: String,
        /** For the log line, so a download's provenance is on the record. */
        val describe: String,
        /** Short premium-rendition badge shown only in BitChord's Downloads list. */
        val downloadFormat: String? = null,
        val taggable: Boolean = true,
        val offlineHls: Manifest? = null,
        val write: suspend (OutputStream, (written: Long, total: Long) -> Unit) -> Unit,
    )

    /**
     * A stream that arrived as an index rather than as audio, and which of the
     * two index formats it is. Both are saved into the same offline package —
     * see [OfflineDash] — so [dash] only decides who does the parsing.
     */
    internal class Manifest(
        val url: String,
        val headers: Map<String, String>,
        val dash: Boolean = false,
    )

    /**
     * Where this download's bytes are coming from.
     *
     * A row picked from a source — the Addons search, or anything queued from
     * one — is fetched from that source first, as the row it is. Everything
     * else, and a row whose source has nothing, is matched by title across the
     * configured sources, and YouTube is what happens when none of them can
     * serve it — see [SourceResolver.forDownload] for what "can" means, which
     * is narrower here than it is for playback.
     *
     * Never YouTube for a source row, though. Its id is not a video id, so the
     * resolve could only fail — and before this, that failure was what saved
     * the playback cache's copy in its place, whatever that happened to be.
     *
     * @param quality read once by the caller and passed down, so that a setting
     *   changed while this track is in the queue applies to the next one rather
     *   than to the middle of this one. [Downloader.fetch] resolves again after
     *   a mid-download refusal and has to ask for the same rung it started on.
     */
    private suspend fun routeFor(context: Context, track: Song, quality: DownloadQuality): Route {
        val row = SourceRegistry.parseTrackKey(track.videoId)
        row?.let { (configId, trackId) ->
            fromRow(track, configId, trackId, quality)?.let { kept ->
                sourceRoute(context, track, kept)?.let { return it }
            }
        }
        fromSources(track, quality)?.let { kept ->
            sourceRoute(context, track, kept)?.let { return it }
        }
        if (row != null) {
            val name = SourceRegistry.config(row.first)?.displayName ?: "its source"
            error("Couldn't download this song from $name — check that it's still connected")
        }
        // MediaStore.Audio refuses audio/webm on affected Android versions.
        // Keep Opus for app-private downloads, but pin exported downloads to
        // AAC-in-MP4 for both the initial resolve and any mid-transfer retry.
        val requireM4a = AppSettings.exportDownloads.value
        val stream = StreamResolver.resolveForDownload(track.videoId, quality.maxKbps, requireM4a)
        return Route(
            extension = stream.downloadExtension,
            mimeType = stream.downloadMimeType,
            describe = "${stream.kbps}kbps ${stream.mimeType}",
            downloadFormat = youtubeDownloadBadge(stream.downloadExtension, stream.kbps),
            write = { sink, onProgress ->
                Downloader.fetch(track.videoId, stream, quality.maxKbps, requireM4a, sink, onProgress)
            },
        )
    }

    /**
     * A source's stream, with what [Downloader.probe] found at the end of it.
     *
     * The two travel together because the probe is what names the file. Read
     * off the source's own label instead, a manifest was written into
     * something called `.flac` — which is what a `.mpd` did until [OfflineDash]
     * existed, and what the reference addon's extensionless HLS still did.
     */
    private class Kept(val stream: SourceStream, val probe: Downloader.Probe)

    /** How to write [kept], or null when it can't be filed where downloads go. */
    private fun sourceRoute(context: Context, track: Song, kept: Kept): Route? {
        val stream = kept.stream
        return when (val probe = kept.probe) {
            is Downloader.Probe.File -> Route(
                extension = probe.container.extension,
                mimeType = probe.container.mimeType,
                describe = stream.format.summary,
                downloadFormat = stream.format.downloadBadge(),
                write = { sink, onProgress ->
                    Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                },
            )
            is Downloader.Probe.Manifest -> {
                val dash = probe.dash
                val assembled = DownloadStore.storable(stream.format.codec)
                    ?.takeIf { it.extension in ManifestFile.EXTENSIONS }
                when {
                    // A manifest's segments are joined back into one ordinary
                    // file — see [ManifestFile] — exported or not, so a lossless
                    // download is a `.flac` wherever it lands. Exports used to
                    // decline manifests instead, which meant YouTube: Tidal
                    // serves every lossless tier as a manifest, so an exporting
                    // user heard FLAC and saved 131kbps AAC.
                    assembled != null -> Route(
                        extension = assembled.extension,
                        mimeType = assembled.mimeType,
                        describe = "${stream.format.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                        downloadFormat = stream.format.downloadBadge(),
                        write = { sink, onProgress ->
                            ManifestFile.write(
                                context.cacheDir, stream.url, stream.headers, dash,
                                assembled.extension, sink, onProgress,
                            )
                        },
                    )
                    // Only a codec the assembler can't file gets this far, and
                    // [keepable] has already kept it out of an export.
                    AppSettings.exportDownloads.value -> {
                        Log.d(TAG, "can't export a ${stream.format.summary} manifest for ${track.videoId}")
                        null
                    }
                    // DASH is saved *as* HLS — see [OfflineDash] for why — so
                    // both kinds land as the same package and are named for
                    // what was written rather than for what was fetched.
                    else -> Route(
                        extension = "m3u8",
                        mimeType = "application/vnd.apple.mpegurl",
                        describe = stream.format.summary,
                        downloadFormat = offlinePackageBadge(dash),
                        offlineHls = Manifest(stream.url, stream.headers, dash = dash),
                        write = { sink, onProgress ->
                            Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                        },
                    )
                }
            }
        }
    }

    /**
     * A route that copies [copy] out of the song cache instead of fetching
     * anything, or null when it cannot be filed where downloads go: exported
     * downloads are pinned away from WebM for the same MediaStore reason
     * [routeFor] gives.
     */
    private fun cachedRoute(copy: AudioCache.CompleteCopy): Route? {
        if (copy.extension == "webm" && AppSettings.exportDownloads.value) return null
        return Route(
            extension = copy.extension,
            mimeType = copy.mimeType,
            describe = "song cache, ${copy.length} bytes",
            downloadFormat = if (copy.extension == "flac") "FLAC" else null,
            write = { sink, onProgress -> AudioCache.copyOut(copy, sink, onProgress) },
        )
    }

    /**
     * The stream to keep for [track] from a configured source, with how to file
     * it — or null, which is not a failure, just YouTube's turn.
     *
     * Usually a bit-exact one; not always. [SourceResolver.forDownload] falls
     * back to the best lossy copy any enabled source holds when nothing has the
     * recording losslessly, and only gives up on the sources entirely when what
     * they offer would not beat YouTube's own AAC. Which of those happened is
     * the resolver's business — from here it is a URL and a codec either way.
     *
     * Bounded, because a module search waits on every backend it has (see
     * `ModuleSource.SEARCH_PATIENT_MS`) and does that once per query the matcher
     * offers. The bound is handed *to* the resolver rather than wrapped round
     * it: wrapped, running out of time threw away every answer already in hand
     * along with the slow one, and a JioSaavn 320 found in the first second
     * went to YouTube's Opus because an addon was still thinking.
     *
     * Whether a candidate can become a file at all is [keepable]'s question,
     * and the resolver asks it of every candidate before one may win — see
     * [SourceResolver.forDownload]'s `keep`.
     *
     * @param quality pinned by [run] for the whole of this track. Passed on to
     *   the resolver rather than left to it, so that the twenty seconds this may
     *   spend searching cannot be a window in which the setting changes and the
     *   two halves of one decision disagree.
     */
    private suspend fun fromSources(track: Song, quality: DownloadQuality): Kept? {
        val target = TrackMatcher.targetOf(track)
        val probes = java.util.concurrent.ConcurrentHashMap<String, Downloader.Probe>()
        // The resolver keeps to [SOURCE_LOOKUP_MS] on its own. This outer bound
        // is only the backstop for a request that ignores cancellation, and
        // landing on it is worth a line in the log, because it means the
        // inner one didn't hold.
        var timedOut = true
        val stream = withTimeoutOrNull(SOURCE_LOOKUP_MS + LOOKUP_BACKSTOP_MS) {
            try {
                SourceResolver.forDownload(
                    target,
                    SourceResolver.requestForDownload(quality),
                    keep = { candidate ->
                        keepable(candidate, target.durationSec)
                            ?.also { probes[it.stream.url] = it.probe }
                            ?.stream
                    },
                    budgetMs = SOURCE_LOOKUP_MS,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "source lookup failed for ${track.videoId}: ${e.message}")
                null
            }.also { timedOut = false }
        }
        if (timedOut) {
            Log.w(TAG, "source lookup for ${track.videoId} overran its own budget; downloading it from YouTube")
        }
        stream ?: return null
        return probes[stream.url]?.let { Kept(stream, it) }
    }

    /**
     * [track] from the source it is a row of, as itself — see
     * [SourceResolver.forDownloadOfRow] — or null to match it elsewhere.
     */
    private suspend fun fromRow(track: Song, configId: String, trackId: String, quality: DownloadQuality): Kept? {
        val stream = try {
            SourceResolver.forDownloadOfRow(
                configId,
                trackId,
                track.sourceQuality,
                SourceResolver.requestForDownload(quality),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "row lookup failed for ${track.videoId}: ${e.message}")
            null
        }
        if (stream == null) {
            Log.d(TAG, "${track.videoId}: its own source has nothing to download; matching it elsewhere")
            return null
        }
        return keepable(stream, TrackMatcher.targetOf(track).durationSec)
    }

    /**
     * [stream] as something a download can keep, described by its bytes — or
     * null when it can't be kept.
     *
     * Three things come out of the probe that the source's label couldn't be
     * trusted with:
     *
     *  - **The container.** An addon's `aac` or `mp3` used to have no file
     *    type to land in at all, so it went to YouTube — while JioSaavn, which
     *    always says `mp4`, never did. That asymmetry was the whole of "with an
     *    addon connected it still downloads JioSaavn or Opus".
     *  - **Whether it is a manifest.** Labels lie about this one in particular;
     *    see [Downloader.probe].
     *  - **A codec and bitrate where the source stated neither.** Playback
     *    accepts an undescribed stream and lets the decoder work it out. A
     *    download has to name the file and judge it against YouTube first, so
     *    the codec comes from the bytes and the bitrate from the file's length
     *    over the track's — marked inferred, as an addon's tier-derived 320 is.
     */
    private suspend fun keepable(stream: SourceStream, durationSec: Int?): Kept? {
        val probe = Downloader.probe(stream.url, stream.headers, stream.format.codec)
        if (probe == null) {
            Log.d(TAG, "${stream.format.summary}: not a file a download can keep; passing")
            return null
        }
        val export = AppSettings.exportDownloads.value
        return when (probe) {
            is Downloader.Probe.Manifest -> {
                val assembles = DownloadStore.storable(stream.format.codec)?.extension in ManifestFile.EXTENSIONS
                if (export && !assembles) {
                    Log.d(TAG, "${stream.format.summary}: a manifest an export can't file; passing")
                    return null
                }
                Kept(stream, probe)
            }
            is Downloader.Probe.File -> {
                val container = probe.container
                // MediaStore.Audio refuses audio/webm on affected Android
                // versions — the same reason YouTube's route pins exports to AAC.
                if (export && container == Downloader.Container.WEBM) {
                    Log.d(TAG, "${stream.format.summary}: WebM can't be exported; passing")
                    return null
                }
                val described = stream.format.copy(
                    codec = container.codec ?: stream.format.codec ?: container.extension,
                )
                val measured = estimatedKbps(probe.totalBytes, stream.durationSec ?: durationSec)
                    ?.takeIf { described.kbps == null && described.isLossless != true }
                val format = if (measured != null) {
                    described.copy(kbps = measured, kbpsInferred = true)
                } else {
                    described
                }
                Kept(stream.copy(format = format), probe)
            }
        }
    }

    /** A file's average bitrate from its size and running time, when both are known. */
    internal fun estimatedKbps(totalBytes: Long?, durationSec: Int?): Int? {
        if (totalBytes == null || durationSec == null || durationSec <= 0) return null
        return (totalBytes * 8 / 1000 / durationSec).toInt().takeIf { it > 0 }
    }

    /** Back to "not downloaded" — used for success, where [saved] takes over, and for cancellation. */
    private fun clear(videoId: String) {
        synchronized(lock) {
            pendingJobs.remove(videoId)
            persistPendingLocked()
        }
        _active.update { it - videoId }
    }

    private fun fail(videoId: String, reason: String) {
        synchronized(lock) {
            pendingJobs.remove(videoId)
            persistPendingLocked()
        }
        _active.update { it + (videoId to DownloadState.Failed(reason)) }
        DownloadSession.failed(videoId, reason)
    }

    /**
     * A failure a user can read. The message on an [error] raised in this
     * package is already written for them; anything else is a network fault
     * with a class name for a message.
     *
     * [IllegalArgumentException] is in here because of one that wasn't: the
     * media store throws it for a MIME type it won't accept, and for a while
     * every download on this device failed that way and reported itself as a
     * connection problem. The message it carries is not written for a user, but
     * `Unsupported MIME type audio/webm` at least sends someone looking in the
     * right direction.
     */
    private fun Exception.friendly(): String = storageFailureMessage(this) ?: when {
        (this is IllegalStateException || this is IllegalArgumentException) &&
            !message.isNullOrBlank() -> message!!
        else -> "Download failed — check your connection"
    }

    /**
     * How long the source lookup may hold a download up before it goes to
     * YouTube regardless.
     *
     * **This has to clear `ModuleSource.SEARCH_PATIENT_MS`, and for a long time
     * it didn't.** It was 20s against a patient window of 25s, which made the
     * arithmetic decide the outcome: [SourceResolver.forDownload] asks every
     * source with `waitForAll = true`, that flag buys each module the full 25s
     * patient window, and this timeout fired five seconds before the window it
     * was waiting on could even close. Every track whose modules were not
     * unusually quick came back null — not "no source has it", but "nobody was
     * asked for long enough" — and null here means YouTube. So a Lossless
     * setting reliably produced YouTube's AAC, and it looked like a bulk-only
     * fault because it *was* one: a single download runs with the engines to
     * itself and lands inside 20s, while four workers sharing three interpreter
     * engines per module (`QuickJsExecutor.ENGINES_PER_MODULE`) do not.
     *
     * Sized off what it actually bounds, therefore, rather than off the playback
     * timeout it used to be matched to. One patient search is 25s, the matcher
     * offers up to three queries (`TrackMatcher.queries` — the third only for a
     * kana title, in the other script), and [streamBest] may then open up to
     * `STREAM_ATTEMPTS` stream endpoints on the winner. Eighty-five seconds
     * covers a slow-but-working index; it is still finite, because the
     * alternative is the queue stalled per track on modules that simply do not
     * have the recording.
     *
     * The comparison with playback is no longer the right one and is worth
     * stating plainly: `PlaybackService.SUBSTITUTE_TIMEOUT_MS` is short because
     * a listener is staring at a paused player. Nothing is waiting here, the
     * answer becomes a permanent file, and re-fetching it later costs the whole
     * download again.
     *
     * It bounds the lossy half of that lookup too, which is why
     * [SourceResolver.forDownload] runs both halves at once rather than in
     * turn: a fast source queued behind a slow one would spend this budget
     * waiting for a module and never be asked.
     *
     * The resolver keeps to it itself (`budgetMs`), deciding on whatever has
     * answered when it runs out — see [fromSources] for why that matters.
     */
    private const val SOURCE_LOOKUP_MS = 85_000L

    /** How far past [SOURCE_LOOKUP_MS] the outer backstop in [fromSources] waits. */
    private const val LOOKUP_BACKSTOP_MS = 15_000L

    /**
     * The extensions a file in Music can carry that say, on their own, that a
     * lossless request has already been answered.
     *
     * `m4a` is deliberately absent even though an ALAC download is filed as
     * one: an `.m4a` in this folder is just as likely to be the AAC a
     * download at the High rung wrote, and there is nothing in the name to
     * separate them. Guessing wrong there would answer a request for lossless
     * with a transcode and never fetch the real thing.
     */
    private val LOSSLESS_EXTENSIONS = listOf("flac", "wav")

    /**
     * Why a download didn't start, when the reason is a setting rather than a
     * fault.
     *
     * Names the switch, because a refusal that only says no leaves the user
     * looking for a network problem that isn't there. Shared with the callers
     * that show it as a toast so the two cannot drift apart.
     */
    internal const val WIFI_ONLY_REFUSAL = "Downloads are set to Wi-Fi only"

    /** As `DownloadService.WORKERS`, whose reasoning is the same here. */
    private const val BATCH_WORKERS = 4

    /** Dropped when the sheet is reopened; a failure is worth showing once. */
    fun dismissFailure(videoId: String) {
        if (_active.value[videoId] is DownloadState.Failed) clear(videoId)
    }

    private const val KEY_SAVED = "downloaded_tracks"
}

/**
 * The badge of the stored offline package, not of the manifest it was fetched as.
 *
 * DASH is rewritten into the same `playlist.m3u8` + fMP4 package as HLS (see
 * [OfflineDash]), so calling that row "DASH" describes the origin rather than
 * the bytes on disk and contradicts what the app can actually open.
 */
internal fun offlinePackageBadge(dash: Boolean): String {
    @Suppress("UNUSED_PARAMETER")
    val sourceWasDash = dash
    return "HLS"
}

/** True when the id has a saved record whose file still exists. */
internal fun alreadyDownloaded(saved: Map<String, String>, id: String, exists: (String) -> Boolean): Boolean =
    saved[id]?.let(exists) == true

/**
 * True only when [uri] is the file already recorded for [videoId]. A file with
 * the same sanitised artist/title but no record for this id belongs to a
 * different recording until proven otherwise.
 */
internal fun isOwnedDownload(videoId: String, uri: String, saved: Map<String, String>): Boolean =
    saved[videoId] == uri

@kotlinx.serialization.Serializable
internal data class SavedSongMetadata(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    /**
     * What release this track is off, when the row it was downloaded from knew.
     *
     * Added after the fact and defaulted, so a record written before it existed
     * still decodes — those entries come back with a null album and are filled
     * in from the file's own tags instead, see LocalMediaRepository.
     */
    val albumName: String? = null,
    val uri: String,
    val downloadFormat: String? = null,
    /** Stable creation time for downloads that MediaStore does not index. */
    val dateAddedSeconds: Long? = null,
)

/**
 * Dates for a downloaded file-backed row.
 *
 * Old metadata has no persisted creation time, so the file timestamp is the
 * only honest migration value. From then on the persisted value stays fixed,
 * while modified time continues to follow the file on disk.
 */
internal fun resolvedDownloadDates(
    persistedAddedSeconds: Long?,
    fileModifiedMillis: Long?,
): Pair<Long?, Long?> {
    val modifiedSeconds = fileModifiedMillis?.takeIf { it > 0 }?.div(1_000)
    return (persistedAddedSeconds ?: modifiedSeconds) to modifiedSeconds
}

/** Premium source labels used in BitChord's Downloads list. */
private fun StreamFormat.downloadBadge(): String? = when {
    isDolbyAtmos -> "DOLBY"
    codec.equals("flac", ignoreCase = true) || codec.equals("x-flac", ignoreCase = true) -> "FLAC"
    else -> null
}

/**
 * YouTube does not expose a named quality tier once the resolved file has been
 * saved, so retain the concrete codec/container choice and bitrate alongside
 * the download. This is display metadata only: the bytes are still the exact
 * WebM/Opus or MP4/AAC rendition returned by YouTube.
 */
internal fun youtubeDownloadBadge(extension: String, kbps: Int): String? {
    if (kbps <= 0) return null
    val codec = if (extension.equals("m4a", ignoreCase = true)) "AAC" else "OPUS"
    return "$codec · $kbps kbps"
}

/** Recover display metadata for private YouTube downloads made before it was persisted. */
private fun legacyYoutubeDownloadBadge(context: Context, uri: Uri): String? {
    if (!uri.lastPathSegment.orEmpty().substringBefore('?').endsWith(".webm", ignoreCase = true)) {
        return null
    }
    val bitsPerSecond = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull() ?: return null
    val kbps = ((bitsPerSecond + 500L) / 1_000L).toInt()
    return youtubeDownloadBadge("webm", kbps)
}

/**
 * What a batch download was asked for as a whole.
 *
 * Built by whichever surface the tap came from — a release page's own download
 * button, a shelf card's menu — because that surface is the only thing that
 * knows the answer, and by the time the tracks reach the queue they are forty
 * unrelated rows. Null everywhere a single track is downloaded on its own,
 * which is the honest answer there: one song off an album is not the album.
 */
data class DownloadTarget(
    /**
     * What this release is filed under: its browse id where it has one, so the
     * same album downloaded twice is one entry rather than two.
     */
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    /** Playlists and albums are grouped alike but not billed alike. */
    val playlist: Boolean = false,
)

/**
 * A release the record says was downloaded whole, as it is written down.
 *
 * Only the tracks' ids, not the tracks: a [Song] is a wide row full of things
 * that go stale — like state, autoplay provenance, a resolved local path — and
 * a second copy of one per release is a second copy to keep in step. The songs
 * are looked up out of what the Downloads page already read off disk instead;
 * see [Downloads.collectionsAmong].
 */
@kotlinx.serialization.Serializable
data class SavedCollection(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val playlist: Boolean = false,
    /** In the order the page listed them, which is the order to play them in. */
    val videoIds: List<String> = emptyList(),
    /** Newer known playlist order, including [videoIds]; empty in older records. */
    val observedVideoIds: List<String> = emptyList(),
    val playlistRemovals: Map<String, PlaylistRemoval> = emptyMap(),
) {
    internal val recordedOrder: List<String>
        get() = observedVideoIds.ifEmpty { videoIds }

    internal val offlineOrder: List<String>
        get() = if (playlistRemovals.isEmpty()) recordedOrder else recordedOrder.filterNot { playlistRemovals[it]?.hidden == true }
}

@kotlinx.serialization.Serializable
data class PlaylistRemoval(
    val occurrences: Set<String> = emptySet(),
    val hidden: Boolean = false,
    // Even an acknowledged add without an occurrence ID invalidates a pending absence read.
    val revision: Long = 0,
)

/** A [SavedCollection] with its surviving tracks attached, ready to draw. */
data class DownloadedCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val playlist: Boolean,
    val songs: List<Song>,
)


/**
 * Whether [this], or anything it was caused by, is the filesystem saying the
 * destination is full.
 *
 * Worth telling apart from every other download failure: a full device is not a
 * connection problem, and reporting it as one sends the listener to check their
 * Wi-Fi while the answer is a storage setting. The message text is the only
 * signal that survives the layers between `write` and here — `IOException` does
 * not carry the errno — so the cause chain is walked looking for the forms
 * Linux and Android actually produce.
 */
internal fun Throwable.isOutOfSpace(): Boolean {
    var cause: Throwable? = this
    val seen = HashSet<Throwable>()
    while (cause != null && seen.add(cause)) {
        val message = cause.message?.lowercase(Locale.ROOT).orEmpty()
        if (message.contains("enospc") ||
            message.contains("no space left") ||
            message.contains("not enough space")
        ) {
            return true
        }
        cause = cause.cause
    }
    return false
}

/** What to tell the listener about [failure], or null when it is not a storage fault. */
internal fun storageFailureMessage(failure: Throwable): String? =
    if (failure.isOutOfSpace()) "Not enough free storage to finish this download" else null

/** How long after asking for the service a recovery run still treats it as starting. */
internal const val SERVICE_START_GRACE_MS = 15_000L

/**
 * Whether a recovery run should stand down: the service is alive in this
 * process, or this process asked for it within [SERVICE_START_GRACE_MS] (its
 * onCreate may simply not have run yet). A failed ask clears the timestamp,
 * so a refused start never suppresses recovery.
 */
internal fun shouldSkipRecovery(serviceAlive: Boolean, requestedAtMs: Long, nowMs: Long): Boolean =
    serviceAlive || (requestedAtMs > 0L && nowMs - requestedAtMs in 0 until SERVICE_START_GRACE_MS)
