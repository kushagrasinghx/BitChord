package com.music.bitchord.playback

import java.io.File
import java.io.IOException

/**
 * The platform-independent half of the seamless handover data source.
 *
 * Media3's [androidx.media3.datasource.DataSource] is Android-facing, but the
 * decisions that matter — where an open is, when a completed copy may be
 * spliced in, how many bytes are left in a bounded [DataSpec], and when a file
 * is safe to retire — are plain byte accounting. Keeping them here lets the
 * exact offsets and lifecycle be exercised against real files on the JVM, with
 * the production data source as a thin adapter around this engine.
 */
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

internal class HandoverEngine<T>(
    private val createUpstream: (T) -> HandoverChannel<T>,
    private val createLocal: (T, File) -> HandoverChannel<T>,
    private val acquireCopy: (String) -> SmartTrackBuffer.BufferedCopy?,
    private val releaseCopy: (SmartTrackBuffer.BufferedCopy) -> Unit,
    private val onEvent: (message: String, mediaId: String?) -> Unit = { _, _ -> },
) {

    var activeChannel: HandoverChannel<T>? = null
        private set

    private var activeCopy: SmartTrackBuffer.BufferedCopy? = null
    private var request: HandoverRequest<T>? = null
    private var read = 0L
    private var handedOver = false
    private var nextCheck = 0L

    /**
     * Opens [request]'s URI at its position/length.
     *
     * A copy available now is opened instead of the network. Otherwise a fresh
     * upstream source is opened, and a copy that appears later is picked up at
     * the byte already read during [read]. Every open starts fresh — a source
     * that handed over on an earlier open does not stay pointed at that file.
     */
    fun open(request: HandoverRequest<T>): Long {
        closeActive()
        this.request = request
        read = 0
        handedOver = false
        nextCheck = 0
        if (request.position < 0) throw IOException("negative position ${request.position}")

        val copy = acquireCopy(request.playbackUri)
        if (copy != null) {
            val local = runCatching { createLocal(request.payload, copy.file) }
            val opened = local.mapCatching { it.open(request.payload, request.position, request.length) }
            if (opened.isSuccess) {
                activeChannel = local.getOrThrow()
                activeCopy = copy
                handedOver = true
                nextCheck = Long.MAX_VALUE
                return opened.getOrThrow()
            }
            runCatching { local.getOrNull()?.close() }
            releaseCopy(copy)
            onEvent("copy could not be opened: ${opened.exceptionOrNull()?.message}", copy.mediaId)
            nextCheck = HANDOVER_CHECK_EVERY_BYTES
        }

        val upstream = createUpstream(request.payload)
        activeChannel = upstream
        return try {
            upstream.open(request.payload, request.position, request.length)
        } catch (e: Throwable) {
            runCatching { upstream.close() }
            activeChannel = null
            throw e
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val req = request ?: return -1
        if (length <= 0) return 0
        val remaining = if (req.length >= 0) req.length - read else Long.MAX_VALUE
        if (remaining <= 0) return -1
        if (!handedOver && read >= nextCheck) handOverIfReady(req)
        val active = activeChannel ?: return -1
        val toRead = if (remaining < length.toLong()) remaining.toInt() else length
        val count = active.read(buffer, offset, toRead)
        if (count > 0) read += count
        return count
    }

    private fun handOverIfReady(req: HandoverRequest<T>) {
        if (read < nextCheck) return
        val copy = acquireCopy(req.playbackUri)
        if (copy == null) {
            nextCheck = read + HANDOVER_CHECK_EVERY_BYTES
            return
        }
        val local = runCatching { createLocal(req.payload, copy.file) }
        val position = req.position + read
        val remainingLength = if (req.length >= 0) (req.length - read).coerceAtLeast(0) else -1L
        val opened = local.mapCatching { channel ->
            channel.open(req.payload, position, remainingLength)
        }
        if (opened.isFailure) {
            runCatching { local.getOrNull()?.close() }
            releaseCopy(copy)
            onEvent("handover could not open the copy: ${opened.exceptionOrNull()?.message}", copy.mediaId)
            nextCheck = read + HANDOVER_CHECK_EVERY_BYTES
            return
        }
        val previous = activeChannel
        activeChannel = local.getOrThrow()
        activeCopy = copy
        handedOver = true
        nextCheck = Long.MAX_VALUE
        runCatching { previous?.close() }
        onEvent("reading ${copy.mediaId} from its buffered copy at byte $position", copy.mediaId)
    }

    fun close() {
        closeActive()
        request = null
        read = 0
        handedOver = false
        nextCheck = 0
    }

    private fun closeActive() {
        val previous = activeChannel
        activeChannel = null
        if (previous != null) runCatching { previous.close() }
        val copy = activeCopy
        activeCopy = null
        if (copy != null) releaseCopy(copy)
    }

    companion object {
        const val HANDOVER_CHECK_EVERY_BYTES = 256L * 1024
    }
}
