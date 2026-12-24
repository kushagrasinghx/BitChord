package com.music.bitchord.playback

import com.music.bitchord.data.sources.SourceStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The storage and lifecycle half of Smart Track Buffering: what is kept, what
 * is thrown away, and when a copy may be spliced into playback.
 */
class SmartTrackBufferTest {

    private lateinit var server: MockWebServer
    private lateinit var directory: File

    private val payload = ByteArray(PAYLOAD_BYTES) { index ->
        when {
            index < 4 -> "fLaC"[index].code.toByte()
            else -> (index % 97).toByte()
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        directory = Files.createTempDirectory("smart-buffer").toFile()
        SmartTrackBuffer.prepare(directory)
    }

    @After
    fun tearDown() {
        SmartTrackBuffer.release()
        runCatching { server.shutdown() }
        directory.deleteRecursively()
    }

    @Test
    fun `a completed copy is offered to the track it was made for`() = runBlocking {
        server.dispatcher = wholeBody()
        val mediaId = "video-1"
        val url = server.url("/a").toString()
        val playbackUri = "bitchord://watch?v=$mediaId&d=210"
        pinned(mediaId, url)

        val file = SmartTrackBuffer.download(mediaId, playbackUri, SmartTrackBuffer.Stream(url))

        assertNotNull(file)
        assertEquals(payload.size.toLong(), file!!.length())
        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
        assertEquals(mediaId, SmartTrackBuffer.status.value.mediaId)
        assertEquals("flac", file.extension)
        assertEquals(file, SmartTrackBuffer.copyForPlayback(playbackUri)?.file)
    }

    @Test
    fun `a copy read back needs no server`() = runBlocking {
        server.dispatcher = wholeBody()
        val mediaId = "video-2"
        val url = server.url("/a").toString()
        val playbackUri = "bitchord://watch?v=$mediaId"
        pinned(mediaId, url)
        val file = SmartTrackBuffer.download(mediaId, playbackUri, SmartTrackBuffer.Stream(url))!!

        server.shutdown()

        assertArrayEquals(payload, SmartTrackBuffer.copyForPlayback(playbackUri)!!.file.readBytes())
    }

    @Test
    fun `a copy of another stream is never spliced in`() = runBlocking {
        server.dispatcher = wholeBody()
        val mediaId = "video-3"
        val url = server.url("/a").toString()
        val playbackUri = "bitchord://watch?v=$mediaId"
        pinned(mediaId, url)
        SmartTrackBuffer.download(mediaId, playbackUri, SmartTrackBuffer.Stream(url))

        // Playback has since been pinned to a different server.
        pinned(mediaId, "https://elsewhere.example/stream")

        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
    }

    @Test
    fun `a copy with no pin is not trusted`() = runBlocking {
        server.dispatcher = wholeBody()
        val mediaId = "video-4"
        val url = server.url("/a").toString()
        val playbackUri = "bitchord://watch?v=$mediaId"
        pinned(mediaId, url)
        SmartTrackBuffer.download(mediaId, playbackUri, SmartTrackBuffer.Stream(url))

        StreamChoice.forget(mediaId)

        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
    }

    @Test
    fun `a copy that is not whole is never offered`() = runBlocking {
        server.dispatcher = wholeBody()
        val mediaId = "video-5"
        val url = server.url("/a").toString()
        val playbackUri = "bitchord://watch?v=$mediaId"
        pinned(mediaId, url)
        val file = SmartTrackBuffer.download(mediaId, playbackUri, SmartTrackBuffer.Stream(url))!!

        // The OS reclaimed part of the cache, or something truncated it.
        java.io.FileOutputStream(file, false).close()

        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
    }

    @Test
    fun `a googlevideo style URL is fetched in ranges to the stated length`() = runBlocking {
        server.dispatcher = rangeAware()
        val mediaId = "video-6"
        val url = server.url("/a?x=1").toString() + "&clen=${payload.size}"
        pinned(mediaId, url)

        val file = SmartTrackBuffer.download(
            mediaId,
            "bitchord://watch?v=$mediaId",
            SmartTrackBuffer.Stream(url),
            SmartBufferFetcher(okhttp3.OkHttpClient(), chunkBytes = 16_384),
        )

        assertNotNull(file)
        assertArrayEquals(payload, file!!.readBytes())
        assertTrue(server.requestCount > 1)
    }

    @Test
    fun `a body that is not audio is refused rather than offered to the player`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("<!doctype html><html>nope</html>")
        }
        val mediaId = "video-7"
        val url = server.url("/a").toString()
        pinned(mediaId, url)

