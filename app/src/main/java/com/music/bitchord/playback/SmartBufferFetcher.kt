package com.music.bitchord.playback

import com.music.bitchord.data.innertube.PlayerClient
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Pulls one track's bytes into a private file, resuming where it left off.
 *
 * Two shapes, because the providers are not alike:
 *
 *  - **googlevideo**, which states its length as `clen`, gets bounded ranges.
 *    An open-ended read of one is paced down to roughly playback speed, which
 *    is the difference between a buffer that fills in seconds and one that can
 *    never get ahead of the track — the reason
 *    [ChunkedDataSource] exists. Ranges are fetched a few at a time (see
 *    [SmartBufferProtocol.nextWindow]): a stable connection answers
 *    parallelism with throughput, while one that is fluctuating is cut back
 *    to a single request so playback keeps the rest. Commits stay strictly in
 *    order, so the file on disk is always one contiguous prefix and an
 *    interruption resumes from its length.
 *  - **everything else** gets one GET. A server that ignores `Range` answers
 *    `200` with the whole file rather than `206` with the slice asked for;
 *    appending that to a partial file produces something the right length and
 *    unplayable. That is the failure
 *    [com.music.bitchord.download.Downloader.fetchDirect] documents, and the
 *    reason it is one GET there too. If such a server does answer a range
 *    request with `200`, the file is truncated and the whole body accepted
 *    once.
 *
 * Every response is checked against the offset it was asked for, so the file
 * can never grow past a missing segment: a `Content-Range` that starts
 * elsewhere restarts the file rather than being appended.
 */
