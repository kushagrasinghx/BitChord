package com.music.bitchord.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.StreamFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Smart Track Buffering's storage, lifecycle and seekable handover.
 *
 * The playing track is copied into a private, disposable file while it streams.
 * Playback reads that file through [BufferedPlayback], a random-access view at
 * absolute byte offsets: seeking is simply another open at the target offset,
 * whether the copy is still filling or already whole. When the target byte has
 * not been downloaded, the active copy job is asked for that exact range and
 * upstream is opened at the same offset meanwhile; once the range or the full
 * file is ready, reads move to the local file without rebuilding the player's
 * source.
 *
 * ## Why a file of its own
 *
 * [AudioCache]'s whole-track fetch cannot be pointed at the track that is
 * playing: Media3 locks a cache entry to one writer, and the player holds that
 * lock for as long as it is streaming the entry (see `AudioCache.fetchWhole`).
 * A second writer is either refused or silently uncached. A separate file is
 * also the only way to keep the copy of a *long* track whole: the player's own
 * read-ahead stops at `FAR_BUFFER_BYTES`, so a hi-res or unusually long track
 * never fills its cache entry by streaming alone.
 *
 * ## What makes a copy safe to read
 *
 * A byte is served only up to the contiguous prefix the fetcher has committed
 * (or a verified seek range fetched separately), and a copy is whole only when
 * its exact length, audio header and authoritative stream all check out. The
 * authoritative stream comes from the resolver seam, with [StreamChoice] as the
 * fallback for direct callers. Files are never deleted under a reader: a
 * [BufferedPlayback] pins its record (including the file across the part→final
 * rename), and deletion is deferred until the last pin closes. Unique per-run
 * filenames plus run-generation guards keep a cancelled job from writing to a
 * newer run's file or publishing a stale track.
 *
 * If the process dies, nothing here survives: [init] wipes the directory on the
 * next start, and an open that finds no copy simply streams as usual.
 */
object SmartTrackBuffer {

    enum class State { IDLE, BUFFERING, PARTIALLY_BUFFERED, FULLY_BUFFERED, BUFFERING_FAILED }