        val file = SmartTrackBuffer.download(mediaId, "bitchord://watch?v=$mediaId", SmartTrackBuffer.Stream(url))

        assertNull(file)
        assertEquals(SmartTrackBuffer.State.BUFFERING_FAILED, SmartTrackBuffer.status.value.state)
        assertEquals("the refused part must not be left behind", 0, directory.listFiles()?.size)
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=$mediaId"))
    }

    @Test
    fun `a buffer follows the stream the player actually resolved`() = runBlocking {
        // The shape from the device report: the copy job starts before the
        // player has opened its source, Unified then answers with a Tidal FLAC,
        // and the copy must follow that stream rather than a second resolve.
        val playbackUri = "bitchord://watch?v=NAkQVL61BRI"
        val tidal = SmartTrackBuffer.Stream(
            url = "https://sp-ad-fa.audio.tidal.com/mediatracks/blob/0.mp4?token=exp~sig",
            headers = mapOf("User-Agent" to "test"),
        )
        launch {
            // The player opens its source a moment after the copy job starts.
            delay(150)
            SmartTrackBuffer.recordResolvedStream(playbackUri, tidal.url, tidal.headers)
        }
        assertEquals(tidal, SmartTrackBuffer.awaitResolvedStream(playbackUri, timeoutMs = 5_000))
        assertNull(SmartTrackBuffer.awaitResolvedStream("bitchord://watch?v=never", timeoutMs = 50))
    }

    @Test
    fun `a rendition swap under the same track id is a new buffer target`() {
        val uriA = "bitchord://watch?v=video-11"
        val uriB = "bitchord://watch?v=video-11&bcq=hifi"
        assertFalse(SmartTrackBuffer.bufferTargetChanged(null, null, "video-11", uriA))
        assertFalse(SmartTrackBuffer.bufferTargetChanged("video-11", uriA, "video-11", uriA))
        assertTrue(
            "same track, new rendition",
            SmartTrackBuffer.bufferTargetChanged("video-11", uriA, "video-11", uriB),
        )
        assertTrue("new track", SmartTrackBuffer.bufferTargetChanged("video-11", uriA, "video-12", uriA))
        assertTrue("track left", SmartTrackBuffer.bufferTargetChanged("video-11", uriA, null, null))
        // An unknown current URI still compares by track id only.
        assertFalse(SmartTrackBuffer.bufferTargetChanged("video-11", uriA, "video-11", null))
    }

    @Test
    fun `starting a new service wipes what the last one left`() {
        File(directory, "stale.flac").writeBytes(payload)
        SmartTrackBuffer.prepare(directory)

        assertEquals(0, directory.listFiles()?.size)
        assertEquals(SmartTrackBuffer.State.IDLE, SmartTrackBuffer.status.value.state)
    }

    @Test
    fun `forgetting a track removes exactly its copy`() = runBlocking {
        server.dispatcher = wholeBody()
        val url = server.url("/a").toString()
        pinned("video-8", url)
        pinned("video-9", url)
        val first = SmartTrackBuffer.download("video-8", "bitchord://watch?v=video-8", SmartTrackBuffer.Stream(url))
        val second = SmartTrackBuffer.download("video-9", "bitchord://watch?v=video-9", SmartTrackBuffer.Stream(url))
        assertNotNull(first)
        assertNotNull(second)

        SmartTrackBuffer.forget("video-8")

        assertFalse(first!!.exists())
        assertTrue(second!!.exists())
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=video-8"))
        assertNotNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=video-9"))
    }

    @Test
    fun `downloadSegment downloads a segment and serves it locally`() = runBlocking {
        val segmentBytes = ByteArray(50_000) { index -> (index % 251).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == null) {
                    // Whole-body request (no clen hint)
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Length", segmentBytes.size.toString())
                        .setBody(Buffer().write(segmentBytes))
                }
                val value = range.removePrefix("bytes=")
                val start = value.substringBefore('-').toLong()
                val end = value.substringAfter('-').toLong()
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${segmentBytes.size}")
                    .setHeader("Content-Length", (end - start + 1).toString())
                    .setBody(Buffer().write(segmentBytes, start.toInt(), (end - start + 1).toInt()))
            }
        }
        val segmentUrl = server.url("/segment1.mp4?clen=${segmentBytes.size}&token=abc").toString()
        val mediaId = "dash-track-1"
        // Simulate the resolver seam recording the segment URL, as it does in
        // production for every DataSource.open call.
        SmartTrackBuffer.recordResolvedStream(segmentUrl, segmentUrl, emptyMap())

        val file = SmartTrackBuffer.downloadSegment(
            playbackUri = segmentUrl,
            mediaId = mediaId,
            stream = SmartTrackBuffer.Stream(segmentUrl),
            fetcher = SmartBufferFetcher(OkHttpClient()),
        )

        assertNotNull(file)
        assertTrue(file!!.exists())
        assertArrayEquals(segmentBytes, file.readBytes())

        // The segment is available via acquirePlaybackBuffer using its URI.
        val view = SmartTrackBuffer.acquirePlaybackBuffer(segmentUrl)
        assertNotNull(view)
        try {
            assertTrue(view!!.complete)
            assertEquals(segmentBytes.size.toLong(), view.availablePrefix)
            assertEquals(segmentBytes.size.toLong(), view.availableFrom(0))
            val buf = ByteArray(100)
            assertEquals(100, view.readAt(0, buf, 0, 100))
            assertArrayEquals(segmentBytes.copyOfRange(0, 100), buf.copyOfRange(0, 100))
        } finally {
            view!!.close()
        }
    }

    @Test
    fun `downloadSegment failure does not crash and leaves no usable copy`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }
        val segmentUrl = server.url("/segment-fail.mp4?clen=100&token=xyz").toString()
        SmartTrackBuffer.recordResolvedStream(segmentUrl, segmentUrl, emptyMap())

        val file = SmartTrackBuffer.downloadSegment(
            playbackUri = segmentUrl,
            mediaId = "dash-track-fail",
            stream = SmartTrackBuffer.Stream(segmentUrl),
            fetcher = SmartBufferFetcher(OkHttpClient()),
        )

        assertNull(file)
        // No usable copy should be available.
        val view = SmartTrackBuffer.acquirePlaybackBuffer(segmentUrl)
        assertNull(view)
    }

    @Test
    fun `multiple segments for same mediaId are tracked independently`() = runBlocking {
        val seg1Bytes = ByteArray(30_000) { index -> (index % 251).toByte() }
        val seg2Bytes = ByteArray(40_000) { index -> ((index + 100) % 251).toByte() }
        var seg1Served = false
        var seg2Served = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                if (path.contains("segment1")) {
                    seg1Served = true
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-${seg1Bytes.size - 1}/${seg1Bytes.size}")
                        .setHeader("Content-Length", seg1Bytes.size.toString())
                        .setBody(Buffer().write(seg1Bytes))
                }
                if (path.contains("segment2")) {
                    seg2Served = true
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-${seg2Bytes.size - 1}/${seg2Bytes.size}")
                        .setHeader("Content-Length", seg2Bytes.size.toString())
                        .setBody(Buffer().write(seg2Bytes))
                }
                return MockResponse().setResponseCode(404)
            }
        }
        val mediaId = "dash-track-multi"
        val seg1Url = server.url("/segment1.mp4?clen=${seg1Bytes.size}&token=1").toString()
        val seg2Url = server.url("/segment2.mp4?clen=${seg2Bytes.size}&token=2").toString()
        SmartTrackBuffer.recordResolvedStream(seg1Url, seg1Url, emptyMap())
        SmartTrackBuffer.recordResolvedStream(seg2Url, seg2Url, emptyMap())

        val f1 = SmartTrackBuffer.downloadSegment(
            seg1Url, mediaId, SmartTrackBuffer.Stream(seg1Url),
            fetcher = SmartBufferFetcher(OkHttpClient()),
        )
        val f2 = SmartTrackBuffer.downloadSegment(
            seg2Url, mediaId, SmartTrackBuffer.Stream(seg2Url),
            fetcher = SmartBufferFetcher(OkHttpClient()),
        )

        assertNotNull(f1)
        assertNotNull(f2)
        assertTrue(seg1Served)
        assertTrue(seg2Served)

        // Both segments are independently available.
        val v1 = SmartTrackBuffer.acquirePlaybackBuffer(seg1Url)
        assertNotNull(v1)
        try {
            assertTrue(v1!!.complete)
            assertEquals(seg1Bytes.size.toLong(), v1.availablePrefix)
        } finally {
            v1!!.close()
        }
        val v2 = SmartTrackBuffer.acquirePlaybackBuffer(seg2Url)
        assertNotNull(v2)
        try {
            assertTrue(v2!!.complete)
            assertEquals(seg2Bytes.size.toLong(), v2.availablePrefix)
        } finally {
            v2!!.close()
        }

        // Forgetting the mediaId removes both segment records.
        SmartTrackBuffer.forget(mediaId)
        assertNull(SmartTrackBuffer.acquirePlaybackBuffer(seg1Url))
        assertNull(SmartTrackBuffer.acquirePlaybackBuffer(seg2Url))
    }

    @Test
    fun `concurrent segment downloads are deduplicated and complete copies are not overwritten`() = runBlocking {
        val segmentBytes = ByteArray(32_000) { index -> ((index * 7) % 251).toByte() }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fetcher = object : SmartBufferFetcher(OkHttpClient()) {
            override suspend fun fetch(
                url: String,
                headers: Map<String, String>,
                destination: File,
                totalHint: Long?,
                onRefusal: (Int) -> Unit,
                onProgress: (written: Long, total: Long) -> Unit,
                isHolding: () -> Boolean,
            ): Long {
                calls.incrementAndGet()
                destination.parentFile?.mkdirs()
                destination.writeBytes(segmentBytes)
                started.complete(Unit)
                release.await()
                onProgress(segmentBytes.size.toLong(), segmentBytes.size.toLong())
                return segmentBytes.size.toLong()
            }
        }
        val segmentUrl = "https://media.example/seg-dedupe.m4s?token=abc"
        val stream = SmartTrackBuffer.Stream(segmentUrl)

        val first = async {
            SmartTrackBuffer.downloadSegment(segmentUrl, "dash-dedupe", stream, fetcher = fetcher)
        }
        started.await()
        val second = async {
            SmartTrackBuffer.downloadSegment(segmentUrl, "dash-dedupe", stream, fetcher = fetcher)
        }
        delay(100)
        release.complete(Unit)
        val firstFile = first.await()
        val secondFile = second.await()

        assertNotNull(firstFile)
        assertEquals(firstFile, secondFile)
        assertEquals(1, calls.get())
        assertArrayEquals(segmentBytes, firstFile!!.readBytes())

        // A duplicate call after completion is served from the complete record
        // and must not start another download or overwrite the file.
        val third = SmartTrackBuffer.downloadSegment(segmentUrl, "dash-dedupe", stream, fetcher = fetcher)
        assertEquals(firstFile, third)
        assertEquals(1, calls.get())
        assertArrayEquals(segmentBytes, third!!.readBytes())
    }

    @Test
    fun `segment authority survives resolved stream eviction and ignores track choices`() = runBlocking {
        val segmentBytes = ByteArray(20_000) { index -> (index % 199).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                rangeAwareFor(segmentBytes).dispatch(request)
        }
        val mediaId = "dash-authority"
        val segmentUrl = server.url("/seg-authority.mp4?clen=${segmentBytes.size}&token=1").toString()
        val file = SmartTrackBuffer.downloadSegment(
            playbackUri = segmentUrl,
            mediaId = mediaId,
            stream = SmartTrackBuffer.Stream(segmentUrl),
            fetcher = SmartBufferFetcher(OkHttpClient()),
        )
        assertNotNull(file)

        // Evict the segment URL from the resolver seam's LRU and point the
        // track-level StreamChoice at unrelated bytes. Segment authority must
        // not consult either.
        repeat(200) { index ->
            SmartTrackBuffer.recordResolvedStream(
                "https://elsewhere.example/stream-$index",
                "https://elsewhere.example/stream-$index",
                emptyMap(),
            )
        }
        StreamChoice.remember(mediaId, SourceStream("https://wrong.example/track"), substituted = false)

        val view = SmartTrackBuffer.acquirePlaybackBuffer(segmentUrl)
        assertNotNull(view)
        try {
            assertTrue(view!!.complete)
            val buffer = ByteArray(segmentBytes.size)
            assertEquals(segmentBytes.size, view.readAt(0, buffer, 0, buffer.size))
            assertArrayEquals(segmentBytes, buffer)
        } finally {
            view!!.close()
        }
        assertNull(SmartTrackBuffer.acquirePlaybackBuffer("https://wrong.example/track"))
    }

    @Test
    fun `a rendition change retires stale segment copies and jobs`() = runBlocking {
        val segmentBytes = ByteArray(24_000) { index -> ((index + 11) % 251).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                rangeAwareFor(segmentBytes).dispatch(request)
        }
        val mediaId = "dash-rendition"
        val segmentUrl = server.url("/seg-old.mp4?clen=${segmentBytes.size}&token=old").toString()
        val file = SmartTrackBuffer.downloadSegment(
            playbackUri = segmentUrl,
            mediaId = mediaId,
            stream = SmartTrackBuffer.Stream(segmentUrl),
            fetcher = SmartBufferFetcher(OkHttpClient()),
            renditionKey = "old-rendition",
        )
        assertNotNull(file)
        assertTrue(file!!.exists())

        SmartTrackBuffer.markManifestTracked(
            mediaId = mediaId,
            renditionKey = "new-rendition",
        )

        assertNull(SmartTrackBuffer.acquirePlaybackBuffer(segmentUrl))
        assertFalse(file.exists())
        assertNull(SmartTrackBuffer.segmentIdentityFor(segmentUrl))
    }

    private fun rangeAwareFor(bytes: ByteArray): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range")
            if (range == null) {
                return MockResponse().setResponseCode(200)
                    .setHeader("Content-Length", bytes.size.toString())
                    .setBody(Buffer().write(bytes))
            }
            val value = range.removePrefix("bytes=")
            val start = value.substringBefore('-').toLong()
            val end = minOf(value.substringAfter('-').toLong(), (bytes.size - 1).toLong())
            val count = (end - start + 1).toInt()
            return MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                .setHeader("Content-Length", count.toString())
                .setBody(Buffer().write(bytes, start.toInt(), count))
        }
    }

    @Test
    fun `tokens are deterministic and bounded`() {
        assertEquals(SmartTrackBuffer.tokenFor("video-1"), SmartTrackBuffer.tokenFor("video-1"))
        assertTrue(SmartTrackBuffer.tokenFor("video-1") != SmartTrackBuffer.tokenFor("video-2"))
        assertEquals(16, SmartTrackBuffer.tokenFor("video-1").length)
    }

    /** Pins [mediaId] to [url], as the player's resolver would. */
    private fun pinned(mediaId: String, url: String) {
        StreamChoice.remember(mediaId, SourceStream(url), substituted = false)
    }

    private fun wholeBody(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
    }

    private fun rangeAware(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range") ?: return wholeBody().dispatch(request)
            val value = range.removePrefix("bytes=")
            val start = value.substringBefore('-').toLong()
            val end = minOf(value.substringAfter('-').toLong(), (payload.size - 1).toLong())
            return MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                .setBody(Buffer().write(payload, start.toInt(), (end - start + 1).toInt()))
        }
    }

    private companion object {
        const val PAYLOAD_BYTES = 120_000
    }
}
