package com.music.bitchord.playback

import android.content.Context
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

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
 * marker; [StreamChoice] is the record of what is being read.
 *
 * Copies are keyed by the playback URI they were made for, exactly as the data
 * source will see it again. A URI that differs by even a query parameter (an
 * upgrade marker, a mix, a capped copy) is a different rendition and gets no
 * handover.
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
    private const val MAX_TRACK_BYTES = 512L * 1024 * 1024
    private const val HEAD_BYTES = 64
    private const val TAG = "BitChord"

    private val _status = MutableStateFlow(Status(null, State.IDLE, 0, 0))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Whole copies, keyed by the playback URI they were made for. */
    private val copies = ConcurrentHashMap<String, BufferedCopy>()

    /** Which URI each track's copy is filed under, so a track can be forgotten by id. */
    private val copiesByMediaId = ConcurrentHashMap<String, String>()

    /**
     * Set while playback itself is starving.
     *
     * The fetcher reads it between ranges and starts nothing new while it is
     * set: the copy is the optional work, the song is not.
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
        copies.clear()
        copiesByMediaId.clear()
        holding = false
        root = directory
        _status.value = Status(null, State.IDLE, 0, 0)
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
     * The whole copy of the track [uri] is playing, if one is ready and still
     * describes the bytes being read.
     *
     * Deliberately strict. A copy that is short, or that was made from a
     * different stream than playback is now pinned to, is no copy at all: the
     * handover splices bytes into a stream the decoder has already been reading,
     * and the one failure that must never happen is a splice at a byte that
     * disagrees.
     */
    fun copyForPlayback(uri: String): BufferedCopy? {
        val copy = copies[uri] ?: return null
        if (!copy.file.isFile) return null
        if (copy.totalBytes <= 0 || copy.file.length() != copy.totalBytes) return null
        // No pin means nothing says which stream is being read; the answer is
        // then "not this file" rather than a guess. A pin to another URL is the
        // case this check exists for.
        if (StreamChoice.of(copy.mediaId)?.url != copy.streamUrl) return null
        return copy
    }

    /** Whether a whole copy of [mediaId] is already on disk and registered. */
    fun hasCopy(mediaId: String): Boolean =
        copiesByMediaId[mediaId]?.let { copies[it]?.file?.isFile } == true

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
    ): File? {
        val directory = root ?: return null
        val token = tokenFor(mediaId)
        val startedAt = System.nanoTime()
        // Unique per invocation, not just per track. A quick skip away and back
        // can overlap this call with the cancelled one still finishing a read;
        // two writers on one file would splice their ranges together. The
        // retry loop below shares this file with itself, which is what makes an
        // interruption resume instead of restart.
        val part = File(directory, "$token-${System.nanoTime()}.part")
        val hint = SmartBufferProtocol.contentLengthFromQuery(stream.url)
        if (hint != null && hint > MAX_TRACK_BYTES) {
            return failed(mediaId, part, "track is ${hint} bytes, over the buffer's ceiling")
        }
        if (hint != null && directory.usableSpace < hint + MIN_HEADROOM_BYTES) {
            return failed(mediaId, part, "not enough temporary storage for ${hint} bytes")
        }

        publish(Status(mediaId, State.BUFFERING, 0, hint ?: 0))
        var lastWritten = 0L

        repeat(MAX_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_DELAY_MS * attempt)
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
                        if (written > MAX_TRACK_BYTES) throw IOException("track is over the buffer's ceiling")
                        lastWritten = written
                        val total = declaredTotal.takeIf { it > 0 } ?: hint ?: 0
                        publish(Status(mediaId, SmartBufferProtocol.stateOf(written, total), written, total))
                    },
                    isHolding = { holding },
                )
                lastWritten = maxOf(lastWritten, part.length())
                if (total <= 0) throw IOException("provider stated no length and sent no bytes")
                if (part.length() != total) {
                    throw IOException("incomplete copy: ${part.length()} of $total bytes")
                }
                val ready = withContext(Dispatchers.IO) {
                    commit(part, token, directory, mediaId, playbackUri, stream.url)
                }
                publish(Status(mediaId, State.FULLY_BUFFERED, ready.length(), ready.length()))
                TrackLog.d(
                    TAG,
                    "buffered $mediaId in full (${ready.length() / 1024}kB in " +
                        "${(System.nanoTime() - startedAt) / 1_000_000}ms)",
                    about = mediaId,
                )
                return ready
            } catch (e: CancellationException) {
                // The queue moved on or the feature was turned off. Nothing is
                // waiting for this file; drop the part so the next track starts
                // from a clean directory.
                runCatching { part.delete() }
                throw e
            } catch (e: NotAudioException) {
                return failed(mediaId, part, e.message ?: "not audio")
            } catch (e: Exception) {
                TrackLog.w(
                    TAG,
                    "buffer attempt ${attempt + 1} for $mediaId failed: ${e.message}",
                    about = mediaId,
                )
            }
        }
        return failed(mediaId, part, "stopped after $MAX_ATTEMPTS attempts at $lastWritten bytes")
    }

    /** Drops [mediaId]'s copy, if one was published, and forgets it. */
    fun forget(mediaId: String?) {
        if (mediaId == null) return
        val uri = copiesByMediaId.remove(mediaId)
        val copy = uri?.let(copies::remove)
        runCatching { copy?.file?.delete() }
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
        _status.value = Status(null, State.IDLE, 0, 0)
    }

    /** Cancels nothing itself; callers own the job. Removes every copy. */
    fun release() {
        copies.values.forEach { runCatching { it.file.delete() } }
        copies.clear()
        copiesByMediaId.clear()
        holding = false
        root?.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        _status.value = Status(null, State.IDLE, 0, 0)
    }

    /**
     * Checks the finished part file really is audio and publishes it.
     *
     * Runs on IO: it reads the file's opening, renames (or, across a filesystem
     * boundary, copies) it, and registers the result. A file that is not a
     * recognised container is refused rather than offered to the player.
     */
    private fun commit(
        part: File,
        token: String,
        directory: File,
        mediaId: String,
        playbackUri: String,
        streamUrl: String,
    ): File {
        val head = headOf(part)
        if (!SmartBufferProtocol.looksLikeAudio(head)) {
            part.delete()
            throw NotAudioException("served bytes are not a recognised audio container")
        }
        val extension = SmartBufferProtocol.containerExtension(head) ?: "audio"
        val ready = File(directory, "$token.$extension")
        runCatching { ready.delete() }
        if (!part.renameTo(ready)) {
            part.copyTo(ready, overwrite = true)
            part.delete()
        }
        copies[playbackUri] = BufferedCopy(
            mediaId = mediaId,
            playbackUri = playbackUri,
            streamUrl = streamUrl,
            file = ready,
            totalBytes = ready.length(),
        )
        copiesByMediaId[mediaId] = playbackUri
        return ready
    }

    private fun publish(status: Status) {
        _status.value = status
    }

    private fun failed(mediaId: String, part: File, why: String): File? {
        runCatching { part.delete() }
        TrackLog.d(TAG, "smart buffering gave up on $mediaId: $why", about = mediaId)
        _status.value = Status(mediaId, State.BUFFERING_FAILED, 0, 0)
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
     *
     * Placed above [androidx.media3.datasource.DefaultDataSource], which knows
     * how to open `file://`; this only decides *which* URI reaches it. The first
     * read is served by whatever was opened, and every read after the handover
     * comes from the file at the byte the stream had reached, so the extractor
     * sees one unbroken sequence. Nothing here touches the network, so a URI
     * with no copy simply streams as usual.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    class DataSourceFactory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = HandoverDataSource(upstream.createDataSource(), upstream)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private class HandoverDataSource(
        private var active: DataSource,
        private val factory: DataSource.Factory,
    ) : DataSource {
        private var spec: DataSpec? = null
        private var read = 0L
        private var handedOver = false

        /**
         * The next byte count at which a handover is worth attempting again.
         *
         * A copy that is still being written is the normal case at the start of
         * a track, and the check must not run on every 64 kB read for the
         * length of the song.
         */
        private var nextCheck = 0L

        override fun addTransferListener(transferListener: TransferListener) {
            active.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            spec = dataSpec
            read = 0
            nextCheck = 0
            handedOver = false
            val copy = fileFor(dataSpec)
            if (copy != null) {
                val local = factory.createDataSource()
                val opened = runCatching { local.open(localSpec(dataSpec, copy.file)) }
                if (opened.isSuccess) {
                    active = local
                    handedOver = true
                    return opened.getOrThrow()
                }
                runCatching { local.close() }
                TrackLog.d(TAG, "copy could not be opened: ${opened.exceptionOrNull()?.message}", about = copy.mediaId)
            }
            return active.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!handedOver) handOverIfReady()
            val count = active.read(buffer, offset, length)
            if (count > 0) read += count
            return count
        }

        /**
         * Switches this open onto the copy at the position reached so far.
         *
         * The new source is opened before the old one is closed, and a failure
         * to open it leaves the stream untouched: a handover is an optimisation
         * and may never be the reason a track stops.
         */
        private fun handOverIfReady() {
            if (read < nextCheck) return
            val current = spec ?: return
            val copy = fileFor(current) ?: run { nextCheck = read + CHECK_EVERY_BYTES; return }
            val local = factory.createDataSource()
            try {
                local.open(localSpec(current, copy.file))
            } catch (e: Exception) {
                runCatching { local.close() }
                TrackLog.d(TAG, "handover could not open the copy: ${e.message}", about = copy.mediaId)
                nextCheck = read + CHECK_EVERY_BYTES
                return
            }
            runCatching { active.close() }
            active = local
            handedOver = true
            TrackLog.d(
                TAG,
                "reading ${copy.mediaId} from its buffered copy at byte ${current.position + read}",
                about = copy.mediaId,
            )
        }

        private fun fileFor(dataSpec: DataSpec): BufferedCopy? {
            val scheme = dataSpec.uri.scheme
            if (scheme == "file" || scheme == "content") return null
            return SmartTrackBuffer.copyForPlayback(dataSpec.uri.toString())
        }

        private fun localSpec(dataSpec: DataSpec, copy: File): DataSpec =
            dataSpec.buildUpon()
                .setUri(android.net.Uri.fromFile(copy))
                .setPosition(dataSpec.position + read)
                .build()

        override fun getUri(): android.net.Uri? = active.uri

        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders

        override fun close() = active.close()
    }

    /** How often an open stream looks for its copy: cheap, and not per read. */
    private const val CHECK_EVERY_BYTES = 256L * 1024
}