    data class Status(
        val mediaId: String?,
        val state: State,
        val writtenBytes: Long,
        val totalBytes: Long,
    ) {
        val fraction: Float
            get() = if (totalBytes > 0) (writtenBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    /** The stream to copy, as playback resolved it. */
    data class Stream(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val format: StreamFormat? = null,
        val durationSec: Int? = null,
    )

    /** A whole copy on disk, and the playback URI it belongs to. */
    data class BufferedCopy(
        val mediaId: String,
        val playbackUri: String,
        val streamUrl: String,
        val file: File,
        val totalBytes: Long,
    ) {
        internal var pin: TrackRecord? = null
    }

    internal class TrackRecord(
        val mediaId: String,
        val playbackUri: String,
        val streamUrl: String,
        val run: Long,
        @Volatile var file: File,
        @Volatile var totalBytes: Long,
        @Volatile var availablePrefix: Long,
        @Volatile var complete: Boolean,
        @Volatile var failed: Boolean = false,
    ) {
        /** All paths belonging to this run (part, then final). Guarded by [lock]. */
        val files = LinkedHashSet<File>()

        /** Reader pins: a record with pins > 0 is never deleted or truncated. */
        var pins = 0

        /** Removed from the live maps; files are deleted once pins reaches zero. */
        var retired = false

        var scope: CoroutineScope? = null
        var fetchPriority: (suspend (start: Long, length: Long) -> SmartBufferFetcher.RangeResult?)? = null
        @Volatile
        var profile: SmartBufferProtocol.BufferProfile = SmartBufferProtocol.BufferProfile()

        /** Verified seek-ahead ranges, bounded in count and bytes. */
        val segments = LinkedHashMap<Long, ByteArray>()
        var segmentBytes = 0L

        /** Starts of priority range fetches currently in flight -> requested end. */
        val inFlight = HashMap<Long, Long>()
    }

    private const val DIR_NAME = "smart_buffer"
    private const val RETRY_DELAY_MS = 2_000L
    private const val MAX_RETRY_DELAY_MS = 60_000L
    private const val RETRY_WINDOW_MS = 15 * 60_000L
    private const val EMPTY_COPY_ATTEMPTS = 3
    private const val MIN_HEADROOM_BYTES = 32L * 1024 * 1024
    internal const val MAX_TRACK_BYTES = 512L * 1024 * 1024
    private const val HEAD_BYTES = 64
    private const val TAG = "BitChord"
    private const val MAX_RESOLVED_STREAMS = 128
    private const val RESOLVED_POLL_MS = 100L
    private const val RESOLVED_WAIT_MS = 15_000L
    private const val PROGRESS_LOG_BYTES = 1024L * 1024
    private const val MAX_PRIORITY_SEGMENTS = 4
    private const val MAX_PRIORITY_SEGMENT_BYTES = 8L * 1024 * 1024
    private const val MIN_ADAPTIVE_PRIORITY_FETCH_BYTES = 128L * 1024
    private const val MIN_PRIORITY_FETCH_BYTES = 256L * 1024
    private const val MAX_PRIORITY_FETCH_BYTES = 2L * 1024 * 1024

    /** At most this many segment downloads may run at once, per buffer instance. */
    internal const val MAX_CONCURRENT_SEGMENTS = 4
    /** A segment is given up after this many failed attempts. */
    private const val SEGMENT_MAX_ATTEMPTS = 3
    /** No segment may exceed this size — guards against a runaway manifest. */
    internal const val MAX_SEGMENT_BYTES = 64L * 1024 * 1024

    private val _status = MutableStateFlow(Status(null, State.IDLE, 0, 0))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Guards records, pins and run publication. */
    private val lock = Any()

    /** Live copies (partial or complete), keyed by exact playback URI. */
    private val recordsByUri = HashMap<String, TrackRecord>()

    /** Which URI each track's record is filed under, so a track can be forgotten by id. */
    private val uriByMediaId = HashMap<String, String>()

    /** Authoritative resolved stream per exact playback URI, from the resolver seam. */
    private val resolvedStreams = LinkedHashMap<String, Stream>(16, 0.75f, true)

    private val runCounter = AtomicLong()

    @Volatile
    private var activeRun = 0L

    @Volatile
    private var activeRunMediaId: String? = null

    /**
     * Set while playback itself is starving.
     *
     * The fetcher reads it between ranges and starts nothing new (or at most
     * one bounded range after its hold limit) while it is set: the copy is the
     * optional work, the song is not.
     */
    @Volatile
    private var holding = false

    @Volatile
    private var root: File? = null

    /** Number of segment downloads currently in flight, guarded by [lock]. */
    private var segmentDownloadsInProgress = 0

    /**
     * Media ids whose resolved stream is a DASH or HLS manifest. Their audio
     * lives in individual segment files opened through separate
     * [DataSource.open] calls, not in the manifest URL itself. Segments for
     * these tracks are cached on first read and served locally thereafter,
     * including after network loss.
     */
    @Volatile
    private var manifestTracked = mutableSetOf<String>()

    fun setHolding(value: Boolean) {
        holding = value
    }

    /**
     * Whether [mediaId]'s resolved stream is a manifest whose segments are
     * eligible for segment-level caching.
     */
    fun isManifestTracked(mediaId: String): Boolean = mediaId in manifestTracked

    /**
     * Marks [mediaId] as manifest-based so its segments are cached on first
     * read rather than the manifest being downloaded as an audio file.
     */
    internal fun markManifestTracked(mediaId: String) {
        manifestTracked += mediaId
    }

    /**
     * Removes [mediaId] from manifest tracking, for example when the track is
     * no longer playing.
     */
    internal fun unmarkManifestTracked(mediaId: String) {
        manifestTracked -= mediaId
    }

    /** Wipes anything a previous process left and claims a fresh directory. */
    fun init(context: Context) = prepare(File(context.cacheDir, DIR_NAME))

    internal fun prepare(directory: File) {
        runCatching {
            directory.mkdirs()
            directory.listFiles()?.forEach { it.deleteRecursively() }
        }
        synchronized(lock) {
            recordsByUri.values.forEach { record ->
                record.retired = true
                runCatching { record.scope?.cancel() }
                record.scope = null
                record.fetchPriority = null
                record.segments.clear()
                record.segmentBytes = 0
                record.inFlight.clear()
                record.files.clear()
            }
            recordsByUri.clear()
            uriByMediaId.clear()
            resolvedStreams.clear()
            activeRun = runCounter.incrementAndGet()
            activeRunMediaId = null
            holding = false
            root = directory
            _status.value = Status(null, State.IDLE, 0, 0)
        }
    }

    fun isEnabled(): Boolean = AppSettings.smartTrackBuffering.value

    /**
     * Whether the current track's buffer should have the connection to itself.
     */
    fun holdsBandwidthForCurrentTrack(): Boolean {
        if (!isEnabled()) return false
        val state = _status.value.state
        if (state != State.BUFFERING && state != State.PARTIALLY_BUFFERED) return false
        // A partial copy whose job has stopped (a dead connection, a refusal)
        // still serves playback, but it is no longer spending bandwidth and
        // must stop making read-ahead of the next track wait.
        return synchronized(lock) { recordsByUri.values.any { it.scope != null } }
    }

    /**
     * Records the URL the resolver really handed to the player for [playbackUri].
     */
    fun recordResolvedStream(
        playbackUri: String,
        url: String,
        headers: Map<String, String>,
        format: StreamFormat? = null,
        durationSec: Int? = null,
    ) {
        if (playbackUri.isEmpty() || url.isEmpty()) return
        synchronized(lock) {
            while (resolvedStreams.size >= MAX_RESOLVED_STREAMS) {
                val it = resolvedStreams.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
            resolvedStreams[playbackUri] = Stream(url, headers, format, durationSec)
        }
    }

    /** The stream the resolver served for [playbackUri], if it has been seen. */
    fun resolvedStreamOf(playbackUri: String): Stream? =
        synchronized(lock) { resolvedStreams[playbackUri] }

    /**
     * The stream the player has really opened for [playbackUri], waiting up to
     * [timeoutMs] for the resolver seam to record it.
     *
     * The copy job can start before the player has opened its source (it is
     * started when a track becomes current, and the source ladder may still
     * be resolving a substitution). Resolving a second time from there races
     * that ladder: it can land on a different rendition, or spend a timeout
     * failing while the real stream plays, and the copy then belongs to
     * neither. Waiting for the seam is what keeps the copy on the stream
     * actually being heard.
     */
    internal suspend fun awaitResolvedStream(
        playbackUri: String,
        timeoutMs: Long = RESOLVED_WAIT_MS,
    ): Stream? {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
        while (true) {
            resolvedStreamOf(playbackUri)?.let { return it }
            if (System.nanoTime() >= deadline) return null
            delay(RESOLVED_POLL_MS)
        }
    }

    /**
     * Whether a running copy belongs to something playback is no longer on:
     * another track, or another rendition of the same track after a quality
     * substitution, upgrade or revert.
     *
     * A rendition change keeps the media id and changes the playback URI (the
     * upgrade marker, the source row's own query), and the copy of the old
     * rendition is not the bytes being played. Comparing ids alone missed it,
     * so the old copy stayed registered, its job kept running and the new
     * rendition never got a copy at all.
     */
    internal fun bufferTargetChanged(
        bufferedMediaId: String?,
        bufferedUri: String?,
        currentMediaId: String?,
        currentUri: String?,
    ): Boolean {
        if (bufferedMediaId == null) return false
        if (bufferedMediaId != currentMediaId) return true
        return currentUri != null && bufferedUri != null && bufferedUri != currentUri
    }

    private fun authoritativeStreamUrlLocked(playbackUri: String, mediaId: String): String? =
        resolvedStreams[playbackUri]?.url ?: StreamChoice.of(mediaId)?.url

    /**
     * A whole, authoritative copy of the track [uri] is playing, if ready.
     */
    fun copyForPlayback(uri: String): BufferedCopy? = synchronized(lock) {
        val record = recordsByUri[uri] ?: return@synchronized null
        if (!recordUsableLocked(record) || !isCompleteLocked(record)) return@synchronized null
        record.toCopyLocked()
    }

    private fun TrackRecord.toCopyLocked(): BufferedCopy = BufferedCopy(
        mediaId = mediaId,
        playbackUri = playbackUri,
        streamUrl = streamUrl,
        file = file,
        totalBytes = totalBytes,
    )

    /**
     * Pins the whole copy for [uri] for one legacy/local handover reader.
     * Partial buffers are exposed through [acquirePlaybackBuffer].
     */
    internal fun acquireCopyForPlayback(uri: String): BufferedCopy? = synchronized(lock) {
        val record = recordsByUri[uri] ?: return@synchronized null
        if (!recordUsableLocked(record) || !isCompleteLocked(record)) return@synchronized null
        record.pins++
        record.toCopyLocked().also { it.pin = record }
    }

    /** Releases one pin taken by [acquireCopyForPlayback]. */
    internal fun releaseCopy(copy: BufferedCopy) {
        val record = copy.pin ?: return
        copy.pin = null
        synchronized(lock) { unpinLocked(record) }
    }

    /**
     * Pins the active buffer for [uri] and opens a random-access view over it.
     *
     * Works while the copy is still partial as well as once it is complete:
     * bytes already on disk are seekable immediately. A copy belonging to a
     * different resolved stream than playback is now using is refused.
     */
    internal fun acquirePlaybackBuffer(uri: String): BufferedPlayback? = synchronized(lock) {
        val record = recordsByUri[uri] ?: return@synchronized null
        if (!recordUsableLocked(record)) return@synchronized null
        val handle = try {
            RandomAccessFile(record.file, "r")
        } catch (e: Exception) {
            return@synchronized null
        }
        record.pins++
        BufferedPlaybackImpl(record, handle)
    }

    private fun recordUsableLocked(record: TrackRecord): Boolean {
        if (record.retired || record.failed) return false
        val expected = authoritativeStreamUrlLocked(record.playbackUri, record.mediaId) ?: return false
        if (expected != record.streamUrl) return false
        if (!record.file.isFile) return false
        if (record.complete) {
            if (record.totalBytes <= 0) return false
            if (record.file.length() != record.totalBytes) return false
            if (record.availablePrefix < record.totalBytes) return false
        } else {
            val actual = runCatching { record.file.length() }.getOrDefault(0L)
            if (record.availablePrefix > actual) record.availablePrefix = actual
        }
        return true
    }

    private fun isCompleteLocked(record: TrackRecord): Boolean =
        record.complete &&
            record.totalBytes > 0 &&
            record.availablePrefix >= record.totalBytes &&
            record.file.isFile &&
            record.file.length() == record.totalBytes

    private fun currentAvailablePrefixLocked(record: TrackRecord): Long {
        if (record.complete) return record.totalBytes.coerceAtLeast(0)
        // availablePrefix is published only after the bytes are written and
        // flushed, so the streaming read path does not need a stat per read.
        // An open/probe still verifies the file against it, and a local read
        // that unexpectedly reaches EOF clamps it.
        return record.availablePrefix.coerceAtLeast(0)
    }

    /**
     * How many upstream bytes may be played before checking whether this
     * track's local buffer can take over.
     */
    internal fun handoverCheckBytesFor(playbackUri: String): Long = synchronized(lock) {
        val record = recordsByUri[playbackUri]
            ?: return@synchronized HandoverEngine.HANDOVER_CHECK_EVERY_BYTES
        SmartBufferProtocol.handoverCheckBytes(
            profile = record.profile,
            default = HandoverEngine.HANDOVER_CHECK_EVERY_BYTES,
        )
    }

    /** How many bytes a seek-ahead range should request for this track. */
    internal fun seekAheadBytesFor(playbackUri: String, requested: Long): Long = synchronized(lock) {
        val record = recordsByUri[playbackUri] ?: return@synchronized requested
        SmartBufferProtocol.seekAheadBytesFor(record.profile, requested)
    }

    /** Whether a whole, still-authoritative copy of [mediaId] is on disk. */
    fun hasCopy(mediaId: String): Boolean = synchronized(lock) {
        val uri = uriByMediaId[mediaId] ?: return@synchronized false
        val record = recordsByUri[uri] ?: return@synchronized false
        recordUsableLocked(record) && isCompleteLocked(record)
    }

    /**
     * Copies [stream] into the buffer directory, publishing progress and the
     * partial file as soon as bytes are verified on disk.
     *
     * A failure is a state, not an exception: playback is already streaming and
     * is not interrupted by a buffer that could not be built. An interruption
     * on a provider that supports ranges keeps the bytes already on disk, and
     * the next attempt resumes from them.
     */
    internal suspend fun download(
        mediaId: String,
        playbackUri: String,
        stream: Stream,
        fetcher: SmartBufferFetcher = SmartBufferFetcher(Http.client),
        retryDelayMs: Long = RETRY_DELAY_MS,
        /**
         * How long a copy that keeps failing is retried in place. The job is
         * per-track and cancelled when the queue moves on, so this is a share
         * of one track's lifetime: long enough for a dropped connection to
         * come back, short enough that a dead URL stops asking. Whatever was
         * downloaded before the failures stays usable for playback either way.
         */
        retryWindowMs: Long = RETRY_WINDOW_MS,
    ): File? {
        coroutineContext.ensureActive()
        val directory = root ?: return null
        val token = tokenFor(mediaId)
        val runCounterBefore = runCounter.incrementAndGet()
        val run = runCounterBefore
        synchronized(lock) {
            activeRun = run
            activeRunMediaId = mediaId
        }
        val startedAt = System.nanoTime()
        val part = File(directory, "$token-$startedAt-$run.part")
        val hint = SmartBufferProtocol.contentLengthFromQuery(stream.url)
        val profile = SmartBufferProtocol.profileFor(
            format = stream.format,
            durationSec = stream.durationSec,
            totalBytes = hint,
            url = stream.url,
        )
        var record: TrackRecord? = null
        var readyCandidate: File? = null

        try {
            if (hint != null && hint > MAX_TRACK_BYTES) {
                return failed(mediaId, run, null, part, "track is $hint bytes, over the buffer's ceiling")
            }
            if (hint != null && directory.usableSpace < hint + MIN_HEADROOM_BYTES) {
                return failed(mediaId, run, null, part, "not enough temporary storage for $hint bytes")
            }
            coroutineContext.ensureActive()
            runCatching {
                directory.mkdirs()
                part.createNewFile()
            }
            val newRecord = TrackRecord(
                mediaId = mediaId,
                playbackUri = playbackUri,
                streamUrl = stream.url,
                run = run,
                file = part,
                totalBytes = hint ?: 0L,
                availablePrefix = 0L,
                complete = false,
            )
            newRecord.files += part
            newRecord.profile = profile
            fetcher.profile = profile
            val priorityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            newRecord.scope = priorityScope
            newRecord.fetchPriority = { start, length ->
                fetcher.fetchRange(
                    url = stream.url,
                    headers = stream.headers,
                    start = start,
                    length = length,
                    expectedTotal = hint,
                    onRefusal = { code ->
                        com.music.bitchord.data.innertube.StreamResolver
                            .onPlaybackRefused(stream.url, code)
                    },
                )
            }
            record = newRecord
            synchronized(lock) {
                if (activeRun != run) throw CancellationException("smart buffer run superseded")
                val replaced = recordsByUri.values.filter {
                    it.mediaId == mediaId || it.playbackUri == playbackUri
                }
                replaced.forEach { old ->
                    if (recordsByUri[old.playbackUri] === old) recordsByUri.remove(old.playbackUri)
                    if (old.playbackUri != playbackUri) {
                        resolvedStreams.remove(old.playbackUri)
                        if (uriByMediaId[old.mediaId] == old.playbackUri) uriByMediaId.remove(old.mediaId)
                    }
                    retireRecordLocked(old)
                }
                recordsByUri[playbackUri] = newRecord
                uriByMediaId[mediaId] = playbackUri
            }

            publishIfCurrent(run, Status(mediaId, State.BUFFERING, 0, hint ?: 0))
            TrackLog.d(
                TAG,
                "buffering $mediaId from ${SmartBufferProtocol.describeUrl(stream.url)} " +
                    "(format=${stream.format?.summary ?: "unknown"}, chunk=${profile.chunkBytes}, " +
                    "seekAhead=${profile.seekAheadBytes}, total=${hint ?: "unknown"})",
                about = mediaId,
            )
            var lastWritten = 0L
            var lastProgressAt = startedAt
            var lastLoggedAt = 0L
            var refusedCode: Int? = null
            fun onRefusal(code: Int) {
                refusedCode = code
                com.music.bitchord.data.innertube.StreamResolver.onPlaybackRefused(stream.url, code)
            }

            var attempt = 0
            while (true) {
                if (attempt > 0) {
                    val backoff = minOf(
                        retryDelayMs * (1L shl minOf(attempt - 1, 5)),
                        MAX_RETRY_DELAY_MS,
                    )
                    if (backoff > 0) delay(backoff)
                }
                try {
                    refusedCode = null
                    val total = fetcher.fetch(
                        url = stream.url,
                        headers = stream.headers,
                        destination = part,
                        totalHint = hint,
                        onRefusal = ::onRefusal,
                        onProgress = { written, declaredTotal ->
                            if (written > MAX_TRACK_BYTES) {
                                throw IOException("track is over the buffer's ceiling")
                            }
                            if (directory.usableSpace < MIN_HEADROOM_BYTES) {
                                throw IOException("temporary storage is nearly full")
                            }
                            if (written > lastWritten) lastProgressAt = System.nanoTime()
                            lastWritten = maxOf(lastWritten, written)
                            val total = declaredTotal.takeIf { it > 0 } ?: hint ?: 0
                            if (written - lastLoggedAt >= PROGRESS_LOG_BYTES || (total > 0 && written >= total)) {
                                lastLoggedAt = written
                                TrackLog.d(TAG, "buffered $written/${total.coerceAtLeast(0)} for $mediaId", about = mediaId)
                            }
                            val progressState = SmartBufferProtocol.stateOf(written, total).let {
                                if (it == State.FULLY_BUFFERED) State.PARTIALLY_BUFFERED else it
                            }
                            synchronized(lock) {
                                if (activeRun == run && !newRecord.retired && !newRecord.failed &&
                                    recordsByUri[playbackUri] === newRecord
                                ) {
                                    newRecord.availablePrefix = written.coerceAtLeast(0)
                                    if (total > 0) newRecord.totalBytes = total
                                    _status.value = Status(mediaId, progressState, written, total)
                                }
                            }
                        },
                        isHolding = { holding },
                    )
                    lastWritten = maxOf(lastWritten, part.length())
                    if (total <= 0) throw IOException("provider stated no length and sent no bytes")
                    if (part.length() != total) {
                        throw IOException("incomplete copy: ${part.length()} of $total bytes")
                    }
                    val ready = withContext(Dispatchers.IO) {
                        coroutineContext.ensureActive()
                        val codecHint = stream.format?.codec
                            ?: SmartBufferProtocol.formatFromUrl(stream.url)?.codec
                        val candidate = prepareReady(part, directory, total, codecHint)
                        synchronized(lock) {
                            newRecord.files += candidate
                            readyCandidate = candidate
                            if (activeRun != run || newRecord.retired || newRecord.failed ||
                                recordsByUri[playbackUri] !== newRecord
                            ) {
                                throw CancellationException("smart buffer run superseded")
                            }
                            // The part was renamed to the candidate. Point
                            // readers at the committed path now so the brief
                            // interval before the final lock cannot look like
                            // a truncated/missing partial file.
                            newRecord.file = candidate
                            candidate
                        }
                    }
                    val scopeToCancel: CoroutineScope?
                    synchronized(lock) {
                        if (activeRun != run || newRecord.retired || newRecord.failed ||
                            recordsByUri[playbackUri] !== newRecord
                        ) {
                            throw CancellationException("smart buffer run superseded")
                        }
                        newRecord.file = ready
                        newRecord.totalBytes = total
                        newRecord.availablePrefix = total
                        newRecord.complete = true
                        scopeToCancel = newRecord.scope
                        newRecord.scope = null
                        newRecord.fetchPriority = null
                        newRecord.segments.clear()
                        newRecord.segmentBytes = 0
                        newRecord.inFlight.clear()
                    }
                    runCatching { scopeToCancel?.cancel() }
                    readyCandidate = null
                    publishIfCurrent(run, Status(mediaId, State.FULLY_BUFFERED, ready.length(), ready.length()))
                    TrackLog.d(
                        TAG,
                        "buffered $mediaId in full (${ready.length() / 1024}kB in " +
                            "${(System.nanoTime() - startedAt) / 1_000_000}ms)",
                        about = mediaId,
                    )
                    return ready
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NotAudioException) {
                    return failed(mediaId, run, newRecord, part, e.message ?: "not audio")
                } catch (e: Exception) {
                    attempt++
                    TrackLog.w(
                        TAG,
                        "buffer attempt $attempt for $mediaId failed: ${e.message}",
                        about = mediaId,
                    )
                    // A refusal is the server saying this URL will not serve
                    // these bytes; retrying the same URL cannot change that.
                    // A network failure is different: the bytes on disk are
                    // still good and the next attempt resumes from them, so a
                    // copy with a prefix keeps trying in place until its
                    // window runs out instead of throwing that prefix away.
                    // A copy with nothing in it has nothing to protect and
                    // keeps the old, short attempt budget.
                    val permanent = refusedCode != null
                    val hasPrefix = part.length() > 0
                    val expired = if (hasPrefix) {
                        retryWindowMs <= 0 ||
                            System.nanoTime() - lastProgressAt >= retryWindowMs * 1_000_000L
                    } else {
                        attempt >= EMPTY_COPY_ATTEMPTS
                    }
                    if (permanent || expired) {
                        return stopKeepingBuffer(
                            mediaId = mediaId,
                            run = run,
                            record = newRecord,
                            part = part,
                            why = if (permanent) {
                                "refused with HTTP $refusedCode at $lastWritten bytes"
                            } else {
                                "gave up at $lastWritten bytes"
                            },
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            readyCandidate?.let { candidate ->
                // If a record exists its retirement below owns the candidate
                // path (including deferring deletion behind a reader pin).
                if (record == null) runCatching { candidate.delete() }
            }
            val rec = record
            if (rec != null) {
                synchronized(lock) {
                    if (recordsByUri[playbackUri] === rec) {
                        recordsByUri.remove(playbackUri)
                        if (uriByMediaId[mediaId] == playbackUri) uriByMediaId.remove(mediaId)
                    }
                    retireRecordLocked(rec)
                    if (activeRun == run) {
                        activeRun = runCounter.incrementAndGet()
                        activeRunMediaId = null
                        _status.value = Status(null, State.IDLE, 0, 0)
                    }
                }
            } else {
                runCatching { part.delete() }
                synchronized(lock) {
                    if (activeRun == run) {
                        activeRun = runCounter.incrementAndGet()
                        activeRunMediaId = null
                        _status.value = Status(null, State.IDLE, 0, 0)
                    }
                }
            }
            throw e
        } finally {
            // On success the record stays published; on early returns (failed)
            // failed() owns cleanup. A prepared-but-uncommitted final file is
            // already in the record's file set and is removed when retired.
        }
    }

    /**
     * Downloads a single media segment (DASH/HLS) to disk for later local
     * playback.
     *
     * Unlike [download], this does not manage [activeRun], does not touch
     * [uriByMediaId], and does not verify the audio header — segments are raw
     * media fragments, not standalone files. Each segment URI gets its own
     * [TrackRecord], keyed by the segment URI itself, so
     * [acquirePlaybackBuffer] can serve it locally on subsequent reads,
     * including after network loss.
     *
     * Segment downloads are bounded: only [MAX_CONCURRENT_SEGMENTS] may be in
     * flight at once, each segment is limited to [MAX_SEGMENT_BYTES], and a
     * segment that fails [SEGMENT_MAX_ATTEMPTS] times is given up.
     */
    internal suspend fun downloadSegment(
        playbackUri: String,
        mediaId: String,
        stream: Stream,
        fetcher: SmartBufferFetcher = SmartBufferFetcher(Http.client),
    ): File? {
        coroutineContext.ensureActive()
        val directory = root ?: return null
        val startedAt = System.nanoTime()
        val part = File(directory, "seg-${kotlin.math.abs(mediaId.hashCode())}-$startedAt.part")
        val hint = SmartBufferProtocol.contentLengthFromQuery(stream.url)

        // Bound concurrent segment downloads so a burst of segment requests
        // cannot starve playback or fill disk uncontrollably.
        while (segmentDownloadsInProgress >= MAX_CONCURRENT_SEGMENTS) {
            delay(50)
        }
        segmentDownloadsInProgress++

        var record: TrackRecord? = null
        try {
            coroutineContext.ensureActive()
            runCatching {
                directory.mkdirs()
                part.createNewFile()
            }
            val newRecord = TrackRecord(
                mediaId = mediaId,
                playbackUri = playbackUri,
                streamUrl = stream.url,
                run = 0L,
                file = part,
                totalBytes = hint ?: 0L,
                availablePrefix = 0L,
                complete = false,
            )
            newRecord.files += part
            newRecord.profile = SmartBufferProtocol.BufferProfile() // segments use defaults
            record = newRecord
            synchronized(lock) {
                recordsByUri[playbackUri] = newRecord
            }

            TrackLog.d(
                TAG,
                "segment download starting $mediaId ${SmartBufferProtocol.describeUrl(stream.url)} " +
                    "(contentLength=${hint ?: "unknown"})",
                about = mediaId,
            )

            var lastWritten = 0L
            var lastLoggedAt = 0L
            var attempt = 0
            while (true) {
                if (attempt > 0) {
                    val backoff = minOf(
                        RETRY_DELAY_MS * (1L shl minOf(attempt - 1, 3)),
                        MAX_RETRY_DELAY_MS,
                    )
                    if (backoff > 0) delay(backoff)
                }
                try {
                    val totalWritten = fetcher.fetch(
                        url = stream.url,
                        headers = stream.headers,
                        destination = part,
                        totalHint = hint,
                        onRefusal = { code ->
                            TrackLog.d(
                                TAG,
                                "segment $mediaId refused with HTTP $code at ${part.length()} bytes " +
                                    "(${SmartBufferProtocol.describeUrl(stream.url)})",
                                about = mediaId,
                            )
                        },
                        onProgress = { written, declaredTotal ->
                            if (written > MAX_TRACK_BYTES) {
                                throw IOException("segment is over the buffer's ceiling")
                            }
                            if (directory.usableSpace < MIN_HEADROOM_BYTES) {
                                throw IOException("temporary storage is nearly full")
                            }
                            if (written > lastWritten) lastWritten = written
                            val total = declaredTotal.takeIf { it > 0 } ?: hint ?: 0
                            if (written - lastLoggedAt >= PROGRESS_LOG_BYTES || (total > 0 && written >= total)) {
                                lastLoggedAt = written
                                TrackLog.d(
                                    TAG,
                                    "segment $mediaId buffered $written/${total.coerceAtLeast(0)} bytes " +
                                        "(${SmartBufferProtocol.describeUrl(stream.url)})",
                                    about = mediaId,
                                )
                            }
                            synchronized(lock) {
                                newRecord.availablePrefix = written.coerceAtLeast(0)
                                if (total > 0) newRecord.totalBytes = total
                            }
                        },
                        isHolding = { holding },
                    )
                    lastWritten = maxOf(lastWritten, totalWritten)
                    // Completeness is established by the fetcher returning after
                    // the server answered HTTP 416 (no more content). We never
                    // treat partial data as complete when no total was stated.
                    if (totalWritten <= 0) throw IOException("segment download returned no bytes")
                    // Segments are raw media fragments — no audio header verification.
                    synchronized(lock) {
                        newRecord.file = part
                        newRecord.totalBytes = totalWritten
                        newRecord.availablePrefix = totalWritten
                        newRecord.complete = true
                    }
                    TrackLog.d(
                        TAG,
                        "segment $mediaId verified complete ($totalWritten bytes in " +
                            "${(System.nanoTime() - startedAt) / 1_000_000}ms) " +
                            "(${SmartBufferProtocol.describeUrl(stream.url)})",
                        about = mediaId,
                    )
                    return part
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    attempt++
                    TrackLog.w(
                        TAG,
                        "segment download attempt $attempt for $mediaId failed: ${e.message}",
                        about = mediaId,
                    )
                    if (attempt >= SEGMENT_MAX_ATTEMPTS) {
                        TrackLog.d(
                            TAG,
                            "segment download gave up for $mediaId at $lastWritten bytes",
                            about = mediaId,
                        )
                        return null
                    }
                }
            }
        } finally {
            segmentDownloadsInProgress--
            synchronized(lock) {
                val rec = recordsByUri[playbackUri]
                if (rec != null && !rec.complete) {
                    rec.failed = true
                    retireRecordLocked(rec)
                }
            }
        }
    }

    private fun unpinLocked(record: TrackRecord) {
        if (record.pins > 0) record.pins--
        releaseFilesIfUnpinnedLocked(record)
    }

    private fun retireRecordLocked(record: TrackRecord) {
        if (record.retired) {
            releaseFilesIfUnpinnedLocked(record)
            return
        }
        record.retired = true
        val scope = record.scope
        record.scope = null
        record.fetchPriority = null
        runCatching { scope?.cancel() }
        record.inFlight.clear()
        releaseFilesIfUnpinnedLocked(record)
    }

    private fun releaseFilesIfUnpinnedLocked(record: TrackRecord) {
        if (record.pins > 0) return
        if (!record.retired && !record.failed) return
        record.segments.clear()
        record.segmentBytes = 0
        record.inFlight.clear()
        record.files.forEach { file -> runCatching { if (file.exists()) file.delete() } }
        record.files.clear()
    }

    /** Drops [mediaId]'s copy, if one was published, and forgets it. */
    fun forget(mediaId: String?) {
        if (mediaId == null) return
        synchronized(lock) {
            if (activeRunMediaId == mediaId) {
                activeRun = runCounter.incrementAndGet()
                activeRunMediaId = null
            }
            val toRemove = recordsByUri.entries.filter { (uri, record) ->
                record.mediaId == mediaId || uri == uriByMediaId[mediaId]
            }
            toRemove.forEach { (uri, record) ->
                if (recordsByUri[uri] === record) recordsByUri.remove(uri)
                resolvedStreams.remove(uri)
                retireRecordLocked(record)
            }
            val mapped = uriByMediaId.remove(mediaId)
            if (mapped != null && recordsByUri[mapped] == null) resolvedStreams.remove(mapped)
        }
        if (_status.value.mediaId == mediaId) idle()
    }

    /**
     * Says nothing is being buffered, without touching any file.
     */
    fun idle() {
        synchronized(lock) {
            activeRun = runCounter.incrementAndGet()
            activeRunMediaId = null
            _status.value = Status(null, State.IDLE, 0, 0)
        }
    }

    /** Cancels nothing itself; callers own the job. Retires every copy safely. */
    fun release() {
        synchronized(lock) {
            activeRun = runCounter.incrementAndGet()
            activeRunMediaId = null
            val all = recordsByUri.values.toList()
            recordsByUri.clear()
            uriByMediaId.clear()
            resolvedStreams.clear()
            all.forEach { retireRecordLocked(it) }
            val keep = all.filter { it.pins > 0 }.flatMap { it.files }.toSet()
            val dir = root
            root = null
            holding = false
            _status.value = Status(null, State.IDLE, 0, 0)
            dir?.listFiles()?.forEach { file ->
                if (file !in keep) runCatching { file.deleteRecursively() }
            }
        }
    }

    private fun prepareReady(part: File, directory: File, expectedTotal: Long, codecHint: String? = null): File {
        val length = part.length()
        if (length != expectedTotal) {
            part.delete()
            throw IOException("incomplete copy: $length of $expectedTotal bytes")
        }
        val head = headOf(part)
        if (!SmartBufferProtocol.looksLikeAudio(head, codecHint)) {
            part.delete()
            throw NotAudioException("served bytes are not a recognised audio container")
        }
        val extension = SmartBufferProtocol.containerExtension(head, codecHint) ?: "audio"
        val base = part.name.removeSuffix(".part")
        val ready = File(directory, "$base.$extension")
        runCatching { ready.delete() }
        if (!part.renameTo(ready)) {
            runCatching { part.copyTo(ready, overwrite = true) }
            part.delete()
        }
        if (!ready.isFile || ready.length() != expectedTotal) {
            runCatching { ready.delete() }
            throw IOException("could not commit copy of $expectedTotal bytes")
        }
        return ready
    }

    private fun failed(
        mediaId: String,
        run: Long,
        record: TrackRecord?,
        part: File,
        why: String,
    ): File? {
        TrackLog.d(TAG, "smart buffering gave up on $mediaId: $why", about = mediaId)
        synchronized(lock) {
            if (record != null) {
                if (recordsByUri[record.playbackUri] === record) {
                    recordsByUri.remove(record.playbackUri)
                    if (uriByMediaId[mediaId] == record.playbackUri) uriByMediaId.remove(mediaId)
                }
                record.failed = true
                retireRecordLocked(record)
            } else {
                runCatching { part.delete() }
            }
            if (activeRun == run) {
                _status.value = Status(mediaId, State.BUFFERING_FAILED, 0, 0)
            }
        }
        return null
    }

    private fun publishIfCurrent(run: Long, status: Status) {
        synchronized(lock) {
            if (activeRun == run) _status.value = status
        }
    }

    /**
     * Stops filling a copy but keeps what is already on disk usable.
     *
     * A connection that dies mid-track is not a reason to take the downloaded
     * prefix away from the player: offline playback and seeks inside it read
     * from it, and the record is retired when the queue moves on like any
     * other. Only a copy with nothing in it is discarded outright.
     */
    private fun stopKeepingBuffer(
        mediaId: String,
        run: Long,
        record: TrackRecord,
        part: File,
        why: String,
    ): File? {
        val prefix = record.availablePrefix
        if (prefix <= 0) return failed(mediaId, run, record, part, why)
        TrackLog.d(TAG, "smart buffering stopped for $mediaId at $prefix bytes: $why", about = mediaId)
        synchronized(lock) {
            if (recordsByUri[record.playbackUri] === record) {
                val scope = record.scope
                record.scope = null
                record.fetchPriority = null
                record.inFlight.clear()
                runCatching { scope?.cancel() }
                if (activeRun == run) {
                    _status.value = Status(mediaId, State.PARTIALLY_BUFFERED, prefix, record.totalBytes)
                }
            }
        }
        return null
    }

    private fun requestPriorityRangeLocked(record: TrackRecord, position: Long, length: Long) {
        if (record.retired || record.failed || record.complete) return
        if (position < 0) return
        val scope = record.scope ?: return
        val fetcher = record.fetchPriority ?: return
        val total = record.totalBytes
        if (total > 0 && position >= total) return
        val prefix = currentAvailablePrefixLocked(record)
        // Sequential frontier is already being fetched by the main job.
        if (position <= prefix) return
        if (findSegmentLocked(record, position) != null) return
        val minFetchBytes = if (record.profile.seekAheadBytes > 0) {
            MIN_ADAPTIVE_PRIORITY_FETCH_BYTES
        } else {
            // Unknown bitrate keeps the original 256 KiB floor so plain and
            // unprofiled streams do not lose seek-ahead coverage.
            MIN_PRIORITY_FETCH_BYTES
        }
        val desired = if (length > 0) {
            length.coerceIn(minFetchBytes, MAX_PRIORITY_FETCH_BYTES)
        } else {
            SmartBufferProtocol.seekAheadBytesFor(record.profile, 0L)
                .coerceIn(minFetchBytes, MAX_PRIORITY_FETCH_BYTES)
        }
        val span = if (total > 0) minOf(desired, total - position) else desired
        if (span <= 0) return
        val end = position + span
        if (record.inFlight.values.any { position < it && end > position } ||
            record.inFlight.keys.any { it in position until end }
        ) {
            return
        }
        record.inFlight[position] = end
        scope.launch {
            var result: SmartBufferFetcher.RangeResult? = null
            try {
                result = fetcher(position, span)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TrackLog.d(TAG, "seek range $position+$span failed: ${e.message}", about = record.mediaId)
            }
            finishPriorityFetch(record, position, result)
        }
    }

    private fun finishPriorityFetch(
        record: TrackRecord,
        start: Long,
        result: SmartBufferFetcher.RangeResult?,
    ) {
        val range = result ?: run {
            synchronized(lock) { record.inFlight.remove(start) }
            return
        }
        var added = false
        synchronized(lock) {
            record.inFlight.remove(start)
            if (record.retired || record.failed || record.complete) return
            if (recordsByUri[record.playbackUri] !== record) return
            added = addSegmentLocked(record, range.start, range.bytes, range.total)
        }
        if (added) {
            TrackLog.d(
                TAG,
                "seek range ${range.start}+${range.bytes.size} verified for ${record.mediaId}",
                about = record.mediaId,
            )
        }
    }

    private fun addSegmentLocked(
        record: TrackRecord,
        start: Long,
        bytes: ByteArray,
        reportedTotal: Long,
    ): Boolean {
        if (start < 0 || bytes.isEmpty()) return false
        if (record.totalBytes <= 0 && reportedTotal > 0) record.totalBytes = reportedTotal
        var data = bytes
        val total = record.totalBytes
        if (total > 0) {
            if (start >= total) return false
            if (start + data.size > total) data = data.copyOf((total - start).toInt())
        }
        if (data.isEmpty()) return false
        record.segments.remove(start)?.let { record.segmentBytes -= it.size }
        record.segments[start] = data
        record.segmentBytes += data.size
        while (record.segments.size > MAX_PRIORITY_SEGMENTS ||
            record.segmentBytes > MAX_PRIORITY_SEGMENT_BYTES
        ) {
            val it = record.segments.entries.iterator()
            if (!it.hasNext()) break
            val first = it.next()
            it.remove()
            record.segmentBytes -= first.value.size
        }
        return true
    }

    private fun findSegmentLocked(record: TrackRecord, position: Long): Segment? {
        val entry = record.segments.entries
            .firstOrNull { position >= it.key && position < it.key + it.value.size }
            ?: return null
        // Least-recently-used eviction: a range a reader is on is moved to the
        // end so a burst of seek-ahead fetches cannot throw away the bytes
        // being played (offline, they could not be fetched again).
        record.segments.remove(entry.key)
        record.segments[entry.key] = entry.value
        return Segment(entry.key, entry.value)
    }

    private data class Segment(val start: Long, val bytes: ByteArray)

    private class BufferedPlaybackImpl(
        private val record: TrackRecord,
        private val reader: RandomAccessFile,
    ) : BufferedPlayback {
        private val readLock = Any()
        private var closed = false

        override val totalBytes: Long
            get() = record.totalBytes

        override val availablePrefix: Long
            get() = synchronized(lock) { currentAvailablePrefixLocked(record) }

        override val complete: Boolean
            get() = record.complete

        override fun availableFrom(position: Long): Long = synchronized(lock) {
            if (position < 0) return@synchronized 0L
            val total = record.totalBytes
            if (total > 0 && position >= total) return@synchronized 0L
            if (record.complete) {
                if (total <= 0) return@synchronized 0L
                return@synchronized total - position
            }
            val prefix = currentAvailablePrefixLocked(record)
            if (position < prefix) return@synchronized prefix - position
            val segment = findSegmentLocked(record, position) ?: return@synchronized 0L
            return@synchronized (segment.start + segment.bytes.size - position).coerceAtLeast(0)
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (length <= 0) return 0
            if (position < 0) return 0
            synchronized(readLock) {
                if (closed) return -1
                val prefixEnd: Long
                val isComplete: Boolean
                val knownTotal: Long
                synchronized(lock) {
                    isComplete = record.complete
                    knownTotal = record.totalBytes
                    prefixEnd = if (isComplete) knownTotal.coerceAtLeast(0) else currentAvailablePrefixLocked(record)
                }
                if (knownTotal > 0 && position >= knownTotal) return -1
                if (position < prefixEnd) {
                    val want = minOf(length.toLong(), prefixEnd - position).toInt()
                    if (want <= 0) return 0
                    reader.seek(position)
                    val read = reader.read(buffer, offset, want)
                    if (read < 0 && !isComplete) {
                        val actual = runCatching { record.file.length() }.getOrDefault(0L)
                        synchronized(lock) {
                            if (actual < record.availablePrefix) record.availablePrefix = actual
                        }
                    }
                    return when {
                        read > 0 -> read
                        isComplete && position >= prefixEnd -> -1
                        read < 0 -> if (isComplete) -1 else 0
                        else -> 0
                    }
                }
                if (isComplete) return -1
                val segment = synchronized(lock) { findSegmentLocked(record, position) } ?: return 0
                val from = (position - segment.start).toInt()
                val want = minOf(length, segment.bytes.size - from)
                if (want <= 0) return 0
                System.arraycopy(segment.bytes, from, buffer, offset, want)
                return want
            }
        }

        override fun requestRange(position: Long, length: Long) {
            synchronized(lock) { requestPriorityRangeLocked(record, position, length) }
        }

        override fun close() {
            synchronized(readLock) {
                if (closed) return
                closed = true
                runCatching { reader.close() }
            }
            synchronized(lock) { unpinLocked(record) }
        }
    }

    private fun headOf(file: File): ByteArray = RandomAccessFile(file, "r").use { handle ->
        val size = minOf(handle.length(), HEAD_BYTES.toLong()).toInt()
        ByteArray(size).also { if (size > 0) handle.readFully(it) }
    }

    fun tokenFor(mediaId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(mediaId.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private class NotAudioException(message: String) : IOException(message)

    /**
     * Hands an open stream's reads over to the buffered copy once it can serve
     * the current absolute offset, without rebuilding the player's source.
     *
     * [mediaIdProvider] supplies the active track's media id so that segment
     * downloads are associated with the correct track and rendition. Without
     * it, segment records carry an empty media id and cannot be cleaned up by
     * [forget] on rendition change.
     */
    @OptIn(UnstableApi::class)
    class DataSourceFactory(
        private val upstream: DataSource.Factory,
        private val mediaIdProvider: () -> String? = { null },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = HandoverDataSource(upstream, mediaIdProvider)
    }

    @OptIn(UnstableApi::class)
    private class MediaChannel(
        val source: DataSource,
        listeners: List<TransferListener>,
    ) : HandoverChannel<DataSpec> {
        init {
            listeners.forEach { runCatching { source.addTransferListener(it) } }
        }

        override fun open(payload: DataSpec, position: Long, length: Long): Long =
            source.open(
                payload.buildUpon()
                    .setPosition(position)
                    .setLength(length)
                    .build(),
            )

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            source.read(buffer, offset, length)

        override fun close() = source.close()
    }

    @OptIn(UnstableApi::class)
    private class HandoverDataSource(
        upstreamFactory: DataSource.Factory,
        private val mediaIdProvider: () -> String?,
    ) : DataSource {
        private val listeners = java.util.concurrent.CopyOnWriteArrayList<TransferListener>()
        private var openedSpec: DataSpec? = null
        /** Launches background segment downloads for DASH/HLS media segments. */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val engine = HandoverEngine<DataSpec>(
            createUpstream = { payload ->
                MediaChannel(
                    source = upstreamFactory.createDataSource(),
                    listeners = listeners.toList(),
                )
            },
            acquirePlayback = { playbackUri -> acquirePlaybackBuffer(playbackUri) },
            onEvent = { message, mediaId -> TrackLog.d(TAG, message, about = mediaId) },
            checkBytesFor = { playbackUri -> handoverCheckBytesFor(playbackUri) },
            rangeRequestBytesFor = { playbackUri, requested -> seekAheadBytesFor(playbackUri, requested) },
            onLocalOpen = { payload, position, length ->
                openedSpec = payload
                TrackLog.d(
                    TAG,
                    "local open at position=$position length=$length " +
                        "(${SmartBufferProtocol.describeUrl(payload.uri.toString())})",
                    about = mediaIdProvider(),
                )
                listeners.forEach { listener ->
                    runCatching {
                        listener.onTransferInitializing(this, payload, false)
                        listener.onTransferStart(this, payload, false)
                    }
                }
            },
            onLocalRead = { payload, count ->
                listeners.forEach { listener ->
                    runCatching { listener.onBytesTransferred(this, payload, false, count) }
                }
            },
            onLocalClose = { payload ->
                listeners.forEach { listener ->
                    runCatching { listener.onTransferEnd(this, payload, false) }
                }
            },
        )

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            (engine.activeChannel as? MediaChannel)?.source?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme
            val playbackUri = if (scheme == "file" || scheme == "content") "" else dataSpec.uri.toString()
            val mediaId = mediaIdProvider() ?: ""
            openedSpec = dataSpec

            // For HTTPS media segment URLs (DASH/HLS segments), start a background
            // download so subsequent reads — including after network loss — can
            // be served locally. The manifest itself is never downloaded as
            // audio: it has no media extension and is excluded below.
            if ((scheme == "https" || scheme == "http") && isMediaSegmentUrl(playbackUri)) {
                val stream = SmartTrackBuffer.Stream(
                    url = playbackUri,
                    headers = dataSpec.httpRequestHeaders,
                    format = SmartBufferProtocol.formatFromUrl(playbackUri),
                )
                TrackLog.d(
                    TAG,
                    "segment download queued for mediaId=$mediaId " +
                        "(${SmartBufferProtocol.describeUrl(playbackUri)})",
                    about = mediaId.takeIf { it.isNotEmpty() },
                )
                scope.launch {
                    SmartTrackBuffer.downloadSegment(playbackUri, mediaId, stream)
                }
            }

            return engine.open(
                HandoverRequest(
                    playbackUri = playbackUri,
                    position = dataSpec.position,
                    length = dataSpec.length,
                    payload = dataSpec,
                ),
            )
        }

        /** Whether [url] looks like a media segment rather than a manifest or document. */
        private fun isMediaSegmentUrl(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            // Manifests and documents are never segments.
            if (path.contains("manifest") || path.endsWith(".mpd") || path.endsWith(".m3u8")) {
                return false
            }
            // Recognised media container extensions indicate a segment.
            return path.substringAfterLast('.').let { ext ->
                ext.isNotEmpty() && ext in setOf("mp4", "m4a", "m4s", "m4v", "mp3", "flac", "webm", "ts", "ogg", "opus", "wav")
            }
        }

        override fun close() {
            scope.cancel()
            engine.close()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            engine.read(buffer, offset, length)

        override fun getUri(): android.net.Uri? =
            (engine.activeChannel as? MediaChannel)?.source?.uri
                ?: engine.activeChannel?.let { openedSpec?.uri }
                ?: openedSpec?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            (engine.activeChannel as? MediaChannel)?.source?.responseHeaders ?: emptyMap()
    }
}
