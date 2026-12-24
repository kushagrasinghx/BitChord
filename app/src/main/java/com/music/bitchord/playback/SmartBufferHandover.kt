package com.music.bitchord.playback

import com.music.bitchord.data.TrackLog
import java.io.IOException

/**
 * A random-access view of the bytes buffered for one playback URI.
 *
 * The view is deliberately independent of Media3: it is a pinned file plus the
 * byte ranges that are known to be present at a given moment. [readAt] never
 * advances an internal cursor, so any byte offset can be read at any time and
 * two opens of the same track cannot disturb each other. A view stays valid
 * (and its file stays on disk) until [close], even if the track is forgotten
 * or replaced in the meantime.
 */
internal interface BufferedPlayback {
    /** Final size of the track, or zero while the provider has not stated one. */
    val totalBytes: Long

    /** Contiguous prefix downloaded so far by the sequential copy job. */
    val availablePrefix: Long

    /** Whether every byte of the track has been verified and committed. */
    val complete: Boolean

    /**
     * Number of contiguous locally available bytes starting at [position].
     * Zero means there is a gap at that exact offset.
     */
    fun availableFrom(position: Long): Long

    /**
     * Reads at an absolute file offset.
     *
     * @return bytes copied into [buffer], `-1` at the verified end of the
     *   track, or `0` when [position] is a gap that has not been downloaded
     *   yet. Never blocks waiting for a download.
     */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    /**
     * Asks the copy job for the missing range beginning at [position]. A no-op
     * when the track is already complete, the range is already present, or no
     * copy job is active.
     */
    fun requestRange(position: Long, length: Long)

    fun close()
}

internal interface HandoverChannel<T> {
    fun open(payload: T, position: Long, length: Long): Long
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun close()
}

internal data class HandoverRequest<T>(
    val playbackUri: String,
    val position: Long,
    val length: Long,
    val payload: T,
)

/**
 * The platform-independent handover/seek engine behind Smart Track Buffering.
 *
 * Every [open] starts from the requested absolute byte [HandoverRequest.position]
 * — a seek is just another open, with no notion of "the next sequential byte".
 * Local reads go through [BufferedPlayback.readAt], which is random access over
 * the buffered file. When the requested offset is not buffered yet the engine:
 *
 *  1. asks the active copy job for that exact range ([BufferedPlayback.requestRange]);
 *  2. falls back to a fresh upstream source opened at that same offset so online
 *     playback keeps going immediately; and
 *  3. switches back to local bytes at the next checkpoint — or immediately if
 *     the upstream read fails — without rebuilding the player's media source.
 *
 * If the copy is whole, every forward, backward and repeated seek is served
 * straight from the local file with no network access. If only a prefix is
 * downloaded, seeks inside that prefix are served locally even offline; a read
 * that reaches an undownloaded gap first coordinates that range, then opens
 * upstream at the exact gap offset.
 */
