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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Smart Track Buffering's storage, lifecycle and handover.
 *
 * The playing track is copied into a private, disposable file while it streams.
 * Once the copy is whole, playback continues out of it without the player's
 * source being rebuilt at all: [AudioCache]'s data source hands the reads over
 * from the network stream to the file mid-open, at the byte it has reached. The
 * extractor and decoder never notice, which is the difference between this and
 * a `replaceMediaItem` swap — there is no gap to hear.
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
 * Two things, both checked by [copyForPlayback] at the moment of handover:
 * the file is exactly as long as the copy that was committed, and playback is
 * still pinned to the very stream it was copied from. The second is what keeps
 * a copy of one rendition from being spliced into another under the same URI
 * marker; the authoritative URL recorded at the resolver seam, with
 * [StreamChoice] as the fallback for direct callers, is the record of what is
 * being read.
 *
 * Copies are keyed by the playback URI they were made for, exactly as the data
 * source will see it again. A URI that differs by even a query parameter (an
 * upgrade marker, a mix, a capped copy) is a different rendition and gets no
 * handover.
 *
 * Files are never deleted under a reader: [acquireCopyForPlayback] pins a file
 * for the lifetime of a handover source, and [forget]/[release] retire it to be
 * deleted when the last reader closes. A superseded download cannot register or
 * publish after a newer run starts because every run has an id checked under
 * the same lock, and every invocation writes to its own uniquely named part and
 * final file.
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
    data class Stream(val url: String, val headers: Map<String, String> = emptyMap())

    /** A whole copy on disk, and the playback URI it belongs to. */
    data class BufferedCopy(
        val mediaId: String,
        val playbackUri: String,
        val streamUrl: String,
        val file: File,
        val totalBytes: Long,
    )

    private const val DIR_NAME = "smart_buffer"
    private const val MAX_ATTEMPTS = 3
    private const val RETRY_DELAY_MS = 2_000L
    private const val MIN_HEADROOM_BYTES = 32L * 1024 * 1024
    internal const val MAX_TRACK_BYTES = 512L * 1024 * 1024
    private const val HEAD_BYTES = 64
    private const val TAG = "BitChord"
    private const val MAX_RESOLVED_STREAMS = 128

    private val _status = MutableStateFlow(Status(null, State.IDLE, 0, 0))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Guards copies, readers and run publication. */
    private val lock = Any()

    /** Whole copies, keyed by the playback URI they were made for. */
    private val copies = ConcurrentHashMap<String, BufferedCopy>()

    /** Which URI each track's copy is filed under, so a track can be forgotten by id. */
    private val copiesByMediaId = ConcurrentHashMap<String, String>()

    /** Authoritative resolved stream per exact playback URI, from the resolver seam. */
    private val resolvedStreams = LinkedHashMap<String, Stream>(16, 0.75f, true)

    /** Number of handover sources currently reading each file. */
    private val readers = ConcurrentHashMap<File, Int>()

    /** Files whose copies were retired while a reader still held them. */
    private val retired = ConcurrentHashMap.newKeySet<File>()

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

    fun setHolding(value: Boolean) {
        holding = value
    }

    /** Wipes anything a previous process left and claims a fresh directory. */
    fun init(context: Context) = prepare(File(context.cacheDir, DIR_NAME))

    internal fun prepare(directory: File) {
        runCatching {
            directory.mkdirs()
            directory.listFiles()?.forEach { it.deleteRecursively() }
        }
        synchronized(lock) {
            copies.clear()
            copiesByMediaId.clear()
            resolvedStreams.clear()
            readers.clear()
            retired.clear()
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
     *
     * Read by [AudioCache]'s read-ahead, which otherwise fills the next track's
     * cache entry at the same time. The current track is the one that has to
     * survive a dropped connection, so it goes first; the next track still gets
     * its small head preload.
     */
    fun holdsBandwidthForCurrentTrack(): Boolean {
        if (!isEnabled()) return false
        val state = _status.value.state
        return state == State.BUFFERING || state == State.PARTIALLY_BUFFERED
    }

    /**
     * Records the URL the resolver really handed to the player for [playbackUri].
     *
     * Called at the resolving data source's seam, where both the virtual
     * playback URI and the actual stream URI/headers are in hand. The copy uses
     * this same stream, and [copyForPlayback] requires that playback is still
     * reading it, rather than re-resolving a possibly different rendition.
     */
    fun recordResolvedStream(playbackUri: String, url: String, headers: Map<String, String>) {
        if (playbackUri.isEmpty() || url.isEmpty()) return
        synchronized(lock) {
            while (resolvedStreams.size >= MAX_RESOLVED_STREAMS) {
                resolvedStreams.entries.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
            }
            resolvedStreams[playbackUri] = Stream(url, headers)
        }
    }

    /** The stream the resolver served for [playbackUri], if it has been seen. */
    fun resolvedStreamOf(playbackUri: String): Stream? =
        synchronized(lock) { resolvedStreams[playbackUri] }

    /**
     * The whole copy of the track [uri] is playing, if one is ready and still
     * describes the bytes being read.
     *
     * Deliberately strict. A copy that is short, or that was made from a
     * different stream than playback is now pinned to, is no copy at all: the
     * handover splices bytes into a stream the decoder has already been reading,
     * and the one failure that must never happen is a splice at a byte that
     * disagrees.
     */
    fun copyForPlayback(uri: String): BufferedCopy? =
        synchronized(lock) { validCopyLocked(uri) }

    /**
     * Pins the valid copy for [uri] for one handover source.
     *
     * The returned file will not be deleted until the matching [releaseCopy]
     * is called, even if the copy is forgotten or the service is released in
     * between.
     */
    internal fun acquireCopyForPlayback(uri: String): BufferedCopy? = synchronized(lock) {
        val copy = validCopyLocked(uri) ?: return@synchronized null
        readers.merge(copy.file, 1, Int::plus)
        copy
    }

    /** Releases one reader pin taken by [acquireCopyForPlayback]. */
    internal fun releaseCopy(copy: BufferedCopy) {
        synchronized(lock) { releaseFileLocked(copy.file) }
    }

    private fun validCopyLocked(uri: String): BufferedCopy? {
        val copy = copies[uri] ?: return null
        if (!copy.file.isFile) return null
        if (copy.totalBytes <= 0 || copy.file.length() != copy.totalBytes) return null
        // The resolver seam's record wins when present: it is the exact stream
        // actually opened for this playback URI (upgrade, source, plain URL).
        // Direct callers/tests that skip the seam fall back to [StreamChoice].
        val authoritative = resolvedStreams[uri]?.url ?: StreamChoice.of(copy.mediaId)?.url ?: return null
        if (authoritative != copy.streamUrl) return null
        return copy
    }

    private fun releaseFileLocked(file: File) {
        val count = readers[file] ?: return
        if (count <= 1) {
            readers.remove(file)
            if (retired.remove(file)) runCatching { file.delete() }
        } else {
            readers[file] = count - 1
        }
    }

    private fun retireFileLocked(file: File) {
        if ((readers[file] ?: 0) > 0) {
            retired += file
        } else {
            retired.remove(file)
            runCatching { file.delete() }
        }
    }

    /** Whether a whole, still-authoritative copy of [mediaId] is on disk. */
    fun hasCopy(mediaId: String): Boolean = synchronized(lock) {
        val uri = copiesByMediaId[mediaId] ?: return@synchronized false
        validCopyLocked(uri) != null
    }

    /**
     * Copies [stream] into the buffer directory and publishes it.
     *
     * A failure is a state, not an exception: playback is already streaming and
     * is not interrupted by a buffer that could not be built. An interruption
     * on a provider that supports ranges keeps the bytes already on disk, and
     * the next attempt resumes from them; a buffer that is finally abandoned
     * leaves nothing behind.
     *
     * @param playbackUri the URI the player is reading, which is what a later
     *   open has to match exactly before the copy may be used.
     * @return the complete file, or null when [MAX_ATTEMPTS] passes failed.
     */
    internal suspend fun download(
        mediaId: String,
        playbackUri: String,
        stream: Stream,
        fetcher: SmartBufferFetcher = SmartBufferFetcher(Http.client),
        retryDelayMs: Long = RETRY_DELAY_MS,
    ): File? {
        // A job cancelled while it was still resolving must not register a
        // run, publish its track as buffering, or leave a part behind.
        coroutineContext.ensureActive()
        val directory = root ?: return null
        val token = tokenFor(mediaId)
        val run = runCounter.incrementAndGet()
        synchronized(lock) {
            activeRun = run
            activeRunMediaId = mediaId
        }
        val startedAt = System.nanoTime()
        // Unique per invocation, not just per track. A quick skip away and back
        // can overlap this call with the cancelled one still finishing a read;
        // two writers on one file would splice their ranges together. The
        // retry loop below shares this file with itself, which is what makes an
        // interruption resume instead of restart.
        val part = File(directory, "$token-${System.nanoTime()}-$run.part")
        val hint = SmartBufferProtocol.contentLengthFromQuery(stream.url)
        if (hint != null && hint > MAX_TRACK_BYTES) {
            return failed(mediaId, run, part, "track is ${hint} bytes, over the buffer's ceiling")
        }
        if (hint != null && directory.usableSpace < hint + MIN_HEADROOM_BYTES) {
            return failed(mediaId, run, part, "not enough temporary storage for ${hint} bytes")
        }

        publishIfCurrent(run, Status(mediaId, State.BUFFERING, 0, hint ?: 0))
        var lastWritten = 0L
        var readyCandidate: File? = null

        try {
            repeat(MAX_ATTEMPTS) { attempt ->
                if (attempt > 0) delay(retryDelayMs * attempt)
                try {
                    val total = fetcher.fetch(
                        url = stream.url,
                        headers = stream.headers,
                        destination = part,
                        totalHint = hint,
                        onRefusal = { code ->
                            // Let the resolver stand down an identity that is no
                            // longer serving, so the next track is not sent to it.
                            com.music.bitchord.data.innertube.StreamResolver
                                .onPlaybackRefused(stream.url, code)
                        },
                        onProgress = { written, declaredTotal ->
                            if (written > MAX_TRACK_BYTES) {
                                throw IOException("track is over the buffer's ceiling")
                            }
                            if (directory.usableSpace < MIN_HEADROOM_BYTES) {
                                throw IOException("temporary storage is nearly full")
                            }
                            lastWritten = written
                            val total = declaredTotal.takeIf { it > 0 } ?: hint ?: 0
                            // Complete is only published after the audio check
                            // and verified commit below.
                            val progressState = SmartBufferProtocol.stateOf(written, total).let {
                                if (it == State.FULLY_BUFFERED) State.PARTIALLY_BUFFERED else it
                            }
                            publishIfCurrent(run, Status(mediaId, progressState, written, total))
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
                        val candidate = prepareReady(part, directory, total)
                        readyCandidate = candidate
                        if (isCurrentRun(run).not()) {
                            throw CancellationException("smart buffer run superseded")
                        }
                        coroutineContext.ensureActive()
                        registerCopyLocked(mediaId, playbackUri, stream.url, candidate, total, run)
                        candidate
                    }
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
                    return failed(mediaId, run, part, e.message ?: "not audio")
                } catch (e: Exception) {
                    readyCandidate?.let { stale ->
                        cleanupCandidate(mediaId, playbackUri, stale, run)
                        readyCandidate = null
                    }
                    TrackLog.w(
                        TAG,
                        "buffer attempt ${attempt + 1} for $mediaId failed: ${e.message}",
                        about = mediaId,
                    )
                }
            }
            return failed(mediaId, run, part, "stopped after $MAX_ATTEMPTS attempts at $lastWritten bytes")
        } catch (e: CancellationException) {
            // The queue moved on, the feature was turned off, or a newer run
            // for this track took over. Nothing is waiting for this file; drop
            // anything this run wrote without touching a file playback holds.
            runCatching { part.delete() }
            readyCandidate?.let { cleanupCandidate(mediaId, playbackUri, it, run) }
            synchronized(lock) {
                if (activeRun == run) {
                    // Invalidate this run even if the caller has not called
                    // [forget]: a fetcher that swallowed the cancellation must
                    // not be able to publish or commit this run afterwards.
                    activeRun = runCounter.incrementAndGet()
                    activeRunMediaId = null
                    _status.value = Status(null, State.IDLE, 0, 0)
                }
            }
            throw e
        }
    }

    /** Drops [mediaId]'s copy, if one was published, and forgets it. */
    fun forget(mediaId: String?) {
        if (mediaId == null) return
        synchronized(lock) {
            if (activeRunMediaId == mediaId) {
                // Invalidate any in-flight run for this track so it cannot
                // publish or register after the track is gone.
                activeRun = runCounter.incrementAndGet()
                activeRunMediaId = null
            }
            val uri = copiesByMediaId.remove(mediaId)
            if (uri != null) {
                resolvedStreams.remove(uri)
                copies.remove(uri)?.let { retireFileLocked(it.file) }
            }
            // Also retire any other rendition registered under this media id.
            copies.entries.removeIf { (key, copy) ->
                if (copy.mediaId == mediaId) {
                    resolvedStreams.remove(key)
                    retireFileLocked(copy.file)
                    true
                } else {
                    false
                }
            }
        }
        if (_status.value.mediaId == mediaId) idle()
    }

    /**
     * Says nothing is being buffered, without touching any file.
     *
     * Called whenever a download is cancelled: its last published state would
     * otherwise read as "still buffering" for a track nobody is working on,
     * and [holdsBandwidthForCurrentTrack] would keep read-ahead parked on it
     * for the rest of the session.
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
            val keep = readers.filterValues { it > 0 }.keys.toSet()
            copies.values.forEach { retired += it.file }
            copies.clear()
            copiesByMediaId.clear()
            resolvedStreams.clear()
            val dir = root
            root = null
            holding = false
            _status.value = Status(null, State.IDLE, 0, 0)
            dir?.listFiles()?.forEach { file ->
                if (file in keep) {
                    retired += file
                } else {
                    retired.remove(file)
                    runCatching { file.deleteRecursively() }
                }
            }
        }
    }

    /**
     * Checks the finished part file really is audio and moves it to a unique
     * final name. Registration happens separately under the lock after the run
     * is confirmed current.
     */
    private fun prepareReady(part: File, directory: File, expectedTotal: Long): File {
        val length = part.length()
        if (length != expectedTotal) {
            part.delete()
            throw IOException("incomplete copy: $length of $expectedTotal bytes")
        }
        val head = headOf(part)
        if (!SmartBufferProtocol.looksLikeAudio(head)) {
            part.delete()
            throw NotAudioException("served bytes are not a recognised audio container")
        }
        val extension = SmartBufferProtocol.containerExtension(head) ?: "audio"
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

    private fun registerCopyLocked(
        mediaId: String,
        playbackUri: String,
        streamUrl: String,
        ready: File,
        total: Long,
        run: Long,
    ) {
        synchronized(lock) {
            if (activeRun != run) throw CancellationException("smart buffer run superseded")
            val copy = BufferedCopy(
                mediaId = mediaId,
                playbackUri = playbackUri,
                streamUrl = streamUrl,
                file = ready,
                totalBytes = total,
            )
            val previousForMediaUri = copiesByMediaId[mediaId]
            if (previousForMediaUri != null && previousForMediaUri != playbackUri) {
                resolvedStreams.remove(previousForMediaUri)
                copies.remove(previousForMediaUri)?.let { retireFileLocked(it.file) }
            }
            val previousSameUri = copies.put(playbackUri, copy)
            copiesByMediaId[mediaId] = playbackUri
            if (previousSameUri != null && previousSameUri.file != ready) {
                retireFileLocked(previousSameUri.file)
            }
        }
    }

    private fun cleanupCandidate(mediaId: String, playbackUri: String, file: File, run: Long) {
        synchronized(lock) {
            val current = copies[playbackUri]
            if (current != null && current.file == file) {
                copies.remove(playbackUri)
                if (copiesByMediaId[mediaId] == playbackUri) copiesByMediaId.remove(mediaId)
            }
            if (activeRun == run) activeRunMediaId = null
            retireFileLocked(file)
        }
    }

    private fun isCurrentRun(run: Long): Boolean = synchronized(lock) { activeRun == run }

    private fun publishIfCurrent(run: Long, status: Status) {
        synchronized(lock) {
            if (activeRun == run) _status.value = status
        }
    }

    private fun failed(mediaId: String, run: Long, part: File, why: String): File? {
        runCatching { part.delete() }
        TrackLog.d(TAG, "smart buffering gave up on $mediaId: $why", about = mediaId)
        publishIfCurrent(run, Status(mediaId, State.BUFFERING_FAILED, 0, 0))
        return null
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
     * Hands an open stream's reads over to the buffered copy, once it is ready,
     * without rebuilding the player's source.
     */
    @OptIn(UnstableApi::class)
    class DataSourceFactory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = HandoverDataSource(upstream)
    }

    @OptIn(UnstableApi::class)
    private class MediaChannel(
        val source: DataSource,
        listeners: List<TransferListener>,
        private val localFile: File?,
    ) : HandoverChannel<DataSpec> {
        init {
            listeners.forEach { runCatching { source.addTransferListener(it) } }
        }

        override fun open(payload: DataSpec, position: Long, length: Long): Long {
            var builder = payload.buildUpon()
                .setPosition(position)
                .setLength(length)
            if (localFile != null) builder = builder.setUri(android.net.Uri.fromFile(localFile))
            return source.open(builder.build())
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            source.read(buffer, offset, length)

        override fun close() = source.close()
    }

    @OptIn(UnstableApi::class)
    private class HandoverDataSource(
        upstreamFactory: DataSource.Factory,
    ) : DataSource {
        private val listeners = java.util.concurrent.CopyOnWriteArrayList<TransferListener>()
        private val engine = HandoverEngine<DataSpec>(
            createUpstream = { payload ->
                MediaChannel(
                    source = upstreamFactory.createDataSource(),
                    listeners = listeners.toList(),
                    localFile = null,
                )
            },
            createLocal = { _, file ->
                MediaChannel(
                    source = upstreamFactory.createDataSource(),
                    listeners = listeners.toList(),
                    localFile = file,
                )
            },
            acquireCopy = { playbackUri -> SmartTrackBuffer.acquireCopyForPlayback(playbackUri) },
            releaseCopy = { copy -> SmartTrackBuffer.releaseCopy(copy) },
            onEvent = { message, mediaId -> TrackLog.d(TAG, message, about = mediaId) },
        )

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            (engine.activeChannel as? MediaChannel)?.source?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme
            val playbackUri = if (scheme == "file" || scheme == "content") "" else dataSpec.uri.toString()
            return engine.open(
                HandoverRequest(
                    playbackUri = playbackUri,
                    position = dataSpec.position,
                    length = dataSpec.length,
                    payload = dataSpec,
                ),
            )
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            engine.read(buffer, offset, length)

        override fun getUri(): android.net.Uri? =
            (engine.activeChannel as? MediaChannel)?.source?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            (engine.activeChannel as? MediaChannel)?.source?.responseHeaders ?: emptyMap()

        override fun close() = engine.close()
    }
}