internal class SmartBufferFetcher(
    private val callFactory: Call.Factory,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
) {

    /**
     * Writes [url] to [destination], appending to whatever is already there
     * when the provider supports ranges.
     *
     * @return the whole track's size, as stated by the provider or measured
     *   when it stated nothing.
     */
    suspend fun fetch(
        url: String,
        headers: Map<String, String>,
        destination: File,
        totalHint: Long?,
        onRefusal: (Int) -> Unit = {},
        onProgress: (written: Long, total: Long) -> Unit = { _, _ -> },
        isHolding: () -> Boolean = { false },
    ): Long = withContext(Dispatchers.IO) {
        val hinted = totalHint?.takeIf { it > 0 }
        if (hinted != null) {
            fetchRanged(url, headers, destination, hinted, onRefusal, onProgress, isHolding)
        } else {
            fetchWhole(url, headers, destination, onRefusal, onProgress)
        }
    }

    private suspend fun fetchRanged(
        url: String,
        headers: Map<String, String>,
        destination: File,
        hintedTotal: Long,
        onRefusal: (Int) -> Unit,
        onProgress: (written: Long, total: Long) -> Unit,
        isHolding: () -> Boolean,
    ): Long = coroutineScope {
        var total = hintedTotal
        var position = destination.length()
        if (position > total) {
            truncate(destination)
            position = 0
        }

        // The first range runs on its own, exactly as before: it is where a
        // server that ignores Range is discovered, and where a whole body has
        // to be accepted rather than appended.
        if (position < total) {
            val length = rangeLength(url, position, total)
            callFactory.newCall(request(url, headers, "bytes=$position-${position + length - 1}"))
                .execute().use { response ->
                    when {
                        response.code == 416 -> {
                            if (destination.length() >= total) return@coroutineScope total
                            throw IOException("range refused at $position (HTTP 416)")
                        }
                        response.code in REFUSAL_CODES -> {
                            onRefusal(response.code)
                            throw IOException("range refused at $position (HTTP ${response.code})")
                        }
                        response.code !in 200..299 -> throw IOException("HTTP ${response.code} at $position")
                        response.code == 200 ->
                            return@coroutineScope acceptWholeBody(destination, response, onProgress)
                        else -> {
                            val range = SmartBufferProtocol.parseContentRange(response.header("Content-Range"))
                                ?: throw IOException("206 without Content-Range at $position")
                            if (range.start != position) {
                                truncate(destination)
                                throw IOException("server sent ${range.start}, wanted $position")
                            }
                            total = range.total
                            appendBody(destination, position, bodyOf(response))
                            onProgress(destination.length(), total)
                        }
                    }
                }
        }

        var committed = destination.length()
        var scheduled = committed
        val inFlight = ArrayDeque<Pair<Long, Deferred<ByteArray>>>()
        var window = 1
        var bestRate = 0.0
        var lastAt = System.nanoTime()
        var emptyPasses = 0

        while (committed < total) {
            coroutineContext.ensureActive()
            // Playback is starving: hold every request that has not left yet.
            // The ones already in flight finish, then nothing new starts until
            // the player is playing again. This is the whole of "buffering must
            // never cost the listener their audio".
            if (isHolding()) {
                delay(HOLD_POLL_MS)
                lastAt = System.nanoTime()
                continue
            }
            while (inFlight.size < window && scheduled < total) {
                val start = scheduled
                val length = rangeLength(url, start, total)
                inFlight.addLast(start to async { fetchChunk(url, headers, start, length, onRefusal) })
                scheduled += length
            }

            val (start, chunk) = inFlight.removeFirst()
            val bytes = chunk.await()
            if (start != committed) throw IOException("$start arrived where $committed was expected")
            appendBytes(destination, committed, bytes)
            committed += bytes.size
            emptyPasses = if (bytes.isEmpty()) emptyPasses + 1 else 0
            if (emptyPasses >= MAX_EMPTY_PASSES) throw IOException("stalled at $committed")

            val now = System.nanoTime()
            val rate = bytes.size.toDouble() / (((now - lastAt) / 1_000_000L).coerceAtLeast(1))
            if (rate > bestRate) bestRate = rate
            window = SmartBufferProtocol.nextWindow(window, rate, bestRate, MAX_PARALLEL_RANGES)
            lastAt = now
            onProgress(committed, total)
        }
        total
    }

    /**
     * One range, read completely and held in memory.
     *
     * Kept whole so the writer can commit ranges in order: a range that is
     * written straight to the file would leave a hole whenever a later one
     * finished first, and the file's length would stop meaning "the prefix
     * that is done".
     *
     * A server that answers with less than was asked for is asked again for
     * the remainder, so the returned chunk is always its full length. That is
     * also what makes the commit safe: nothing shorter than the span it was
     * scheduled for can ever be written.
     */
    private suspend fun fetchChunk(
        url: String,
        headers: Map<String, String>,
        start: Long,
        length: Long,
        onRefusal: (Int) -> Unit,
    ): ByteArray = withContext(Dispatchers.IO) {
        val out = ByteArray(length.toInt())
        var filled = 0
        while (filled < length) {
            coroutineContext.ensureActive()
            val at = start + filled
            val want = length - filled
            callFactory.newCall(request(url, headers, "bytes=$at-${at + want - 1}"))
                .execute().use { response ->
                    when {
                        response.code == 416 -> throw IOException("range refused at $at (HTTP 416)")
                        response.code in REFUSAL_CODES -> {
                            onRefusal(response.code)
                            throw IOException("range refused at $at (HTTP ${response.code})")
                        }
                        response.code == 200 ->
                            // Range ignored mid-track. The whole body starts at
                            // zero, so it cannot be committed as a later range;
                            // the retry starts over and its first range takes
                            // the whole-body path above.
                            throw IOException("range ignored at $at")
                        response.code !in 200..299 -> throw IOException("HTTP ${response.code} at $at")
                    }
                    val range = SmartBufferProtocol.parseContentRange(response.header("Content-Range"))
                        ?: throw IOException("206 without Content-Range at $at")
                    if (range.start != at) throw IOException("server sent ${range.start}, wanted $at")

                    val expected = minOf(want, range.end - range.start + 1).toInt()
                    var read = 0
                    bodyOf(response).use { body ->
                        while (read < expected) {
                            val n = body.read(out, filled + read, expected - read)
                            if (n == -1) break
                            read += n
                        }
                    }
                    // A body that yields nothing would spin here forever.
                    if (read == 0) throw IOException("empty range at $at")
                    filled += read
                }
        }
        out
    }

    private suspend fun fetchWhole(
        url: String,
        headers: Map<String, String>,
        destination: File,
        onRefusal: (Int) -> Unit,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long {
        coroutineContext.ensureActive()
        callFactory.newCall(request(url, headers, range = null)).execute().use { response ->
            if (response.code in REFUSAL_CODES) onRefusal(response.code)
            if (response.code !in 200..299) throw IOException("HTTP ${response.code}")
            // A plain GET answered with a slice: there is no stated offset to
            // resume from, so the file would be a fragment passed off as whole.
            if (response.code == 206) throw IOException("partial response to a whole-track request")
            return acceptWholeBody(destination, response, onProgress)
        }
    }

    /** Writes a body that starts at byte zero, replacing anything already there. */
    private fun acceptWholeBody(
        destination: File,
        response: Response,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long {
        val declared = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
        var written = 0L
        bodyOf(response).use { body ->
            FileOutputStream(destination, false).use { sink ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = body.read(buffer)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    written += read
                    onProgress(written, declared)
                }
                sink.flush()
            }
        }
        if (written <= 0) throw IOException("empty response")
        if (declared > 0 && written != declared) {
            throw IOException("incomplete response: $written of $declared bytes")
        }
        return if (declared > 0) declared else written
    }

    /** Appends [body] at [position], refusing to move the file if the offset disagrees. */
    private fun appendBody(destination: File, position: Long, body: InputStream) {
        if (destination.length() != position) {
            throw IOException("file moved from $position to ${destination.length()} during a response")
        }
        body.use { stream ->
            FileOutputStream(destination, true).use { sink ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                }
                sink.flush()
            }
        }
    }

    /** Appends a whole chunk at [position], which must be the end of the file. */
    private fun appendBytes(destination: File, position: Long, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        if (destination.length() != position) {
            throw IOException("file moved from $position to ${destination.length()} before a commit")
        }
        FileOutputStream(destination, true).use { sink ->
            sink.write(bytes)
            sink.flush()
        }
    }

    private fun truncate(destination: File) {
        FileOutputStream(destination, false).close()
    }

    private fun rangeLength(url: String, position: Long, total: Long): Long =
        SmartBufferProtocol.nextChunk(
            position,
            total,
            minOf(chunkBytes, PlayerClient.rangeBytesFor(url)),
        ).coerceAtLeast(1)

    private fun bodyOf(response: Response): InputStream =
        (response.body ?: throw IOException("no response body")).byteStream()

    private fun request(url: String, headers: Map<String, String>, range: String?): Request =
        Request.Builder()
            .url(url)
            // A range is an offset into the encoded body. Transparent gzip would
            // leave the bytes on disk and the bytes on the server disagreeing
            // about where a range begins.
            .header("Accept-Encoding", "identity")
            .apply { range?.let { header("Range", it) } }
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val DEFAULT_CHUNK_BYTES = 2L * 1024 * 1024
        const val MAX_EMPTY_PASSES = 3
        const val HOLD_POLL_MS = 250L

        /**
         * Ceiling on ranges in flight. Each holds its bytes in memory until it
         * is committed, so this is also a ceiling on the pipeline's memory:
         * four ranges of googlevideo's usual 1 MB.
         */
        const val MAX_PARALLEL_RANGES = 4
        val REFUSAL_CODES = setOf(403, 404, 410)
    }
}
