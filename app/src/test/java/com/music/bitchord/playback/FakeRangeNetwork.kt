package com.music.bitchord.playback

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * In-memory range server for fetcher benchmarks: shared bandwidth, fixed RTT,
 * and counters for requests, bytes and concurrent calls.
 */
internal class FakeRangeNetwork(
    private val payload: ByteArray,
    bytesPerSecond: Long,
    private val rttMs: Long,
) : Call.Factory {

    val requests = AtomicInteger()
    val bytesServed = AtomicLong()
    val active = AtomicInteger()
    val maxActive = AtomicInteger()

    private val limiter = SharedLimiter(bytesPerSecond)

    override fun newCall(request: Request): Call = RangeCall(request)

    private inner class RangeCall(private val request: Request) : Call {
        private val canceled = AtomicBoolean(false)
        private val executed = AtomicBoolean(false)
        private val tags = mutableMapOf<Class<*>, Any>()

        override fun request(): Request = request

        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>): T? =
            tags[type.java]?.let { @Suppress("UNCHECKED_CAST") (it as T) }

        override fun <T> tag(type: Class<out T>): T? =
            tags[type]?.let { @Suppress("UNCHECKED_CAST") (it as T) }

        override fun <T : Any> tag(type: kotlin.reflect.KClass<T>, computeIfAbsent: () -> T): T =
            tag(type) ?: computeIfAbsent().also { tags[type.java] = it }

        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T =
            tag(type) ?: computeIfAbsent().also { tags[type] = it }

        override fun execute(): Response {
            if (!executed.compareAndSet(false, true)) throw IllegalStateException("Already executed")
            if (canceled.get()) throw IOException("Canceled")
            if (rttMs > 0) TimeUnit.MILLISECONDS.sleep(rttMs)
            if (canceled.get()) throw IOException("Canceled")
            requests.incrementAndGet()

            val range = request.header("Range") ?: throw IOException("benchmark expects Range")
            val value = range.removePrefix("bytes=")
            val start = value.substringBefore('-').toLong()
            val requestedEnd = value.substringAfter('-').toLong()
            if (start < 0 || start >= payload.size || requestedEnd < start) {
                return Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(416)
                    .message("Range Not Satisfiable")
                    .body(EMPTY_BODY)
                    .build()
            }
            val end = minOf(requestedEnd, (payload.size - 1).toLong())
            val length = (end - start + 1).toInt()
            active.incrementAndGet()
            var peak = maxActive.get()
            while (active.get() > peak) {
                if (maxActive.compareAndSet(peak, active.get())) break
                peak = maxActive.get()
            }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${payload.size}")
                .header("Content-Length", length.toString())
                .body(SlicedBody(start.toInt(), length))
                .build()
        }

        override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()

        override fun cancel() {
            canceled.set(true)
        }

        override fun isExecuted(): Boolean = executed.get()

        override fun isCanceled(): Boolean = canceled.get()

        override fun timeout(): Timeout = Timeout.NONE

        override fun clone(): Call = RangeCall(request)
    }

    private inner class SlicedBody(
        private val start: Int,
        private val length: Int,
    ) : ResponseBody() {
        private var closed = false

        override fun contentType() = "audio/flac".toMediaTypeOrNull()

        override fun contentLength(): Long = length.toLong()

        override fun source(): BufferedSource {
            val source = object : Source {
                private var position = 0

                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (canceledCheck()) throw IOException("Canceled")
                    if (position >= length) return -1L
                    val take = minOf(byteCount, 64L * 1024, (length - position).toLong()).toInt()
                    if (take <= 0) return 0
                    limiter.acquire(take)
                    sink.write(payload, start + position, take)
                    position += take
                    bytesServed.addAndGet(take.toLong())
                    return take.toLong()
                }

                override fun timeout(): Timeout = Timeout.NONE

                override fun close() {
                    if (!closed) {
                        closed = true
                        active.decrementAndGet()
                    }
                }
            }
            return source.buffer()
        }
    }

    private fun canceledCheck(): Boolean = false

    private class SharedLimiter(private val bytesPerSecond: Long) {
        private var nextNanos = System.nanoTime()

        fun acquire(bytes: Int) {
            if (bytesPerSecond <= 0) return
            val wait: Long
            synchronized(this) {
                val now = System.nanoTime()
                val start = maxOf(now, nextNanos)
                val cost = bytes.toLong() * 1_000_000_000L / bytesPerSecond
                nextNanos = start + cost
                wait = start - now
            }
            if (wait > 0) LockSupport.parkNanos(wait)
        }
    }

    private companion object {
        val EMPTY_BODY: ResponseBody = Buffer().let { buffer ->
            object : ResponseBody() {
                override fun contentType() = "text/plain".toMediaTypeOrNull()
                override fun contentLength(): Long = 0
                override fun source(): BufferedSource = buffer
            }
        }
    }
}
