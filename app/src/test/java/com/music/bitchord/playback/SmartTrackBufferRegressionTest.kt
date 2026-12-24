package com.music.bitchord.playback

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression coverage for Smart Track Buffering: every supported quality,
 * current-track-only buffering, offline/partial disconnect behaviour, seamless
 * handover at exact offsets, lifecycle cleanup, rapid switching, cancellation,
 * retries and providers without Range support.
 *
 * These run on the JVM with real HTTP responses and real files. The handover
 * engine exercised here is the same one [SmartTrackBuffer.DataSourceFactory]
 * wraps for Media3; no unit test substitutes faking a completed copy for an
 * actual verified download.
 */
class SmartTrackBufferRegressionTest {

    private lateinit var server: MockWebServer
    private lateinit var directory: File

    private val payload = makePayload(600_000)

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        directory = Files.createTempDirectory("smart-buffer-regression").toFile()
        SmartTrackBuffer.prepare(directory)
        AppSettings.smartTrackBuffering.value = false
    }

    @After
    fun tearDown() {
        AppSettings.smartTrackBuffering.value = false
        SmartTrackBuffer.release()
        runCatching { server.shutdown() }
        directory.deleteRecursively()
    }

    // ── 1. Every supported quality ─────────────────────────────────────────

    @Test
    fun `all supported audio qualities download completely with their headers`() = runBlocking {
        data class Quality(
            val name: String,
            val size: Int,
            val ranged: Boolean,
            val headers: Map<String, String>,
        )

        val cases = listOf(
            Quality("standard", 80_000, ranged = false, headers = mapOf("X-Quality" to "standard")),
            Quality("high", 120_000, ranged = true, headers = mapOf("X-Quality" to "high")),
            Quality(
                "lossless",
                180_000,
                ranged = true,
                headers = mapOf("X-Quality" to "lossless", "Authorization" to "Bearer test"),
            ),
            Quality(
                "hi-res lossless",
                320_000,
                ranged = true,
                headers = mapOf("X-Quality" to "hi-res lossless", "Cookie" to "a=b"),
            ),
        )

        for (quality in cases) {
            val bytes = makePayload(quality.size)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.getHeader("X-Quality") != quality.name) {
                        return MockResponse().setResponseCode(400)
                    }
                    if (quality.headers["Authorization"] != null &&
                        request.getHeader("Authorization") != quality.headers["Authorization"]
                    ) {
                        return MockResponse().setResponseCode(401)
                    }
                    if (quality.headers["Cookie"] != null &&
                        request.getHeader("Cookie") != quality.headers["Cookie"]
                    ) {
                        return MockResponse().setResponseCode(401)
                    }
                    return rangeResponse(request, bytes)
                }
            }
            val mediaId = "quality-${quality.name.replace(' ', '-')}"
            val playbackUri = "bitchord://watch?v=$mediaId&quality=${quality.name.replace(' ', '_')}"
            val streamPath = "/audio/${quality.name.replace(' ', '_')}"
            val url = server.url(streamPath).toString() +
                if (quality.ranged) "?clen=${bytes.size}" else ""
            SmartTrackBuffer.recordResolvedStream(playbackUri, url, quality.headers)

            val file = SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url, quality.headers),
                fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 32_768L),
                retryDelayMs = 1L,
            )

            assertNotNull("${quality.name} must buffer completely", file)
            assertArrayEquals(bytes, file!!.readBytes())
            assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
            assertEquals(mediaId, SmartTrackBuffer.status.value.mediaId)
            assertEquals(file, SmartTrackBuffer.copyForPlayback(playbackUri)?.file)

            SmartTrackBuffer.forget(mediaId)
            assertFalse("${quality.name} copy should be cleaned up", file.exists())
        }
    }

    // ── 2 & 3. Current track only, no upcoming-track buffering ─────────────

    @Test
    fun `only the current playing track is buffered and holds bandwidth while filling`() = runBlocking {
        AppSettings.smartTrackBuffering.value = true
        val mediaId = "current-only"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val streamUrl = "https://current.example/audio.flac?clen=${payload.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, streamUrl, emptyMap())
        val gated = GatedFetcher(payload)

        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(streamUrl),
                fetcher = gated,
                retryDelayMs = 1L,
            )
        }

        gated.started.await()
        assertTrue(SmartTrackBuffer.holdsBandwidthForCurrentTrack())
        assertEquals(mediaId, SmartTrackBuffer.status.value.mediaId)
        assertTrue(
            SmartTrackBuffer.status.value.state == SmartTrackBuffer.State.PARTIALLY_BUFFERED ||
                SmartTrackBuffer.status.value.state == SmartTrackBuffer.State.BUFFERING,
        )
        assertEquals(
            "a full progress count is not FULLY_BUFFERED before the verified commit",
            false,
            SmartTrackBuffer.status.value.state == SmartTrackBuffer.State.FULLY_BUFFERED,
        )

        assertFalse(SmartTrackBuffer.hasCopy("upcoming"))
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=upcoming"))
        assertEquals("only the current track's part exists while it is filling", 1, directory.listFiles()?.size)

        gated.gate.complete(Unit)
        job.join()

        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
        assertFalse(SmartTrackBuffer.holdsBandwidthForCurrentTrack())
        assertTrue(SmartTrackBuffer.hasCopy(mediaId))
        assertFalse(SmartTrackBuffer.hasCopy("upcoming"))
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=upcoming"))
        assertEquals(1, directory.listFiles()?.size)
        assertTrue(directory.listFiles()!!.none { it.extension == "part" })

        SmartTrackBuffer.forget(mediaId)
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `queued or upcoming tracks get no smart buffer work until they are current`() {
        AppSettings.smartTrackBuffering.value = true
        assertEquals(SmartTrackBuffer.State.IDLE, SmartTrackBuffer.status.value.state)
        assertFalse(SmartTrackBuffer.holdsBandwidthForCurrentTrack())
        assertFalse(SmartTrackBuffer.hasCopy("queued-1"))
        assertFalse(SmartTrackBuffer.hasCopy("queued-2"))
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=queued-1"))
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=queued-2"))
        assertTrue("no queued track can leave a part behind", directory.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `authoritative resolved stream validates upgrades and source rows over stale pins`() = runBlocking {
        val bytes = makePayload(100_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "upgrade-row"
        val playbackUri = "bitchord://watch?v=$mediaId&q=hifi&source=tidal"
        val url = server.url("/upgrade-row").toString()
        // A stale direct pin points elsewhere; the resolver seam record wins.
        StreamChoice.remember(mediaId, SourceStream("https://stale.example/other"), substituted = false)
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, mapOf("X-Upgrade" to "1"))

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url, mapOf("X-Upgrade" to "1")),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )

        assertNotNull(file)
        assertNotNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        assertNull(SmartTrackBuffer.copyForPlayback("bitchord://watch?v=$mediaId"))
        assertEquals(url, SmartTrackBuffer.resolvedStreamOf(playbackUri)?.url)

        // If playback later resolves this URI to another stream, the old copy
        // is no longer the rendition being played and must not be handed over.
        SmartTrackBuffer.recordResolvedStream(playbackUri, "https://other.example/new", emptyMap())
        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        assertFalse(SmartTrackBuffer.hasCopy(mediaId))

        // A new download of the same track and URI replaces the stale file
        // only once the new rendition is whole, then retires the old one.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
        }
        val replacementUrl = server.url("/upgrade-row-replacement").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, replacementUrl, emptyMap())
        val replacement = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(replacementUrl),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )
        assertNotNull(replacement)
        assertFalse("superseded copy must be deleted", file!!.exists())
        assertTrue(SmartTrackBuffer.hasCopy(mediaId))
        assertEquals(replacement, SmartTrackBuffer.copyForPlayback(playbackUri)?.file)
        SmartTrackBuffer.forget(mediaId)
        assertFalse(replacement!!.exists())
    }

    // ── 4. Full download + offline playback ────────────────────────────────

    @Test
    fun `a fully buffered track plays offline from its copy without the network`() = runBlocking {
        val bytes = makePayload(200_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "offline"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/offline").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )!!

        // The server going away is the offline condition: playback must not
        // need it after the complete copy is handed over.
        server.shutdown()
        val tracker = Tracker().apply { networkAvailable = false }
        val engine = engine(tracker)
        try {
            engine.open(HandoverRequest(playbackUri, 0L, -1L, FakePayload(bytes, tracker)))
            val out = engine.readToEnd()
            assertArrayEquals(bytes, out)
            assertEquals(0, tracker.upstreamCreated)
            assertEquals(0, tracker.upstreamOpened)
            assertEquals(1, tracker.localOpened)
            assertEquals(0L, tracker.lastLocalPosition)
        } finally {
            engine.close()
            SmartTrackBuffer.forget(mediaId)
        }
        assertEquals(1, tracker.localClosed)
        assertFalse(file.exists())
    }

    // ── 5. Disconnect during partial buffering ─────────────────────────────

    @Test
    fun `a disconnect during partial buffering keeps the prefix and resumes`() = runBlocking {
        val bytes = makePayload(200_000)
        server.dispatcher = rangeAware { bytes }
        val mediaId = "disconnect-partial"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/partial").toString() + "?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val partial = 60_000
        val fetcher = FailOncePartialFetcher(
            delegate = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            bytes = bytes,
            partial = partial,
        )

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = fetcher,
            retryDelayMs = 1L,
        )

        assertNotNull(file)
        assertArrayEquals(bytes, file!!.readBytes())
        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
        val firstRequest = server.takeRequest(1, TimeUnit.SECONDS)
        assertNotNull("the retry should resume over HTTP", firstRequest)
        val startedAt = firstRequest!!.getHeader("Range")!!
            .removePrefix("bytes=").substringBefore('-').toLong()
        assertEquals("resume must start at the kept prefix", partial.toLong(), startedAt)
    }

    @Test
    fun `an interrupted download that never recovers is never called complete`() = runBlocking {
        val bytes = makePayload(120_000)
        val mediaId = "disconnect-dead"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://dead.example/track?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val fetcher = AlwaysPartialFailFetcher(bytes, partial = 30_000)

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = fetcher,
            retryDelayMs = 1L,
            retryWindowMs = 0L,
        )

        assertNull(file)
        // The failed copy is not complete, but the bytes it did download stay
        // readable: a player that lost its connection can still seek inside
        // them and finish the track from disk once it is whole.
        assertEquals(SmartTrackBuffer.State.PARTIALLY_BUFFERED, SmartTrackBuffer.status.value.state)
        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        val view = SmartTrackBuffer.acquirePlaybackBuffer(playbackUri)
        assertNotNull("the downloaded prefix must stay usable", view)
        try {
            assertEquals(30_000L, view!!.availablePrefix)
            val buffer = ByteArray(30_000)
            assertEquals(30_000, view.readAt(0L, buffer, 0, buffer.size))
            assertArrayEquals(bytes.copyOfRange(0, 30_000), buffer)
        } finally {
            view!!.close()
        }
        SmartTrackBuffer.forget(mediaId)
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    // ── 6. Disconnect after full buffering ─────────────────────────────────

    @Test
    fun `handover continues offline after the copy completes mid-stream`() = runBlocking {
        val bytes = payload
        val mediaId = "handover-mid"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/mid-stream").toString()
        server.dispatcher = wholeBody(bytes)
        val tracker = Tracker()
        val engine = engine(tracker)
        try {
            // Playback starts on the network before any copy exists.
            engine.open(HandoverRequest(playbackUri, 0L, -1L, FakePayload(bytes, tracker)))
            val prefix = engine.readExact(HandoverEngine.HANDOVER_CHECK_EVERY_BYTES.toInt())
            assertArrayEquals(bytes.copyOfRange(0, prefix.size), prefix)
            assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))

            // While it streams the first 256 KiB, the whole copy completes.
            SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
            val file = SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url),
                fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 65_536L),
                retryDelayMs = 1L,
            )
            assertNotNull(file)

            // The connection can now go away; handover and the rest must use disk.
            server.shutdown()
            tracker.networkAvailable = false
            val rest = engine.readToEnd()
            val combined = prefix + rest
            assertArrayEquals(bytes, combined)
            assertEquals(HandoverEngine.HANDOVER_CHECK_EVERY_BYTES, tracker.lastLocalPosition)
            assertEquals(1, tracker.localOpened)
            assertEquals(1, tracker.upstreamClosed)
            assertEquals(1, tracker.upstreamOpened)
        } finally {
            engine.close()
            SmartTrackBuffer.forget(mediaId)
        }
    }

    // ── 7. Seamless handover at different offsets ──────────────────────────

    @Test
    fun `handover starts at the exact requested offset for bounded and unbounded opens`() = runBlocking {
        val bytes = makePayload(150_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "handover-offsets"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/offsets").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )!!
        val tracker = Tracker().apply { networkAvailable = false }
        val engine = engine(tracker)
        val cases = listOf(
            Triple(0L, -1L, bytes.size.toLong()),
            Triple(1L, -1L, bytes.size - 1L),
            Triple(4_096L, 1_000L, 1_000L),
            Triple(65_535L, 20_000L, 20_000L),
            Triple(bytes.size - 100L, -1L, 100L),
            Triple(bytes.size.toLong(), -1L, 0L),
        )
        try {
            for ((offset, length, expectedLength) in cases) {
                engine.open(HandoverRequest(playbackUri, offset, length, FakePayload(bytes, tracker)))
                val out = engine.readToEnd()
                assertEquals("offset $offset length $length", expectedLength.toInt(), out.size)
                assertArrayEquals(
                    bytes.copyOfRange(offset.toInt(), (offset + expectedLength).toInt()),
                    out,
                )
                assertEquals(offset, tracker.lastLocalPosition)
                assertEquals(length, tracker.lastLocalLength)
            }
        } finally {
            engine.close()
        }
        assertEquals(cases.size, tracker.localOpened)
        assertEquals(cases.size, tracker.localClosed)
        assertEquals(0, tracker.upstreamCreated)
        // Reopening from the same engine never reused the old local source;
        // each open was a fresh local source at the requested position.
        SmartTrackBuffer.forget(mediaId)
        assertFalse(file.exists())
    }

    @Test
    fun `a copy that cannot open falls back to the network and releases its pin`() = runBlocking {
        val bytes = makePayload(80_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "copy-open-fail"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/open-fail").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )!!
        val tracker = Tracker().apply { failLocalOpen = true }
        val engine = engine(tracker)
        try {
            engine.open(HandoverRequest(playbackUri, 0L, -1L, FakePayload(bytes, tracker)))
            val out = engine.readToEnd()
            assertArrayEquals(bytes, out)
            assertEquals(1, tracker.localCreated)
            assertEquals(0, tracker.localOpened)
            assertEquals(0, tracker.localClosed)
            assertEquals(1, tracker.upstreamCreated)
            assertEquals(1, tracker.upstreamOpened)
            // The failed local open must not retain its reader pin.
            SmartTrackBuffer.forget(mediaId)
            assertFalse("unused copy must be deletable after failed open", file.exists())
        } finally {
            engine.close()
            SmartTrackBuffer.forget(mediaId)
        }
    }

    // ── 8. Track switching / temp-file cleanup ─────────────────────────────

    @Test
    fun `switching tracks retires only the old copy and never deletes a file in use`() = runBlocking {
        val bytes = makePayload(100_000)
        server.dispatcher = wholeBody(bytes)
        val uriA = "bitchord://watch?v=track-a"
        val uriB = "bitchord://watch?v=track-b"
        val urlA = server.url("/a").toString()
        val urlB = server.url("/b").toString()
        SmartTrackBuffer.recordResolvedStream(uriA, urlA, emptyMap())
        SmartTrackBuffer.recordResolvedStream(uriB, urlB, emptyMap())
        val fetcher = { SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L) }
        val fileA = SmartTrackBuffer.download(
            "track-a", uriA, SmartTrackBuffer.Stream(urlA), fetcher(), retryDelayMs = 1L,
        )!!
        val fileB = SmartTrackBuffer.download(
            "track-b", uriB, SmartTrackBuffer.Stream(urlB), fetcher(), retryDelayMs = 1L,
        )!!
        assertTrue(fileA.exists())
        assertTrue(fileB.exists())
        assertEquals(2, directory.listFiles()?.size)

        val tracker = Tracker().apply { networkAvailable = false }
        val engine = engine(tracker)
        engine.open(HandoverRequest(uriB, 0L, 1_000L, FakePayload(bytes, tracker)))
        val first = engine.readExact(100)
        assertArrayEquals(bytes.copyOfRange(0, 100), first)

        // The queue moves on from A to B: only A's file goes.
        SmartTrackBuffer.forget("track-a")
        assertFalse(fileA.exists())
        assertTrue(fileB.exists())
        assertNull(SmartTrackBuffer.copyForPlayback(uriA))
        assertNotNull(SmartTrackBuffer.copyForPlayback(uriB))

        // The queue moves on again while a crossfade is still reading B.
        SmartTrackBuffer.forget("track-b")
        assertNull(SmartTrackBuffer.copyForPlayback(uriB))
        assertFalse(SmartTrackBuffer.hasCopy("track-b"))
        assertTrue("a file still being read must not be unlinked", fileB.exists())

        val rest = engine.readToEnd()
        assertEquals("the reader still reads its full bounded span", 900, rest.size)
        assertArrayEquals(bytes.copyOfRange(100, 1_000), rest)
        engine.close()
        assertFalse("retired file is removed once its last reader closes", fileB.exists())
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    // ── 9. Rapid consecutive track changes ─────────────────────────────────

    @Test
    fun `rapid track changes cancel old jobs and stale runs cannot publish or register`() = runBlocking {
        val bytes = makePayload(80_000)
        val stale = mutableListOf<Pair<GatedFetcher, kotlinx.coroutines.Job>>()
        repeat(4) { index ->
            val mediaId = "rapid-$index"
            val playbackUri = "bitchord://watch?v=$mediaId"
            val streamUrl = "https://rapid.example/$index?clen=${bytes.size}"
            SmartTrackBuffer.recordResolvedStream(playbackUri, streamUrl, emptyMap())
            val gated = GatedFetcher(bytes, nonCancellable = true)
            val job = launch(Dispatchers.Default) {
                SmartTrackBuffer.download(
                    mediaId = mediaId,
                    playbackUri = playbackUri,
                    stream = SmartTrackBuffer.Stream(streamUrl),
                    fetcher = gated,
                    retryDelayMs = 1L,
                )
            }
            gated.started.await()
            job.cancel()
            stale += gated to job
        }

        val finalId = "rapid-final"
        val finalUri = "bitchord://watch?v=$finalId"
        val finalUrl = "https://rapid.example/final?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(finalUri, finalUrl, emptyMap())
        val finalFile = SmartTrackBuffer.download(
            mediaId = finalId,
            playbackUri = finalUri,
            stream = SmartTrackBuffer.Stream(finalUrl),
            fetcher = ImmediateFetcher(bytes),
            retryDelayMs = 1L,
        )
        assertNotNull(finalFile)

        // Let every cancelled run wake up after the final track is published.
        stale.forEach { (gated, _) -> gated.gate.complete(Unit) }
        stale.forEach { (_, job) -> job.join() }

        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
        assertEquals(finalId, SmartTrackBuffer.status.value.mediaId)
        assertNotNull(SmartTrackBuffer.copyForPlayback(finalUri))
        assertTrue(SmartTrackBuffer.hasCopy(finalId))
        for (index in 0 until 4) {
            val mediaId = "rapid-$index"
            val playbackUri = "bitchord://watch?v=$mediaId"
            assertEquals("stale run $index must not publish", finalId, SmartTrackBuffer.status.value.mediaId)
            assertFalse(SmartTrackBuffer.hasCopy(mediaId))
            assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        }
        val files = directory.listFiles().orEmpty()
        assertEquals("only the final track's copy remains", 1, files.size)
        assertEquals(finalFile, files.single())
        assertTrue(files.none { it.extension == "part" })
        SmartTrackBuffer.forget(finalId)
    }

    // ── 10. Cancellation and retry ─────────────────────────────────────────

    @Test
    fun `cancelling a download removes its partial file and never publishes it`() = runBlocking {
        val bytes = makePayload(80_000)
        val mediaId = "cancel-me"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val streamUrl = "https://cancel.example/track?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, streamUrl, emptyMap())
        val gated = GatedFetcher(bytes)
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(streamUrl),
                fetcher = gated,
                retryDelayMs = 1L,
            )
        }
        gated.started.await()
        assertEquals(1, directory.listFiles()?.size)

        job.cancel()
        job.join()

        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        assertFalse(SmartTrackBuffer.hasCopy(mediaId))
        assertTrue(
            SmartTrackBuffer.status.value.state != SmartTrackBuffer.State.FULLY_BUFFERED,
        )
        assertTrue("cancelled part file must be removed", directory.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `transient failures are retried until the copy completes`() = runBlocking {
        val bytes = makePayload(160_000)
        server.dispatcher = rangeAware { bytes }
        val mediaId = "retry-success"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/retry").toString() + "?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val fetcher = FailTwiceThenSucceedFetcher(
            delegate = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            bytes = bytes,
        )

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = fetcher,
            retryDelayMs = 1L,
        )

        assertNotNull(file)
        assertArrayEquals(bytes, file!!.readBytes())
        assertEquals(3, fetcher.attempts)
        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
    }

    @Test
    fun `an expired url fails cleanly after its attempts without a copy`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(410)
        }
        val mediaId = "expired"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/expired").toString() + "?clen=120000"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )

        assertNull(file)
        // A 410 is a verdict, not a flaky connection: one request, no retries.
        assertEquals(1, server.requestCount)
        assertEquals(SmartTrackBuffer.State.BUFFERING_FAILED, SmartTrackBuffer.status.value.state)
        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `a track over the size ceiling is refused before spending network`() = runBlocking {
        val mediaId = "too-large"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://large.example/track?clen=${SmartTrackBuffer.MAX_TRACK_BYTES + 1}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )

        assertNull(file)
        assertEquals(0, server.requestCount)
        assertEquals(SmartTrackBuffer.State.BUFFERING_FAILED, SmartTrackBuffer.status.value.state)
        assertNull(SmartTrackBuffer.copyForPlayback(playbackUri))
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    // ── 11. Providers without Range support (HTTP response shapes) ─────────

    @Test
    fun `a provider that ignores Range is accepted as a whole verified body`() = runBlocking {
        val bytes = makePayload(90_000)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
        }
        val mediaId = "no-range"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/no-range").toString() + "?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())

        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )

        assertNotNull(file)
        assertArrayEquals(bytes, file!!.readBytes())
        assertEquals(SmartTrackBuffer.State.FULLY_BUFFERED, SmartTrackBuffer.status.value.state)
    }

    // Helpers ───────────────────────────────────────────────────────────────

    private fun makePayload(size: Int) = ByteArray(size) { index ->
        when {
            index < 4 -> "fLaC"[index].code.toByte()
            else -> (index % 251).toByte()
        }
    }

    private fun wholeBody(bytes: ByteArray): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
    }

    private fun rangeAware(bytes: () -> ByteArray): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = rangeResponse(request, bytes())
    }

    private fun rangeResponse(request: RecordedRequest, bytes: ByteArray): MockResponse {
        val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(200)
            .setBody(Buffer().write(bytes))
        val value = range.removePrefix("bytes=")
        val start = value.substringBefore('-').toLong()
        // Open-ended range (e.g. "bytes=0-"): serve from start to end of resource.
        val endPart = value.substringAfter('-')
        val requestedEnd = if (endPart.isEmpty()) Long.MAX_VALUE else endPart.toLong()
        if (start >= bytes.size) return MockResponse().setResponseCode(416)
        val end = minOf(requestedEnd, (bytes.size - 1).toLong())
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
            .setBody(Buffer().write(bytes, start.toInt(), (end - start + 1).toInt()))
    }

    private fun engine(tracker: Tracker): HandoverEngine<FakePayload> =
        HandoverEngine(
            createUpstream = { payload ->
                tracker.upstreamCreated++
                NetworkChannel(payload, tracker)
            },
            acquirePlayback = { uri ->
                tracker.localCreated++
                if (tracker.failLocalOpen) null else SmartTrackBuffer.acquirePlaybackBuffer(uri)
            },
            onLocalOpen = { _, position, length ->
                tracker.localOpened++
                tracker.lastLocalPosition = position
                tracker.lastLocalLength = length
            },
            onLocalRead = { _, count ->
                tracker.localBytes += count
            },
            onLocalClose = {
                tracker.localClosed++
            },
        )

    private fun HandoverEngine<FakePayload>.readToEnd(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val n = read(buffer, 0, buffer.size)
            if (n < 0) break
            if (n > 0) out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun HandoverEngine<FakePayload>.readExact(count: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(minOf(8_192, count))
        var filled = 0
        while (filled < count) {
            val want = minOf(buffer.size, count - filled)
            val n = read(buffer, 0, want)
            if (n < 0) break
            if (n > 0) {
                out.write(buffer, 0, n)
                filled += n
            }
        }
        return out.toByteArray()
    }

    private data class FakePayload(val bytes: ByteArray, val tracker: Tracker)

    private class Tracker {
        var networkAvailable = true
        var failLocalOpen = false
        var upstreamCreated = 0
        var upstreamOpened = 0
        var upstreamClosed = 0
        var localCreated = 0
        var localOpened = 0
        var localClosed = 0
        var lastLocalPosition = -1L
        var lastLocalLength = -1L
        var localBytes = 0L
    }

    private class NetworkChannel(
        private val payload: FakePayload,
        private val tracker: Tracker,
    ) : HandoverChannel<FakePayload> {
        private var position = 0L
        private var limit = 0L
        private var closed = false

        override fun open(payload: FakePayload, position: Long, length: Long): Long {
            if (!tracker.networkAvailable) throw IOException("network unavailable")
            tracker.upstreamOpened++
            this.position = position
            limit = if (length >= 0) {
                minOf(payload.bytes.size.toLong(), position + length)
            } else {
                payload.bytes.size.toLong()
            }
            if (position > payload.bytes.size) throw IOException("position past stream")
            return (limit - position).coerceAtLeast(0L)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!tracker.networkAvailable) throw IOException("network unavailable")
            if (closed) throw IOException("channel closed")
            if (position >= limit) return -1
            val want = minOf(length.toLong(), limit - position).toInt()
            if (want <= 0) return -1
            System.arraycopy(payload.bytes, position.toInt(), buffer, offset, want)
            position += want
            return want
        }

        override fun close() {
            if (!closed) {
                closed = true
                tracker.upstreamClosed++
            }
        }
    }

    private class LocalChannel(
        private val file: File,
        private val tracker: Tracker,
    ) : HandoverChannel<FakePayload> {
        private var handle: RandomAccessFile? = null
        private var remaining = -1L
        private var closed = false

        override fun open(payload: FakePayload, position: Long, length: Long): Long {
            tracker.localOpened++
            tracker.lastLocalPosition = position
            tracker.lastLocalLength = length
            if (tracker.failLocalOpen) throw IOException("local copy open failed")
            val access = RandomAccessFile(file, "r")
            val available = (access.length() - position).coerceAtLeast(0L)
            remaining = if (length >= 0) minOf(length, available) else available
            access.seek(position)
            handle = access
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (closed) throw IOException("local channel closed")
            val access = handle ?: throw IOException("local channel not open")
            if (remaining == 0L) return -1
            val want = if (remaining >= 0) minOf(length.toLong(), remaining).toInt() else length
            if (want <= 0) return -1
            val read = access.read(buffer, offset, want)
            if (read > 0 && remaining >= 0) remaining -= read
            return read
        }

        override fun close() {
            if (!closed) {
                closed = true
                runCatching { handle?.close() }
                handle = null
                tracker.localClosed++
            }
        }
    }

    /**
     * Writes a full valid part, publishes progress, then waits on [gate].
     * With [nonCancellable] the wait survives job cancellation, proving a stale
     * run that eventually returns still cannot commit or publish.
     */
    private class GatedFetcher(
        private val bytes: ByteArray,
        private val nonCancellable: Boolean = false,
    ) : SmartBufferFetcher(OkHttpClient()) {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            destination.writeBytes(bytes)
            onProgress(bytes.size.toLong() / 2, bytes.size.toLong())
            started.complete(Unit)
            if (nonCancellable) {
                withContext(NonCancellable) { gate.await() }
            } else {
                gate.await()
            }
            return bytes.size.toLong()
        }
    }

    private class ImmediateFetcher(private val bytes: ByteArray) : SmartBufferFetcher(OkHttpClient()) {
        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            destination.writeBytes(bytes)
            onProgress(bytes.size.toLong(), bytes.size.toLong())
            return bytes.size.toLong()
        }
    }

    private class FailOncePartialFetcher(
        private val delegate: SmartBufferFetcher,
        private val bytes: ByteArray,
        private val partial: Int,
    ) : SmartBufferFetcher(OkHttpClient()) {
        private var failed = false

        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            if (!failed) {
                failed = true
                destination.writeBytes(bytes.copyOfRange(0, partial))
                onProgress(partial.toLong(), bytes.size.toLong())
                throw IOException("connection reset during partial download")
            }
            return delegate.fetch(
                url = url,
                headers = headers,
                destination = destination,
                totalHint = totalHint,
                onRefusal = onRefusal,
                onProgress = onProgress,
                isHolding = isHolding,
            )
        }
    }

    private class AlwaysPartialFailFetcher(
        private val bytes: ByteArray,
        private val partial: Int,
    ) : SmartBufferFetcher(OkHttpClient()) {
        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            destination.writeBytes(bytes.copyOfRange(0, partial))
            onProgress(partial.toLong(), bytes.size.toLong())
            throw IOException("connection reset during partial download")
        }
    }

    private class FailTwiceThenSucceedFetcher(
        private val delegate: SmartBufferFetcher,
        private val bytes: ByteArray,
    ) : SmartBufferFetcher(OkHttpClient()) {
        var attempts = 0
            private set

        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            attempts++
            if (attempts <= 2) {
                destination.writeBytes(bytes.copyOfRange(0, 10_000 * attempts))
                onProgress(destination.length(), bytes.size.toLong())
                throw IOException("transient failure $attempts")
            }
            return delegate.fetch(
                url = url,
                headers = headers,
                destination = destination,
                totalHint = totalHint,
                onRefusal = onRefusal,
                onProgress = onProgress,
                isHolding = isHolding,
            )
        }
    }
}