internal class HandoverEngine<T>(
    private val createUpstream: (T) -> HandoverChannel<T>,
    private val acquirePlayback: (String) -> BufferedPlayback?,
    private val onEvent: (message: String, mediaId: String?) -> Unit = { _, _ -> },
    private val onLocalOpen: (T, Long, Long) -> Unit = { _, _, _ -> },
    private val onLocalRead: (T, Int) -> Unit = { _, _ -> },
    private val onLocalClose: (T) -> Unit = {},
    /**
     * How many upstream bytes to play before checking whether local bytes can
     * take over. A provider returns the fixed default when the stream has no
     * known bitrate.
     */
    private val checkBytesFor: (String) -> Long = { HANDOVER_CHECK_EVERY_BYTES },
    /**
     * The seek-ahead range length to request for a playback URI. The provider
     * may shape it from the stream's bitrate; the default leaves the request
     * unchanged.
     */
    private val rangeRequestBytesFor: (String, Long) -> Long = { _, requested -> requested },
) {

    /** The active upstream source, or null while bytes are being served locally. */
    var activeChannel: HandoverChannel<T>? = null
        private set

    /** Whether reads currently come from the buffered file rather than upstream. */
    val readingFromBuffer: Boolean
        get() = readingLocal

    private var local: BufferedPlayback? = null
    private var readingLocal = false
    private var request: HandoverRequest<T>? = null
    private var position = 0L
    private var bytesRead = 0L
    private var nextHandoverAt = 0L
    private var checkEveryBytes = HANDOVER_CHECK_EVERY_BYTES

    fun open(req: HandoverRequest<T>): Long {
        closeActive()
        request = req
        position = req.position
        bytesRead = 0
        nextHandoverAt = 0
        if (req.position < 0) throw IOException("negative position ${req.position}")

        local = runCatching { acquirePlayback(req.playbackUri) }.getOrNull()
        val buffer = local

        if (buffer != null && canServe(buffer, position)) {
            val openLength = localOpenLength(req, buffer, position)
            event(
                "open at $position+${req.length}: local " +
                    "(prefix=${buffer.availablePrefix}, run=${buffer.availableFrom(position)}, " +
                    "total=${buffer.totalBytes}, complete=${buffer.complete})",
            )
            activateLocal(req, position, openLength)
            return openLength
        }

        // The requested byte is not buffered yet. This is a seek ahead: ask the
        // copy job for that range while opening upstream at exactly the same
        // offset so playback does not have to wait for it.
        if (buffer != null) requestMissingRange(buffer, position, req.length, req.playbackUri)

        try {
            val upstream = createUpstream(req.payload)
            activeChannel = upstream
            checkEveryBytes = checkBytesFor(req.playbackUri)
                .coerceAtLeast(1L)
                .coerceAtMost(HANDOVER_CHECK_EVERY_BYTES)
            nextHandoverAt = bytesRead + checkEveryBytes
            // An open with no copy at all is ordinary streaming: logging each
            // one would fill Copy Log with a line per chunk and push out the
            // history that matters.
            if (buffer != null) {
                event(
                    "open at $position+${req.length}: upstream " +
                        "(local prefix=${buffer.availablePrefix}/${buffer.totalBytes}, " +
                        "run=${buffer.availableFrom(position)})",
                )
            }
            return upstream.open(req.payload, req.position, req.length)
        } catch (e: Throwable) {
            event("open at $position+${req.length}: upstream failed (${e.message})")
            // A range fetch can complete between the check and the failed open.
            if (buffer != null && canServe(buffer, position)) {
                val openLength = localOpenLength(req, buffer, position)
                event("open at $position: falling back to local after the upstream failure")
                activateLocal(req, position, openLength)
                return openLength
            }
            runCatching { activeChannel?.close() }
            activeChannel = null
            closeLocalHandle()
            throw e
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val req = request ?: return -1
        if (length <= 0) return 0
        val bound = if (req.length >= 0) req.position + req.length else Long.MAX_VALUE
        var attempts = 0
        while (attempts++ < MAX_READ_TRANSITIONS) {
            val remaining = bound - position
            if (remaining <= 0) return -1
            val want = minOf(length.toLong(), remaining).toInt()
            if (want <= 0) return -1

            if (readingLocal) {
                val bufferView = local ?: return -1
                val read = try {
                    bufferView.readAt(position, buffer, offset, want)
                } catch (e: IOException) {
                    if (canServe(bufferView, position)) throw e
                    -1
                }
                if (read > 0) {
                    position += read
                    bytesRead += read
                    onLocalRead(req.payload, read)
                    return read
                }
                if (read < 0) return -1

                // Gap inside the buffered view (prefix/range boundary). Ask for
                // the range at the exact gap offset, then continue online from
                // the same byte if the fetch is not instantly available.
                requestMissingRange(bufferView, position, remaining, req.playbackUri)
                if (canServe(bufferView, position)) continue
                event("local gap at $position (prefix=${bufferView.availablePrefix}); opening upstream")
                deactivateLocal(req.payload)
                val upstream = try {
                    openUpstream(req, position)
                } catch (e: Throwable) {
                    if (canServe(bufferView, position)) {
                        activateLocal(req, position, remaining)
                        continue
                    }
                    event("upstream open at $position failed (${e.message}) with no local bytes")
                    throw IOException("no buffered bytes at $position and upstream open failed", e)
                }
                activeChannel = upstream
                checkEveryBytes = checkBytesFor(req.playbackUri)
                    .coerceAtLeast(1L)
                    .coerceAtMost(HANDOVER_CHECK_EVERY_BYTES)
                nextHandoverAt = bytesRead + checkEveryBytes
                continue
            }

            // Not reading locally: either upstream is active or we are about
            // to open it. Prefer local whenever it can serve this exact offset.
            var localNow = local
            if (activeChannel == null) {
                if (localNow == null) {
                    localNow = runCatching { acquirePlayback(req.playbackUri) }
                        .getOrNull()
                        ?.also { local = it }
                }
                if (localNow != null && canServe(localNow, position)) {
                    activateLocal(req, position, bound - position)
                    continue
                }
                if (localNow != null) requestMissingRange(localNow, position, remaining, req.playbackUri)
                activeChannel = try {
                    openUpstream(req, position)
                } catch (e: Throwable) {
                    if (localNow != null && canServe(localNow, position)) {
                        activateLocal(req, position, bound - position)
                        continue
                    }
                    throw e
                }
                checkEveryBytes = checkBytesFor(req.playbackUri)
                    .coerceAtLeast(1L)
                    .coerceAtMost(HANDOVER_CHECK_EVERY_BYTES)
                nextHandoverAt = bytesRead + checkEveryBytes
            }

            if (bytesRead >= nextHandoverAt) {
                // Probe the buffer only at handover checkpoints, never on
                // every read: a missing or unopenable copy must not put a lock
                // and file-open attempt on the streaming path.
                if (localNow == null) {
                    localNow = runCatching { acquirePlayback(req.playbackUri) }
                        .getOrNull()
                        ?.also { local = it }
                }
                if (localNow != null && canServe(localNow, position)) {
                    val previous = activeChannel
                    activeChannel = null
                    runCatching { previous?.close() }
                    activateLocal(req, position, bound - position)
                    onEvent(
                        "reading ${req.playbackUri} from local buffer at byte $position",
                        mediaIdFrom(req.playbackUri),
                    )
                    continue
                }
                checkEveryBytes = checkBytesFor(req.playbackUri)
                    .coerceAtLeast(1L)
                    .coerceAtMost(HANDOVER_CHECK_EVERY_BYTES)
                nextHandoverAt = bytesRead + checkEveryBytes
            }

            val upstream = activeChannel ?: continue
            val read = try {
                upstream.read(buffer, offset, want)
            } catch (e: Throwable) {
                if (e is IOException) {
                    if (localNow != null && canServe(localNow, position)) {
                        event("upstream read failed at $position (${e.message}); handing over to local")
                        activeChannel = null
                        runCatching { upstream.close() }
                        activateLocal(req, position, bound - position)
                        continue
                    }
                }
                throw e
            }
            if (read > 0) {
                position += read
                bytesRead += read
                return read
            }
            // Upstream EOF. A copy that became complete meanwhile can supply
            // the remaining bytes without another network request.
            if (read < 0) {
                if (localNow != null && canTransferToLocal(localNow, position)) {
                    activeChannel = null
                    runCatching { upstream.close() }
                    activateLocal(req, position, bound - position)
                    continue
                }
                return -1
            }
        }
        throw IOException("could not make progress at byte $position")
    }

    fun close() {
        closeActive()
        request = null
        position = 0
        bytesRead = 0
        nextHandoverAt = 0
    }

    private fun openUpstream(req: HandoverRequest<T>, at: Long): HandoverChannel<T> {
        val remaining = if (req.length >= 0) {
            (req.position + req.length - at).coerceAtLeast(0L)
        } else {
            -1L
        }
        val source = createUpstream(req.payload)
        return try {
            source.open(req.payload, at, remaining)
            source
        } catch (e: Throwable) {
            runCatching { source.close() }
            throw e
        }
    }

    private fun canServe(view: BufferedPlayback, at: Long): Boolean {
        if (at < 0) return false
        val total = view.totalBytes
        // A known track length is authoritative even while the file is still
        // partial: the exact end of the track is EOF, not a gap to fetch.
        if (total > 0 && at >= total) return true
        if (view.complete) {
            return total <= 0 || at <= total || view.availableFrom(at) > 0
        }
        return view.availableFrom(at) > 0
    }

    /** Like [canServe], but only when there are bytes left to read (not EOF). */
    private fun canTransferToLocal(view: BufferedPlayback, at: Long): Boolean {
        if (view.availableFrom(at) > 0) return true
        return view.complete && view.totalBytes > 0 && at < view.totalBytes
    }

    private fun localOpenLength(req: HandoverRequest<T>, view: BufferedPlayback, at: Long): Long {
        val total = view.totalBytes
        if (total > 0 && at >= total) return 0
        // Whenever the track's total is known, report the real remaining
        // length even if the file is still filling. Media3 hands this to the
        // extractor, and several extractors (MP3, ADTS AAC) fall back to an
        // *unseekable* seek map when the length is unknown — so answering
        // C.LENGTH_UNSET for a partial copy silently broke seeking after the
        // first handover. Gaps are still the data source's job: it fetches
        // them upstream, exactly as an HTTP source would.
        if (total > 0) {
            val remaining = (total - at).coerceAtLeast(0)
            return if (req.length >= 0) minOf(req.length, remaining) else remaining
        }
        if (view.complete) {
            // No total was ever stated, so only the end of the copy is known.
            return if (req.length >= 0) req.length else -1L
        }
        // The eventual track end is still unknown; only advertise a bounded
        // length when the contiguous local bytes can actually satisfy it.
        if (req.length >= 0 && view.availableFrom(at) >= req.length) return req.length
        return -1L
    }

    private fun requestMissingRange(
        view: BufferedPlayback,
        at: Long,
        length: Long,
        playbackUri: String,
    ) {
        if (view.complete) return
        val prefix = view.availablePrefix
        // At the sequential frontier the copy job is already fetching this
        // byte; only a position beyond that frontier is a seek-ahead range.
        if (at <= prefix) return
        if (view.availableFrom(at) > 0) return
        val requested = rangeRequestBytesFor(playbackUri, if (length > 0) length else 0L)
        TrackLog.d(
            TAG,
            "seek-ahead at byte $at requesting $requested bytes " +
                "(${SmartBufferProtocol.describeUrl(playbackUri)})",
            about = mediaIdFrom(playbackUri),
        )
        view.requestRange(at, requested)
    }

    private fun activateLocal(req: HandoverRequest<T>, at: Long, length: Long) {
        if (readingLocal) return
        readingLocal = true
        // Report the part of the caller's bounded request still open at this
        // offset (or -1 for an unbounded one), matching the source that is
        // being serviced locally.
        val reported = if (req.length >= 0) {
            (req.position + req.length - at).coerceAtLeast(0L)
        } else {
            -1L
        }
        onLocalOpen(req.payload, at, reported)
    }

    private fun deactivateLocal(payload: T) {
        if (!readingLocal) return
        readingLocal = false
        onLocalClose(payload)
    }

    private fun closeLocalHandle() {
        val view = local
        local = null
        if (view != null) runCatching { view.close() }
    }

    private fun closeActive() {
        val req = request
        val wasLocal = readingLocal
        readingLocal = false
        val upstream = activeChannel
        activeChannel = null
        if (upstream != null) runCatching { upstream.close() }
        if (wasLocal && req != null) runCatching { onLocalClose(req.payload) }
        closeLocalHandle()
    }

    private fun mediaIdFrom(playbackUri: String): String? =
        playbackUri.substringAfter("v=", "").substringBefore('&').takeIf { it.isNotEmpty() }

    /** A diagnostic line for the track this engine is serving. */
    private fun event(message: String) {
        val uri = request?.playbackUri ?: return
        onEvent(message, mediaIdFrom(uri))
    }

    companion object {
        const val HANDOVER_CHECK_EVERY_BYTES = 256L * 1024
        private const val MAX_READ_TRANSITIONS = 16
        const val TAG = "BitChord"
    }
}
