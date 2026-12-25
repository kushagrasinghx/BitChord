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
import com.music.bitchord.data.sources.tidal.TidalDashStore
import com.music.bitchord.download.OfflineDash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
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

    /** What role a DASH/HLS segment plays in its manifest. */
    internal enum class SegmentKind(val label: String) {
        INITIALIZATION("init"),
        MEDIA("media"),
        UNKNOWN("unknown"),
    }

    /**
     * The exact identity a cached segment belongs to: the track, its active
     * rendition/manifest, the full signed segment URL, and its role/timing from
     * the manifest when one has been parsed. Segment authority checks this
     * directly instead of consulting the track-level resolved-stream LRU.
     */
    internal data class SegmentIdentity(
        val mediaId: String,
        val renditionKey: String,
        val manifestUrl: String?,
        val url: String,
        val kind: SegmentKind,
        val ordinal: Int? = null,
        val durationSec: Double? = null,
        val codec: String? = null,
    )

    /** Manifest-derived metadata for one segment URL. */
    internal data class SegmentDescriptor(
        val url: String,
        val kind: SegmentKind,
        val ordinal: Int? = null,
        val durationSec: Double? = null,
        val codec: String? = null,
        val bandwidth: Long? = null,
    )

    private data class ActiveSegmentTarget(
        val renditionKey: String,
        val manifestUrl: String?,
    )

    private class ManifestState(
        val mediaId: String,
        val renditionKey: String,
        val stream: Stream,
        val manifestUrl: String,
        val headers: Map<String, String>,
        val dash: Boolean,
    ) {
        var plans: List<OfflineDash.Plan> = emptyList()
        var activePlan: OfflineDash.Plan? = null
        var descriptors: Map<String, SegmentDescriptor> = emptyMap()
        val observedUrls = LinkedHashSet<String>()
        var manifestJob: Job? = null
        var prefetchJob: Job? = null
        var prefetchStarted = false
        @Volatile var loaded = false
        @Volatile var cancelled = false
    }

    private class SegmentJob(
        val identity: SegmentIdentity,
        val deferred: Deferred<File?>,
    )

    private data class SegmentHandle(
        val identity: SegmentIdentity,
        val existingFile: File? = null,
        val deferred: Deferred<File?>? = null,
    )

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

        /** Set only for DASH/HLS segment records; null for whole-track copies. */
        @Volatile
        var segment: SegmentIdentity? = null

        val isSegment: Boolean
            get() = segment != null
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

    /**
     * Owns every background segment download and DASH prefetch job. Closing a
     * [HandoverDataSource] must never cancel this scope: Media3 closes its
     * DataSource after every initialization/media chunk even when it reuses the
     * same instance for the rest of the track. Jobs are cancelled by [forget],
     * a rendition/target change, or [release] instead.
     */
    private var segmentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segmentSemaphore = Semaphore(MAX_CONCURRENT_SEGMENTS)
    private val segmentCounter = AtomicLong()

    /** Live copies (partial or complete), keyed by exact playback URI. */
    private val recordsByUri = HashMap<String, TrackRecord>()

    /** Which URI each track's record is filed under, so a track can be forgotten by id. */
    private val uriByMediaId = HashMap<String, String>()

    /** In-flight segment downloads, keyed by exact signed segment URL. */
    private val segmentJobsByUrl = HashMap<String, SegmentJob>()

    /** Last decoded representation target per track, from the service or resolver seam. */
    private val activeSegmentRenditions = HashMap<String, ActiveSegmentTarget>()

    /** DASH manifest state and prefetch jobs per active track. */
    private val manifestsByMediaId = HashMap<String, ManifestState>()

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
    internal fun isManifestTracked(mediaId: String): Boolean = mediaId in manifestTracked

    /**
     * Whether an opened HTTP(S) URL should be treated as a manifest segment.
     *
     * [mediaId] is the track being buffered, not necessarily the track whose
     * source is opening (a crossfade's incoming player or a read-ahead opens
     * through the same factory). Once this track's DASH manifest is parsed,
     * only a URL it actually lists is one of its segments; anything else
     * streams as usual instead of being downloaded under the wrong track.
     */
    internal fun shouldCacheSegment(mediaId: String, renditionKey: String?, url: String? = null): Boolean {
        if (mediaId.isEmpty()) return false
        synchronized(lock) {
            val manifest = manifestsByMediaId[mediaId]
            if (url != null && manifest != null && manifest.dash && manifest.plans.isNotEmpty()) {
                val plan = manifest.activePlan
                return if (plan != null) {
                    url in manifest.descriptors
                } else {
                    manifest.plans.any { url == it.initialization || url in it.media }
                }
            }
            if (mediaId in manifestTracked) return true
            if (manifestsByMediaId.containsKey(mediaId)) return true
            if (activeSegmentRenditions.containsKey(mediaId)) return true
            val key = renditionKey
            if (key != null && resolvedStreams[key]?.url?.let(::isManifestUrl) == true) return true
            return resolvedStreams[mediaId]?.url?.let(::isManifestUrl) == true
        }
    }

    /**
     * Marks [mediaId] as manifest-based so its segments are cached on first
     * read rather than the manifest being downloaded as an audio file.
     *
     * [renditionKey] identifies the active rendition (the item's playback URI)
     * and [manifest] supplies the signed manifest URL/headers used to parse
     * the DASH representation actually opened. A different rendition or
     * manifest invalidates the previous target's cached segments and jobs so
     * an old quality can never be reused.
     */
    internal fun markManifestTracked(
        mediaId: String,
        renditionKey: String? = null,
        manifest: Stream? = null,
    ) {
        val key = renditionKey ?: mediaId
        var startState: ManifestState? = null
        synchronized(lock) {
            manifestTracked += mediaId
            val otherRenditions = activeSegmentRenditions[mediaId]?.takeIf { it.renditionKey != key }
            if (otherRenditions != null) {
                invalidateRenditionLocked(
                    mediaId = mediaId,
                    oldRenditionKey = otherRenditions.renditionKey,
                    reason = "rendition changed $key",
                )
            }
            val existingState = manifestsByMediaId[mediaId]
            if (existingState != null && existingState.renditionKey != key) {
                clearManifestStateLocked(mediaId, existingState, "rendition changed")
            }
            val manifestUrl = manifest?.url
            val active = activeSegmentRenditions[mediaId]
            if (active != null && manifestUrl != null &&
                active.manifestUrl != null && active.manifestUrl != manifestUrl
            ) {
                invalidateRenditionLocked(
                    mediaId = mediaId,
                    oldRenditionKey = active.renditionKey,
                    reason = "manifest changed",
                )
            }
            activeSegmentRenditions[mediaId] = ActiveSegmentTarget(key, manifestUrl ?: active?.manifestUrl)
            if (manifest != null) {
                val current = manifestsByMediaId[mediaId]
                if (current != null && current.renditionKey == key && current.manifestUrl == manifest.url) {
                    // Already loading or loaded for this exact target.
                } else {
                    if (current != null) clearManifestStateLocked(mediaId, current, "manifest target changed")
                    val dash = isDashManifest(manifest.url)
                    val state = ManifestState(
                        mediaId = mediaId,
                        renditionKey = key,
                        stream = manifest,
                        manifestUrl = manifest.url,
                        headers = manifest.headers,
                        dash = dash,
                    )
                    manifestsByMediaId[mediaId] = state
                    startState = state.takeIf { dash }
                }
            }
        }
        startState?.let { state ->
            TrackLog.d(
                TAG,
                "manifest tracked for $mediaId rendition=${describeRendition(state.renditionKey)} " +
                    "(${SmartBufferProtocol.describeUrl(state.manifestUrl)})",
                about = mediaId,
            )
            ensureManifestFetch(state)
        }
    }

    /**
     * Removes [mediaId] from manifest tracking, for example when the track is
     * no longer playing.
     */
    internal fun unmarkManifestTracked(mediaId: String) {
        manifestTracked -= mediaId
    }

    private fun clearManifestStateLocked(
        mediaId: String,
        state: ManifestState,
        reason: String,
    ) {
        state.cancelled = true
        state.manifestJob?.cancel()
        state.manifestJob = null
        state.prefetchJob?.cancel()
        state.prefetchJob = null
        if (manifestsByMediaId[mediaId] === state) manifestsByMediaId.remove(mediaId)
        TrackLog.d(
            TAG,
            "manifest prefetch stopped for $mediaId rendition=${describeRendition(state.renditionKey)}: $reason",
            about = mediaId,
        )
    }

    /** Wipes anything a previous process left and claims a fresh directory. */
    fun init(context: Context) = prepare(File(context.cacheDir, DIR_NAME))

    internal fun prepare(directory: File) {
        runCatching {
            directory.mkdirs()
            directory.listFiles()?.forEach { it.deleteRecursively() }
        }
        synchronized(lock) {
            cancelAllSegmentWorkLocked("prepare")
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
            manifestTracked.clear()
            resetSegmentScopeLocked()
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
        val segment = record.segment
        if (segment != null) {
            // Segment authority is explicit and independent of the track-level
            // resolved-stream LRU: the record must be the exact segment URL
            // this track/rendition asked for, and the rendition target must
            // still be the active one.
            if (record.mediaId != segment.mediaId) return false
            if (record.playbackUri != segment.url || record.streamUrl != segment.url) return false
            val active = activeSegmentRenditions[segment.mediaId] ?: return false
            if (active.renditionKey != segment.renditionKey) return false
            if (segment.manifestUrl != null && active.manifestUrl != null &&
                segment.manifestUrl != active.manifestUrl
            ) {
                return false
            }
            val manifest = manifestsByMediaId[segment.mediaId]
            if (manifest != null && manifest.renditionKey == segment.renditionKey) {
                val plan = manifest.activePlan
                if (plan != null) {
                    val descriptor = manifest.descriptors[segment.url] ?: return false
                    if (segment.kind != descriptor.kind) return false
                }
            }
        } else {
            val expected = authoritativeStreamUrlLocked(record.playbackUri, record.mediaId) ?: return false
            if (expected != record.streamUrl) return false
        }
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
     * [TrackRecord], keyed by the exact segment URI and tagged with its
     * [SegmentIdentity], so [acquirePlaybackBuffer] can serve it locally on
     * subsequent reads, including after network loss.
     *
     * Downloads run on the persistent segment scope, are deduplicated per URL
     * (and never overwrite a complete record), are bounded by a semaphore, and
     * are limited to [MAX_SEGMENT_BYTES]. A segment that fails
     * [SEGMENT_MAX_ATTEMPTS] times is given up and its part file removed.
     */
    internal suspend fun downloadSegment(
        playbackUri: String,
        mediaId: String,
        stream: Stream,
        fetcher: SmartBufferFetcher = SmartBufferFetcher(Http.client),
        renditionKey: String? = null,
        kind: SegmentKind? = null,
    ): File? {
        coroutineContext.ensureActive()
        val handle = prepareSegmentDownload(
            segmentUrl = playbackUri,
            mediaId = mediaId,
            renditionKey = renditionKey,
            headers = stream.headers,
            streamOverride = stream,
            descriptorOverride = null,
            forcedKind = kind,
            fetcher = fetcher,
            fromPrefetch = false,
        ) ?: return null
        handle.existingFile?.let { return it }
        val deferred = handle.deferred ?: return null
        return deferred.await()
    }

    /**
     * Called from [HandoverDataSource.open] for every HTTP(S) media segment.
     * It records the active rendition, starts/continues the persistent
     * download without blocking playback, and never cancels anything when the
     * DataSource closes.
     */
    internal fun onSegmentOpened(
        mediaId: String,
        renditionKey: String?,
        segmentUrl: String,
        headers: Map<String, String>,
        fetcher: SmartBufferFetcher = SmartBufferFetcher(Http.client),
    ): SegmentIdentity? = prepareSegmentDownload(
        segmentUrl = segmentUrl,
        mediaId = mediaId,
        renditionKey = renditionKey,
        headers = headers,
        streamOverride = null,
        descriptorOverride = null,
        forcedKind = null,
        fetcher = fetcher,
        fromPrefetch = false,
    )?.identity

    /** Diagnostic accessor used by tests and logs. */
    internal fun segmentIdentityFor(url: String): SegmentIdentity? = synchronized(lock) {
        recordsByUri[url]?.segment
    }

    private fun prepareSegmentDownload(
        segmentUrl: String,
        mediaId: String,
        renditionKey: String?,
        headers: Map<String, String>,
        streamOverride: Stream?,
        descriptorOverride: SegmentDescriptor?,
        forcedKind: SegmentKind?,
        fetcher: SmartBufferFetcher,
        fromPrefetch: Boolean,
    ): SegmentHandle? {
        if (segmentUrl.isEmpty()) return null
        val directory = root ?: return null
        val key = renditionKey
            ?: activeSegmentRenditions[mediaId]?.renditionKey
            ?: mediaId
        var stateToFetch: ManifestState? = null
        var logLine: String? = null
        var logAbout: String? = mediaId.takeIf { it.isNotEmpty() }
        var result: SegmentHandle? = null

        synchronized(lock) {
            val existingActive = activeSegmentRenditions[mediaId]
            val resolvedManifestUrl = resolvedStreams[key]?.url?.takeIf(::isManifestUrl)
            val existingState = manifestsByMediaId[mediaId]?.takeIf { it.renditionKey == key }
            val manifestUrl = existingState?.manifestUrl
                ?: existingActive?.takeIf { it.renditionKey == key }?.manifestUrl
                ?: resolvedManifestUrl

            val targetChanged = existingActive != null && (
                existingActive.renditionKey != key ||
                    (existingActive.manifestUrl != null && manifestUrl != null &&
                        existingActive.manifestUrl != manifestUrl)
                )
            if (targetChanged) {
                val oldKey = existingActive.renditionKey
                invalidateRenditionLocked(
                    mediaId = mediaId,
                    oldRenditionKey = oldKey,
                    reason = "segment target changed to rendition=${describeRendition(key)}",
                )
            }
            val stateOtherRendition = manifestsByMediaId[mediaId]
            if (stateOtherRendition != null && stateOtherRendition.renditionKey != key) {
                clearManifestStateLocked(mediaId, stateOtherRendition, "rendition changed")
            }

            var manifestState = manifestsByMediaId[mediaId]?.takeIf { it.renditionKey == key }
            if (manifestState == null && manifestUrl != null && isDashManifest(manifestUrl)) {
                val resolved = resolvedStreams[key]
                val manifestStream = if (resolved != null && resolved.url == manifestUrl) {
                    resolved
                } else {
                    Stream(url = manifestUrl, headers = headers)
                }
                manifestState = ManifestState(
                    mediaId = mediaId,
                    renditionKey = key,
                    stream = manifestStream,
                    manifestUrl = manifestUrl,
                    headers = manifestStream.headers,
                    dash = true,
                ).also { manifestsByMediaId[mediaId] = it }
            }
            activeSegmentRenditions[mediaId] =
                ActiveSegmentTarget(key, manifestUrl ?: manifestState?.manifestUrl)

            if (manifestState != null) {
                manifestState.observedUrls += segmentUrl
                if (!manifestState.loaded && manifestState.manifestJob == null && manifestState.dash) {
                    stateToFetch = manifestState
                }
                if (manifestState.activePlan == null && manifestState.plans.isNotEmpty()) {
                    selectActivePlanLocked(manifestState)
                }
            }

            val descriptor = descriptorOverride
                ?: manifestState?.descriptors?.get(segmentUrl)
            val kind = descriptor?.kind ?: forcedKind ?: SegmentKind.UNKNOWN
            val identity = SegmentIdentity(
                mediaId = mediaId,
                renditionKey = key,
                manifestUrl = manifestState?.manifestUrl ?: manifestUrl,
                url = segmentUrl,
                kind = kind,
                ordinal = descriptor?.ordinal,
                durationSec = descriptor?.durationSec,
                codec = descriptor?.codec,
            )

            val existingRecord = recordsByUri[segmentUrl]
            if (existingRecord?.segment != null &&
                sameSegmentTarget(existingRecord.segment!!, identity)
            ) {
                existingRecord.segment = existingRecord.segment!!.copy(
                    kind = identity.kind,
                    ordinal = identity.ordinal,
                    durationSec = identity.durationSec,
                    codec = identity.codec,
                    manifestUrl = existingRecord.segment!!.manifestUrl ?: identity.manifestUrl,
                )
            }

            val existingJob = segmentJobsByUrl[segmentUrl]
            if (existingJob != null) {
                if (sameSegmentTarget(existingJob.identity, identity)) {
                    logLine = "segment download already in flight for $mediaId " +
                        "rendition=${describeRendition(key)} kind=${kind.label} " +
                        "(${SmartBufferProtocol.describeUrl(segmentUrl)})"
                    result = SegmentHandle(identity, deferred = existingJob.deferred)
                    if (!fromPrefetch && manifestState?.activePlan != null) {
                        ensurePrefetchLocked(manifestState)
                    }
                    return@synchronized
                }
                segmentJobsByUrl.remove(segmentUrl)
                existingJob.deferred.cancel()
            }

            val usableRecord = if (existingRecord != null &&
                existingRecord.segment != null &&
                sameSegmentTarget(existingRecord.segment!!, identity) &&
                recordUsableLocked(existingRecord) &&
                isCompleteLocked(existingRecord)
            ) {
                existingRecord
            } else {
                null
            }
            if (usableRecord != null) {
                logLine = "segment cache hit for $mediaId rendition=${describeRendition(key)} " +
                    "kind=${identity.kind.label} bytes=${usableRecord.totalBytes} " +
                    "(${SmartBufferProtocol.describeUrl(segmentUrl)})"
                result = SegmentHandle(identity, existingFile = usableRecord.file)
                if (!fromPrefetch && manifestState?.activePlan != null) {
                    ensurePrefetchLocked(manifestState)
                }
                return@synchronized
            }

            if (existingRecord != null && recordsByUri[segmentUrl] === existingRecord) {
                recordsByUri.remove(segmentUrl)
                retireRecordLocked(existingRecord)
            }

            val stream = (streamOverride ?: Stream(
                url = segmentUrl,
                headers = headers,
                format = descriptor?.codec?.let { StreamFormat(codec = it) },
            )).let { if (it.url == segmentUrl) it else it.copy(url = segmentUrl) }
            val hint = SmartBufferProtocol.contentLengthFromQuery(segmentUrl)
            if (hint != null && hint > MAX_SEGMENT_BYTES) {
                logLine = "segment refused for $mediaId: contentLength=$hint exceeds $MAX_SEGMENT_BYTES " +
                    "(${SmartBufferProtocol.describeUrl(segmentUrl)})"
                result = null
                return@synchronized
            }
            if (hint != null && directory.usableSpace < hint + MIN_HEADROOM_BYTES) {
                logLine = "segment refused for $mediaId: not enough storage for $hint bytes " +
                    "(${SmartBufferProtocol.describeUrl(segmentUrl)})"
                result = null
                return@synchronized
            }

            val part = File(directory, "seg-${tokenFor(mediaId)}-${segmentCounter.incrementAndGet()}.part")
            val record = TrackRecord(
                mediaId = mediaId,
                playbackUri = segmentUrl,
                streamUrl = segmentUrl,
                run = 0L,
                file = part,
                totalBytes = hint ?: 0L,
                availablePrefix = 0L,
                complete = false,
            )
            record.segment = identity
            record.files += part
            record.profile = SmartBufferProtocol.profileFor(
                format = stream.format,
                durationSec = descriptor?.durationSec?.toInt(),
                totalBytes = hint,
                url = segmentUrl,
            )
            fetcher.profile = record.profile
            recordsByUri[segmentUrl] = record

            val scope = segmentScope
            lateinit var deferred: Deferred<File?>
            deferred = scope.async(start = CoroutineStart.LAZY) {
                try {
                    runSegmentDownload(
                        record = record,
                        identity = identity,
                        stream = stream,
                        hint = hint,
                        fetcher = fetcher,
                    )
                } finally {
                    synchronized(lock) {
                        val current = segmentJobsByUrl[segmentUrl]
                        if (current?.deferred === deferred) segmentJobsByUrl.remove(segmentUrl)
                    }
                }
            }
            segmentJobsByUrl[segmentUrl] = SegmentJob(identity, deferred)
            deferred.start()
            if (!fromPrefetch && manifestState?.activePlan != null) {
                // Start look-ahead only once this segment is registered, so the
                // prefetch plan reuses this job instead of racing a duplicate.
                ensurePrefetchLocked(manifestState)
            }
            logLine = "segment download queued for $mediaId rendition=${describeRendition(key)} " +
                "kind=${identity.kind.label}" +
                (identity.ordinal?.let { " ordinal=$it" } ?: "") +
                (identity.durationSec?.let { " duration=${"%.3f".format(Locale.ROOT, it)}s" } ?: "") +
                " contentLength=${hint ?: "unknown"} " +
                "(${SmartBufferProtocol.describeUrl(segmentUrl)})"
            result = SegmentHandle(identity, deferred = deferred)
        }

        logLine?.let { TrackLog.d(TAG, it, about = logAbout) }
        stateToFetch?.let { ensureManifestFetch(it) }
        return result
    }

    private fun sameSegmentTarget(a: SegmentIdentity, b: SegmentIdentity): Boolean =
        a.mediaId == b.mediaId &&
            a.renditionKey == b.renditionKey &&
            a.url == b.url &&
            (a.manifestUrl == null || b.manifestUrl == null || a.manifestUrl == b.manifestUrl)

    private suspend fun runSegmentDownload(
        record: TrackRecord,
        identity: SegmentIdentity,
        stream: Stream,
        hint: Long?,
        fetcher: SmartBufferFetcher,
    ): File? {
        val directory = root ?: return null
        val startedAt = System.nanoTime()
        val part = record.file
        var attempt = 0
        var lastWritten = 0L
        var lastLoggedAt = 0L
        var published = false
        val identityLog = "mediaId=${identity.mediaId} rendition=${describeRendition(identity.renditionKey)} " +
            "kind=${identity.kind.label}" +
            (identity.ordinal?.let { " ordinal=$it" } ?: "") +
            (identity.durationSec?.let { " duration=${"%.3f".format(Locale.ROOT, it)}s" } ?: "") +
            " url=${SmartBufferProtocol.describeUrl(identity.url)}"

        try {
            return segmentSemaphore.withPermit {
                coroutineContext.ensureActive()
                runCatching {
                    directory.mkdirs()
                    if (!part.exists()) part.createNewFile()
                }
                while (true) {
                    if (attempt > 0) {
                        val backoff = minOf(
                            RETRY_DELAY_MS * (1L shl minOf(attempt - 1, 3)),
                            MAX_RETRY_DELAY_MS,
                        )
                        if (backoff > 0) delay(backoff)
                    }
                    try {
                        coroutineContext.ensureActive()
                        val totalWritten = fetcher.fetch(
                            url = stream.url,
                            headers = stream.headers,
                            destination = part,
                            totalHint = hint,
                            onRefusal = { code ->
                                TrackLog.d(
                                    TAG,
                                    "segment refused HTTP $code at ${part.length()} bytes ($identityLog)",
                                    about = identity.mediaId.takeIf { it.isNotEmpty() },
                                )
                            },
                            onProgress = { written, declaredTotal ->
                                if (written > MAX_SEGMENT_BYTES || declaredTotal > MAX_SEGMENT_BYTES) {
                                    throw IOException(
                                        "segment exceeds $MAX_SEGMENT_BYTES bytes " +
                                            "(written=$written, declared=$declaredTotal)",
                                    )
                                }
                                if (directory.usableSpace < MIN_HEADROOM_BYTES) {
                                    throw IOException("temporary storage is nearly full")
                                }
                                if (written > lastWritten) lastWritten = written
                                val total = declaredTotal.takeIf { it > 0 } ?: hint ?: 0
                                if (written - lastLoggedAt >= PROGRESS_LOG_BYTES ||
                                    (total > 0 && written >= total)
                                ) {
                                    lastLoggedAt = written
                                    TrackLog.d(
                                        TAG,
                                        "segment buffered $written/$total bytes ($identityLog)",
                                        about = identity.mediaId.takeIf { it.isNotEmpty() },
                                    )
                                }
                                synchronized(lock) {
                                    if (recordsByUri[identity.url] === record &&
                                        !record.retired && !record.failed
                                    ) {
                                        record.availablePrefix = written.coerceAtLeast(0)
                                        if (total > 0) record.totalBytes = total
                                    }
                                }
                            },
                            isHolding = { holding },
                        )
                        if (totalWritten <= 0) throw IOException("segment download returned no bytes")
                        if (totalWritten > MAX_SEGMENT_BYTES) {
                            throw IOException("segment is $totalWritten bytes, over the segment ceiling")
                        }
                        if (part.length() != totalWritten) {
                            throw IOException("incomplete segment file: ${part.length()} of $totalWritten bytes")
                        }
                        coroutineContext.ensureActive()
                        val ready = File(directory, "${part.name.removeSuffix(".part")}.m4s")
                        runCatching { if (ready.exists()) ready.delete() }
                        if (!part.renameTo(ready)) {
                            throw IOException("could not publish segment file of $totalWritten bytes")
                        }
                        val publishedOk = synchronized(lock) {
                            val active = activeSegmentRenditions[identity.mediaId]
                            val targetOk = active != null &&
                                active.renditionKey == identity.renditionKey &&
                                !(identity.manifestUrl != null && active.manifestUrl != null &&
                                    identity.manifestUrl != active.manifestUrl)
                            val manifestGone = manifestsByMediaId[identity.mediaId]?.let {
                                it.cancelled || it.renditionKey != identity.renditionKey
                            } == true
                            if (record.retired || record.failed ||
                                recordsByUri[identity.url] !== record ||
                                manifestGone || !targetOk
                            ) {
                                false
                            } else {
                                record.files.remove(part)
                                record.files.add(ready)
                                record.file = ready
                                record.totalBytes = totalWritten
                                record.availablePrefix = totalWritten
                                record.complete = true
                                true
                            }
                        }
                        if (!publishedOk) {
                            runCatching { ready.delete() }
                            TrackLog.d(
                                TAG,
                                "segment download discarded stale result after target changed ($identityLog)",
                                about = identity.mediaId.takeIf { it.isNotEmpty() },
                            )
                            return@withPermit null
                        }
                        published = true
                        TrackLog.d(
                            TAG,
                            "segment verified complete bytes=$totalWritten in " +
                                "${(System.nanoTime() - startedAt) / 1_000_000}ms ($identityLog)",
                            about = identity.mediaId.takeIf { it.isNotEmpty() },
                        )
                        return@withPermit ready
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        attempt++
                        TrackLog.w(
                            TAG,
                            "segment attempt $attempt failed for $identityLog: ${e.message}",
                            about = identity.mediaId.takeIf { it.isNotEmpty() },
                        )
                        if (attempt >= SEGMENT_MAX_ATTEMPTS) {
                            TrackLog.d(
                                TAG,
                                "segment download gave up at $lastWritten bytes ($identityLog)",
                                about = identity.mediaId.takeIf { it.isNotEmpty() },
                            )
                            return@withPermit null
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
        } catch (e: CancellationException) {
            TrackLog.d(
                TAG,
                "segment download cancelled at ${part.length()} bytes ($identityLog)",
                about = identity.mediaId.takeIf { it.isNotEmpty() },
            )
            throw e
        } finally {
            if (!published) {
                synchronized(lock) {
                    if (recordsByUri[identity.url] === record) recordsByUri.remove(identity.url)
                    record.failed = true
                    retireRecordLocked(record)
                }
            }
        }
    }

    private fun isManifestUrl(url: String): Boolean =
        StreamContainer.manifestMimeOf(url) != null

    private fun isDashManifest(url: String): Boolean =
        OfflineDash.handles(url) || StreamContainer.manifestMimeOf(url) == "application/dash+xml"

    private fun describeRendition(key: String): String =
        if (key.isEmpty()) "default" else SmartBufferProtocol.describeUrl(key)

    private fun ensureManifestFetch(state: ManifestState) {
        if (!state.dash || state.cancelled) return
        synchronized(lock) {
            if (state.cancelled || manifestsByMediaId[state.mediaId] !== state) return
            if (state.manifestJob?.isActive == true) return
            if (state.loaded && state.plans.isNotEmpty()) return
            val scope = segmentScope
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    fetchAndApplyManifest(state)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    TrackLog.w(
                        TAG,
                        "manifest fetch failed for ${state.mediaId} " +
                            "rendition=${describeRendition(state.renditionKey)}: ${e.message}",
                        about = state.mediaId,
                    )
                } finally {
                    state.loaded = true
                    synchronized(lock) {
                        if (state.manifestJob === job) state.manifestJob = null
                    }
                }
            }
            state.manifestJob = job
            job.start()
        }
    }

    private suspend fun fetchAndApplyManifest(state: ManifestState) {
        val body = TidalDashStore.manifestText(state.manifestUrl) ?: run {
            val request = Request.Builder()
                .url(state.manifestUrl)
                .header("Accept-Encoding", "identity")
                .apply { state.headers.forEach { (name, value) -> header(name, value) } }
                .build()
            Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("manifest HTTP ${response.code}")
                }
                response.body?.string() ?: throw IOException("empty manifest body")
            }
        }
        val plans = OfflineDash.plans(body).map { OfflineDash.resolvePlan(it, state.manifestUrl) }
        var active: OfflineDash.Plan? = null
        synchronized(lock) {
            if (state.cancelled || manifestsByMediaId[state.mediaId] !== state) return
            state.plans = plans
            state.descriptors = emptyMap()
            state.activePlan = null
            state.prefetchStarted = false
            selectActivePlanLocked(state)
            active = state.activePlan
            if (active != null) ensurePrefetchLocked(state)
        }
        val chosen = active
        if (chosen == null) {
            TrackLog.d(
                TAG,
                "manifest parsed for ${state.mediaId} " +
                    "rendition=${describeRendition(state.renditionKey)}: ${plans.size} representation(s); " +
                    "waiting for the player's first segment to choose one " +
                    "(${SmartBufferProtocol.describeUrl(state.manifestUrl)})",
                about = state.mediaId,
            )
        } else {
            TrackLog.d(
                TAG,
                "manifest active representation for ${state.mediaId} " +
                    "rendition=${describeRendition(state.renditionKey)} id=${chosen.id ?: "?"} " +
                    "codecs=${chosen.codecs ?: "unknown"} bandwidth=${chosen.bandwidth} " +
                    "initialization=${SmartBufferProtocol.describeUrl(chosen.initialization)} " +
                    "mediaSegments=${chosen.media.size} " +
                    "firstDuration=${chosen.seconds.firstOrNull() ?: 0.0} " +
                    "lastDuration=${chosen.seconds.lastOrNull() ?: 0.0}",
                about = state.mediaId,
            )
        }
    }

    private fun selectActivePlanLocked(state: ManifestState) {
        if (state.activePlan != null || state.plans.isEmpty() || state.observedUrls.isEmpty()) return
        val observed = state.observedUrls
        val matched = state.plans.filter { plan ->
            plan.initialization in observed || plan.media.any { it in observed }
        }
        val mediaMatched = matched.filter { plan -> plan.media.any { it in observed } }
        val narrowed = if (mediaMatched.isNotEmpty()) mediaMatched else matched
        if (narrowed.size != 1) return
        setActivePlanLocked(state, narrowed.single())
    }

    private fun setActivePlanLocked(state: ManifestState, plan: OfflineDash.Plan) {
        val descriptors = LinkedHashMap<String, SegmentDescriptor>()
        val codec = OfflineDash.codecName(plan.codecs)
        descriptors[plan.initialization] = SegmentDescriptor(
            url = plan.initialization,
            kind = SegmentKind.INITIALIZATION,
            ordinal = 0,
            durationSec = null,
            codec = codec,
            bandwidth = plan.bandwidth,
        )
        plan.media.forEachIndexed { index, url ->
            if (url != plan.initialization) {
                descriptors[url] = SegmentDescriptor(
                    url = url,
                    kind = SegmentKind.MEDIA,
                    ordinal = index + 1,
                    durationSec = plan.seconds.getOrNull(index),
                    codec = codec,
                    bandwidth = plan.bandwidth,
                )
            }
        }
        state.activePlan = plan
        state.descriptors = descriptors
        state.prefetchStarted = false
        descriptors.forEach { (url, descriptor) ->
            val record = recordsByUri[url] ?: return@forEach
            val segment = record.segment ?: return@forEach
            if (segment.mediaId == state.mediaId && segment.renditionKey == state.renditionKey) {
                record.segment = segment.copy(
                    manifestUrl = segment.manifestUrl ?: state.manifestUrl,
                    kind = descriptor.kind,
                    ordinal = descriptor.ordinal,
                    durationSec = descriptor.durationSec,
                    codec = descriptor.codec,
                )
            }
        }
        TrackLog.d(
            TAG,
            "segment plan selected for ${state.mediaId} rendition=${describeRendition(state.renditionKey)} " +
                "kind=init+media segments=${plan.media.size} codec=${codec ?: "unknown"} " +
                "initialization=${SmartBufferProtocol.describeUrl(plan.initialization)}",
            about = state.mediaId,
        )
    }

    private fun ensurePrefetchLocked(state: ManifestState) {
        if (state.cancelled || !state.dash || state.activePlan == null || state.prefetchStarted) return
        if (manifestsByMediaId[state.mediaId] !== state) return
        state.prefetchStarted = true
        val plan = state.activePlan!!
        val scope = segmentScope
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                prefetchPlan(state, plan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                TrackLog.w(
                    TAG,
                    "segment prefetch stopped for ${state.mediaId} " +
                        "rendition=${describeRendition(state.renditionKey)}: ${e.message}",
                    about = state.mediaId,
                )
            } finally {
                synchronized(lock) {
                    if (state.prefetchJob === job) state.prefetchJob = null
                }
            }
        }
        state.prefetchJob = job
        job.start()
    }

    private suspend fun prefetchPlan(state: ManifestState, plan: OfflineDash.Plan) {
        val codec = OfflineDash.codecName(plan.codecs)
        val ordered = ArrayList<SegmentDescriptor>(plan.media.size + 1)
        ordered += SegmentDescriptor(
            url = plan.initialization,
            kind = SegmentKind.INITIALIZATION,
            ordinal = 0,
            codec = codec,
            bandwidth = plan.bandwidth,
        )
        plan.media.forEachIndexed { index, url ->
            if (url != plan.initialization) {
                ordered += SegmentDescriptor(
                    url = url,
                    kind = SegmentKind.MEDIA,
                    ordinal = index + 1,
                    durationSec = plan.seconds.getOrNull(index),
                    codec = codec,
                    bandwidth = plan.bandwidth,
                )
            }
        }
        TrackLog.d(
            TAG,
            "segment prefetch starting for ${state.mediaId} " +
                "rendition=${describeRendition(state.renditionKey)} segments=${ordered.size} " +
                "window=$MAX_CONCURRENT_SEGMENTS",
            about = state.mediaId,
        )
        val inFlight = ArrayDeque<Deferred<File?>>()
        var index = 0
        while (index < ordered.size) {
            coroutineContext.ensureActive()
            val stillActive = synchronized(lock) {
                !state.cancelled &&
                    manifestsByMediaId[state.mediaId] === state &&
                    state.activePlan === plan
            }
            if (!stillActive) return
            while (inFlight.size < MAX_CONCURRENT_SEGMENTS && index < ordered.size) {
                val descriptor = ordered[index++]
                val stream = Stream(
                    url = descriptor.url,
                    headers = state.headers,
                    format = descriptor.codec?.let { StreamFormat(codec = it) },
                    durationSec = descriptor.durationSec?.toInt(),
                )
                val handle = prepareSegmentDownload(
                    segmentUrl = descriptor.url,
                    mediaId = state.mediaId,
                    renditionKey = state.renditionKey,
                    headers = state.headers,
                    streamOverride = stream,
                    descriptorOverride = descriptor,
                    forcedKind = descriptor.kind,
                    fetcher = SmartBufferFetcher(Http.client),
                    fromPrefetch = true,
                )
                handle?.deferred?.let { inFlight.addLast(it) }
            }
            if (inFlight.isNotEmpty()) {
                val next = inFlight.removeFirst()
                val file = next.await()
                if (file == null) {
                    TrackLog.d(
                        TAG,
                        "segment prefetch could not cache a segment for ${state.mediaId} " +
                            "rendition=${describeRendition(state.renditionKey)}",
                        about = state.mediaId,
                    )
                }
            }
        }
        TrackLog.d(
            TAG,
            "segment prefetch complete for ${state.mediaId} " +
                "rendition=${describeRendition(state.renditionKey)} segments=${ordered.size}",
            about = state.mediaId,
        )
    }

    private fun invalidateRenditionLocked(
        mediaId: String,
        oldRenditionKey: String,
        reason: String,
    ) {
        manifestsByMediaId.remove(mediaId)?.let { state ->
            state.cancelled = true
            state.manifestJob?.cancel()
            state.manifestJob = null
            state.prefetchJob?.cancel()
            state.prefetchJob = null
        }
        val jobs = segmentJobsByUrl.entries
            .filter { it.value.identity.mediaId == mediaId }
            .map { it.key to it.value }
        jobs.forEach { (url, job) ->
            segmentJobsByUrl.remove(url)
            job.deferred.cancel()
        }
        val records = recordsByUri.entries.filter { (_, record) ->
            record.segment?.mediaId == mediaId
        }
        records.forEach { (uri, record) ->
            if (recordsByUri[uri] === record) recordsByUri.remove(uri)
            retireRecordLocked(record)
        }
        val active = activeSegmentRenditions[mediaId]
        if (active == null || active.renditionKey == oldRenditionKey) {
            activeSegmentRenditions.remove(mediaId)
        }
        TrackLog.d(
            TAG,
            "invalidated segments for $mediaId rendition=${describeRendition(oldRenditionKey)}: " +
                "$reason (jobs=${jobs.size}, records=${records.size})",
            about = mediaId,
        )
    }

    private fun cancelAllSegmentWorkLocked(reason: String) {
        manifestsByMediaId.values.forEach { state ->
            state.cancelled = true
            state.manifestJob?.cancel()
            state.prefetchJob?.cancel()
        }
        manifestsByMediaId.clear()
        val jobs = segmentJobsByUrl.size
        val entries = segmentJobsByUrl.values.toList()
        segmentJobsByUrl.clear()
        entries.forEach { it.deferred.cancel() }
        activeSegmentRenditions.clear()
        if (jobs > 0) {
            TrackLog.d(TAG, "cancelled $jobs in-flight segment download(s): $reason")
        }
    }

    private fun resetSegmentScopeLocked() {
        runCatching { segmentScope.cancel() }
        segmentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

    /** Drops [mediaId]'s copies (track and cached segments) and cancels its jobs. */
    fun forget(mediaId: String?) {
        if (mediaId == null) return
        synchronized(lock) {
            if (activeRunMediaId == mediaId) {
                activeRun = runCounter.incrementAndGet()
                activeRunMediaId = null
            }
            clearManifestStateForMediaLocked(mediaId, "forget")
            cancelSegmentWorkForMediaLocked(mediaId, "forget")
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

    private fun clearManifestStateForMediaLocked(mediaId: String, reason: String) {
        manifestsByMediaId.remove(mediaId)?.let { state ->
            state.cancelled = true
            state.manifestJob?.cancel()
            state.manifestJob = null
            state.prefetchJob?.cancel()
            state.prefetchJob = null
            TrackLog.d(
                TAG,
                "manifest state cleared for $mediaId rendition=${describeRendition(state.renditionKey)}: $reason",
                about = mediaId,
            )
        }
    }

    private fun cancelSegmentWorkForMediaLocked(mediaId: String, reason: String) {
        val jobs = segmentJobsByUrl.entries
            .filter { it.value.identity.mediaId == mediaId }
            .map { it.key to it.value }
        jobs.forEach { (url, job) ->
            segmentJobsByUrl.remove(url)
            job.deferred.cancel()
        }
        if (activeSegmentRenditions.remove(mediaId) != null || jobs.isNotEmpty()) {
            TrackLog.d(
                TAG,
                "cancelled segments for $mediaId: $reason (jobs=${jobs.size})",
                about = mediaId,
            )
        }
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
            cancelAllSegmentWorkLocked("release")
            val all = recordsByUri.values.toList()
            recordsByUri.clear()
            uriByMediaId.clear()
            resolvedStreams.clear()
            manifestTracked.clear()
            all.forEach { retireRecordLocked(it) }
            val keep = all.filter { it.pins > 0 }.flatMap { it.files }.toSet()
            val dir = root
            root = null
            holding = false
            _status.value = Status(null, State.IDLE, 0, 0)
            dir?.listFiles()?.forEach { file ->
                if (file !in keep) runCatching { file.deleteRecursively() }
            }
            resetSegmentScopeLocked()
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
     * [mediaIdProvider] supplies the active track's media id and
     * [renditionKeyProvider] the active playback URI/rendition so segment
     * downloads and manifest prefetch are filed under the exact track and
     * rendition the player is using.
     */
    @OptIn(UnstableApi::class)
    class DataSourceFactory(
        private val upstream: DataSource.Factory,
        private val mediaIdProvider: () -> String? = { null },
        private val renditionKeyProvider: () -> String? = { null },
        /**
         * Whether Smart Track Buffering is on. While it is off, an open with
         * no copy on file goes straight to [upstream], so streaming is exactly
         * what it was before this feature existed.
         */
        private val enabled: () -> Boolean = { true },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            HandoverDataSource(upstream, mediaIdProvider, renditionKeyProvider, enabled)
    }

    /** Whether any copy (whole track or segment) is filed under [playbackUri]. */
    private fun hasRecordFor(playbackUri: String): Boolean =
        playbackUri.isNotEmpty() && synchronized(lock) { recordsByUri.containsKey(playbackUri) }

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
        private val upstreamFactory: DataSource.Factory,
        private val mediaIdProvider: () -> String?,
        private val renditionKeyProvider: () -> String?,
        private val enabled: () -> Boolean,
    ) : DataSource {
        private val listeners = java.util.concurrent.CopyOnWriteArrayList<TransferListener>()
        private var openedSpec: DataSpec? = null

        /** The plain upstream source used while buffering is off and nothing is on file. */
        private var direct: DataSource? = null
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
                val localUri = payload.uri.toString()
                val identity = segmentIdentityFor(localUri)
                TrackLog.d(
                    TAG,
                    "local open at position=$position length=$length" +
                        (identity?.let {
                            " segment=${it.kind.label} ordinal=${it.ordinal ?: "?"} " +
                                "codec=${it.codec ?: "unknown"} " +
                                "rendition=${describeRendition(it.renditionKey)}"
                        } ?: "") +
                        " (${SmartBufferProtocol.describeUrl(localUri)})",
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
            direct?.addTransferListener(transferListener)
            (engine.activeChannel as? MediaChannel)?.source?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            closeDirect()
            val scheme = dataSpec.uri.scheme
            val playbackUri = if (scheme == "file" || scheme == "content") "" else dataSpec.uri.toString()
            openedSpec = dataSpec

            // Off, and nothing on file for this URI (a copy handed over before
            // the switch was turned off still has to be read to its end): the
            // engine has nothing to add, so it is not on the streaming path.
            if (!enabled() && !hasRecordFor(playbackUri)) {
                val source = upstreamFactory.createDataSource()
                listeners.forEach { runCatching { source.addTransferListener(it) } }
                direct = source
                return source.open(dataSpec)
            }

            val mediaId = mediaIdProvider() ?: ""
            val renditionKey = renditionKeyProvider() ?: mediaId

            // For HTTPS manifest media segment URLs (DASH/HLS), register the
            // segment on the buffer's persistent scope so it is downloaded and
            // cached independently of this DataSource's lifetime. Media3 closes
            // its DataSource after every initialization/media chunk and reuses
            // it for the next chunk, so close() below must never cancel this.
            if ((scheme == "https" || scheme == "http") &&
                isMediaSegmentUrl(playbackUri) &&
                shouldCacheSegment(mediaId, renditionKey, playbackUri)
            ) {
                SmartTrackBuffer.onSegmentOpened(
                    mediaId = mediaId,
                    renditionKey = renditionKey,
                    segmentUrl = playbackUri,
                    headers = dataSpec.httpRequestHeaders,
                )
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

        private fun closeDirect() {
            val source = direct ?: return
            direct = null
            source.close()
        }

        override fun close() {
            // Deliberately does not cancel any segment download or prefetch job:
            // Media3 closes this DataSource between chunks. Only engine.close()
            // ends the currently open upstream/local handle.
            try {
                closeDirect()
            } finally {
                engine.close()
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            direct?.read(buffer, offset, length) ?: engine.read(buffer, offset, length)

        override fun getUri(): android.net.Uri? =
            direct?.uri
                ?: (engine.activeChannel as? MediaChannel)?.source?.uri
                ?: engine.activeChannel?.let { openedSpec?.uri }
                ?: openedSpec?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            direct?.responseHeaders
                ?: (engine.activeChannel as? MediaChannel)?.source?.responseHeaders
                ?: emptyMap()
    }
}
