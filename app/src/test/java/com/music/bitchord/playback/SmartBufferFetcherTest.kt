package com.music.bitchord.playback

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * The byte-level half of Smart Track Buffering: ranges, interruptions and
 * servers that lie about what they support.
 */
class SmartBufferFetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var directory: File

    private val payload = ByteArray(PAYLOAD_BYTES) { index ->
        when {
            index < 4 -> "fLaC"[index].code.toByte()
            else -> (index % 251).toByte()
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        directory = Files.createTempDirectory("smart-buffer-fetcher").toFile()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        directory.deleteRecursively()
    }

    @Test
    fun `a ranged fetch writes the whole track in order`() = runBlocking {
        server.dispatcher = rangeAware()
        val destination = file("track.part")

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
        // Whatever order the responses arrive in, the requests tile the track.
        assertRangesTileTheTrack()
    }

    @Test
    fun `a stream profile enlarges range requests for a declared bitrate`() = runBlocking {
        server.dispatcher = rangeAware()
        val destination = file("profiled.part")
        val fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = CHUNK_BYTES)
        fetcher.profile = SmartBufferProtocol.BufferProfile(
            bytesPerSecond = 25_000.0,
            chunkBytes = 100_000L,
            seekAheadBytes = 100_000L,
        )

        val total = fetcher.fetch(
            url = server.url("/profiled").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
        val asked = ranges().sortedBy { it.start }
        assertEquals(2, asked.size)
        assertEquals(0L, asked[0].start)
        assertEquals(99_999L, asked[0].end)
        assertEquals(100_000L, asked[1].start)
        assertEquals(payload.size.toLong() - 1, asked[1].end)
    }

    @Test
    fun `a short range is resumed at the byte it stopped at`() = runBlocking {
        // A server that honours Range but answers each one with a third of it.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                rangeResponse(request, factor = 3)
        }

        val destination = file("track.part")
        fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertArrayEquals(payload, destination.readBytes())
        assertTrue("a short range should have forced more than one request", server.requestCount > 1)
    }

    @Test
    fun `an interrupted download resumes from what is already on disk`() = runBlocking {
        server.dispatcher = rangeAware()
        val destination = file("track.part")
        // A previous pass wrote the opening and was cut off.
        destination.writeBytes(payload.copyOfRange(0, KEPT_BYTES))

        fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertArrayEquals(payload, destination.readBytes())
        val first = ranges().first()
        assertEquals("the first request must start where the file ends", KEPT_BYTES.toLong(), first.start)
    }

    @Test
    fun `a truncated range does not lose the bytes that arrived`() = runBlocking {
        var served = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                served++
                // The second response states the whole range but carries half
                // of it, as a connection that died mid-body looks from above.
                if (served == 2) {
                    val range = request.getHeader("Range")!!
                    val (start, end) = parseRange(range)
                    val half = ((end - start + 1) / 2).toInt()
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setBody(Buffer().write(payload, start.toInt(), half))
                }
                return rangeResponse(request)
            }
        }
        val destination = file("track.part")

        fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun `a server that ignores Range is written from zero instead of appended`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }
        val destination = file("track.part")

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a response starting at another offset is thrown away rather than spliced`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Claims to answer the range, but starts at zero.
                val body = Buffer().write(payload, 0, SLICE_BYTES)
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${SLICE_BYTES - 1}/${payload.size}")
                    .setBody(body)
            }
        }
        val destination = file("track.part")
        // Pretend an earlier pass already wrote past zero.
        destination.writeBytes(payload.copyOfRange(0, SLICE_BYTES))

        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = destination,
                totalHint = payload.size.toLong(),
            )
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("the mismatched pass must not leave a spliced file", 0L, destination.length())
    }

    @Test
    fun `a refusal is reported before it is thrown`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(403)
        }
        var refused = 0
        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("track.part"),
                totalHint = payload.size.toLong(),
                onRefusal = { refused = it },
            )
        }

        assertEquals(403, refused)
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a track already on disk costs no request`() = runBlocking {
        val destination = file("track.part")
        destination.writeBytes(payload)

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertEquals(payload.size.toLong(), total)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an unstated length is measured from the body`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }
        val destination = file("track.part")

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = null,
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun `a chunked body with no stated length is complete once its framing ends`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setChunkedBody(Buffer().write(payload), 1024)
        }
        val destination = file("track.part")

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = null,
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun `a truncated chunked body is refused rather than called complete`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200)
                    .setChunkedBody(Buffer().write(payload), 1024)
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }
        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("track.part"),
                totalHint = null,
            )
        }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a range beyond the stated total or with another total is refused`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size + 1}")
                    .setBody(Buffer().write(payload))
        }
        val beyond = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("beyond.part"),
                totalHint = payload.size.toLong(),
            )
        }
        assertTrue(beyond.exceptionOrNull() is IOException)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size + 50}")
                    .setBody(Buffer().write(payload))
        }
        val otherTotal = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("total.part"),
                totalHint = payload.size.toLong(),
            )
        }
        assertTrue(otherTotal.exceptionOrNull() is IOException)
    }

    @Test
    fun `a response longer than its content range is refused`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${CHUNK_BYTES - 1}/${payload.size}")
                    .setBody(Buffer().write(payload, 0, CHUNK_BYTES.toInt() + 10))
        }
        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("track.part"),
                totalHint = payload.size.toLong(),
            )
        }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a 206 without a valid content range is refused`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206).setBody(Buffer().write(payload))
        }
        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("track.part"),
                totalHint = payload.size.toLong(),
            )
        }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a server ignoring range replaces an existing partial file from zero`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }
        val destination = file("track.part")
        // Bytes from an earlier partial pass must not survive under a whole body.
        destination.writeBytes(payload.copyOfRange(50_000, 70_000))

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun `holding yields to playback but still lets bounded progress through`() = runBlocking {
        server.dispatcher = rangeAware()
        val destination = file("held.part")
        val fetcher = SmartBufferFetcher(
            OkHttpClient(),
            chunkBytes = 100_000L,
            holdLimitMs = 50L,
        )
        val started = System.nanoTime()
        val total = fetcher.fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = payload.size.toLong(),
            isHolding = { true },
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
        assertTrue("held downloads must keep making progress", elapsedMs < 2_000L)
    }

    @Test
    fun `a refused range reports the code once and throws`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(410)
        }
        var refused = 0
        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("gone.part"),
                totalHint = payload.size.toLong(),
                onRefusal = { refused = it },
            )
        }
        assertEquals(410, refused)
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a seek range fetch returns exactly the requested slice`() = runBlocking {
        server.dispatcher = rangeAware()
        val start = 70_000L
        val length = 12_345L

        val result = fetcher().fetchRange(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            start = start,
            length = length,
            expectedTotal = payload.size.toLong(),
        )

        assertEquals(start, result.start)
        assertEquals(payload.size.toLong(), result.total)
        assertArrayEquals(
            payload.copyOfRange(start.toInt(), (start + length).toInt()),
            result.bytes,
        )
        val request = server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)!!
        assertEquals("bytes=$start-${start + length - 1}", request.getHeader("Range"))
    }

    @Test
    fun `a seek range fetch follows a short ranged reply`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                rangeResponse(request, factor = 2)
        }
        val start = 20_000L
        val length = 20_000L

        val result = fetcher().fetchRange(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            start = start,
            length = length,
            expectedTotal = payload.size.toLong(),
        )

        assertEquals(start, result.start)
        assertArrayEquals(
            payload.copyOfRange(start.toInt(), (start + length).toInt()),
            result.bytes,
        )
        assertTrue("short slices must be continued until complete", server.requestCount > 1)
    }

    @Test
    fun `a seek range fetch rejects a provider that ignores Range`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }

        val result = runCatching {
            fetcher().fetchRange(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                start = 10_000,
                length = 4_096,
                expectedTotal = payload.size.toLong(),
            )
        }

        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `a seek range fetch rejects a mismatched start or total`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-4095/${payload.size}")
                    .setBody(Buffer().write(payload, 0, 4_096))
        }
        val wrongStart = runCatching {
            fetcher().fetchRange(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                start = 10_000,
                length = 4_096,
                expectedTotal = payload.size.toLong(),
            )
        }
        assertTrue(wrongStart.exceptionOrNull() is IOException)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 10000-14095/${payload.size + 1}")
                    .setBody(Buffer().write(payload, 10_000, 4_096))
        }
        val wrongTotal = runCatching {
            fetcher().fetchRange(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                start = 10_000,
                length = 4_096,
                expectedTotal = payload.size.toLong(),
            )
        }
        assertTrue(wrongTotal.exceptionOrNull() is IOException)
    }

    @Test
    fun `a refused seek range reports the code and throws`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        var refused = 0
        val result = runCatching {
            fetcher().fetchRange(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                start = 10_000,
                length = 4_096,
                expectedTotal = payload.size.toLong(),
                onRefusal = { refused = it },
            )
        }

        assertEquals(403, refused)
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `an unstated length ranged body is complete only after a matching final 416`() = runBlocking {
        val step = 40_000L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range") ?: throw AssertionError("expected a range request")
                val start = parseRange(range).first
                if (start >= payload.size) {
                    return MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${payload.size}")
                }
                val end = minOf(payload.size - 1L, start + step - 1)
                val count = (end - start + 1).toInt()
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setHeader("Content-Length", count.toString())
                    .setBody(Buffer().write(payload, start.toInt(), count))
            }
        }
        val destination = file("unknown-ranged.part")

        val total = fetcher().fetch(
            url = server.url("/a").toString(),
            headers = emptyMap(),
            destination = destination,
            totalHint = null,
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun `a 416 before the declared total is refused as incomplete`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val start = request.getHeader("Range")!!.removePrefix("bytes=").substringBefore('-').toLong()
                return if (start == 0L) {
                    MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-999/${payload.size}")
                        .setBody(Buffer().write(payload, 0, 1_000))
                } else {
                    MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${payload.size}")
                }
            }
        }
        val destination = file("early-416.part")

        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = destination,
                totalHint = null,
            )
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(destination.length() < payload.size)
    }

    @Test
    fun `a changed or malformed 416 total is refused`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val start = request.getHeader("Range")!!.removePrefix("bytes=").substringBefore('-').toLong()
                return when (start) {
                    0L -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-999/${payload.size}")
                        .setBody(Buffer().write(payload, 0, 1_000))
                    1_000L -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 1000-1999/${payload.size + 1}")
                        .setBody(Buffer().write(payload, 1_000, 1_000))
                    else -> MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${payload.size + 1}")
                }
            }
        }
        val changed = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("changed-total.part"),
                totalHint = null,
            )
        }
        assertTrue(changed.exceptionOrNull() is IOException)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val start = request.getHeader("Range")!!.removePrefix("bytes=").substringBefore('-').toLong()
                return if (start == 0L) {
                    MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-999/${payload.size}")
                        .setBody(Buffer().write(payload, 0, 1_000))
                } else {
                    MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes whatever")
                }
            }
        }
        val malformed = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = file("malformed-416.part"),
                totalHint = null,
            )
        }
        assertTrue(malformed.exceptionOrNull() is IOException)
    }

    @Test
    fun `a short ranged body is refused and never called complete`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                    .setChunkedBody(Buffer().write(payload, 0, 1_000), 100)
        }
        val destination = file("short-206.part")

        val result = runCatching {
            fetcher().fetch(
                url = server.url("/a").toString(),
                headers = emptyMap(),
                destination = destination,
                totalHint = null,
            )
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(destination.length() < payload.size)
    }

    private fun fetcher() = SmartBufferFetcher(OkHttpClient(), chunkBytes = CHUNK_BYTES)

    private fun file(name: String) = File(directory, name)

    private fun rangeAware(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = rangeResponse(request)
    }

    private fun rangeResponse(request: RecordedRequest, factor: Int = 1): MockResponse {
        val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(200)
            .setBody(Buffer().write(payload))
        val (start, requestedEnd) = parseRange(range)
        val end = minOf(requestedEnd, start + (requestedEnd - start + 1) / factor, (payload.size - 1).toLong())
        val body = Buffer().write(payload, start.toInt(), (end - start + 1).toInt())
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
            .setBody(body)
    }

    private fun parseRange(header: String): Pair<Long, Long> {
        val value = header.removePrefix("bytes=")
        return value.substringBefore('-').toLong() to
            (value.substringAfter('-').toLongOrNull() ?: Long.MAX_VALUE)
    }

    private data class AskedRange(val start: Long, val end: Long)

    private fun ranges(): List<AskedRange> {
        val asked = mutableListOf<AskedRange>()
        while (true) {
            val request = server.takeRequest(1, java.util.concurrent.TimeUnit.MILLISECONDS) ?: break
            val header = request.getHeader("Range") ?: continue
            val (start, end) = parseRange(header)
            asked += AskedRange(start, end)
        }
        return asked
    }

    /**
     * Every byte asked for exactly once. Requests may reach the server out of
     * order once more than one is in flight, so the intervals are checked as a
     * set rather than as a sequence.
     */
    private fun assertRangesTileTheTrack() {
        val asked = ranges().sortedBy { it.start }
        assertTrue("expected ranged requests", asked.isNotEmpty())
        var expected = 0L
        asked.forEach { range ->
            assertEquals("ranges must leave no gap and no overlap", expected, range.start)
            expected = range.end + 1
        }
        assertEquals(payload.size.toLong(), expected)
    }

    private companion object {
        const val PAYLOAD_BYTES = 200_000
        const val CHUNK_BYTES = 8_192L
        const val SLICE_BYTES = 4_096
        const val KEPT_BYTES = 12_345
    }
}
