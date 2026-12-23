package com.music.bitchord.playback

import com.music.bitchord.data.sources.StreamFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Local audio buffered by Smart Track Buffering is a random-access source,
 * not a one-way stream. These tests cover exact byte-offset seeks in every
 * direction, offline playback from a complete copy, seeking inside a partial
 * prefix, coordinating a range fetch for a seek ahead, and seeking while a
 * stream is being handed over to its buffered file.
 */
class SmartTrackBufferSeekTest {

    private lateinit var server: MockWebServer
    private lateinit var directory: File

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        directory = Files.createTempDirectory("smart-buffer-seek").toFile()
        SmartTrackBuffer.prepare(directory)
        com.music.bitchord.data.settings.AppSettings.smartTrackBuffering.value = false
    }

    @After
    fun tearDown() {
        com.music.bitchord.data.settings.AppSettings.smartTrackBuffering.value = false
        SmartTrackBuffer.release()
        runCatching { server.shutdown() }
        directory.deleteRecursively()
    }

    @Test
    fun `a complete copy supports forward backward and repeated seeks offline`() = runBlocking {
        val bytes = makePayload(240_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "seek-complete"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/complete").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val file = SmartTrackBuffer.download(
            mediaId = mediaId,
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(url),
            fetcher = SmartBufferFetcher(OkHttpClient(), chunkBytes = 16_384L),
            retryDelayMs = 1L,
        )!!
        server.shutdown()

        val tracker = Tracker().apply { networkAvailable = false }
        val engine = engine(tracker)
        // Timestamps map to absolute byte offsets before reaching the data
        // source; these opens exercise arbitrary offsets (forward, backward,
        // repeated, bounded, unbounded and exact EOF).
        val seeks = listOf(
            Seek(0L, -1L, bytes.size),
            Seek(180_000L, 20_000L, 20_000),
            Seek(45_678L, -1L, bytes.size - 45_678),
            Seek(180_000L, 20_000L, 20_000),
            Seek(239_950L, 100L, 50),
            Seek(239_950L, 1_000L, 50),
            Seek(bytes.size.toLong(), -1L, 0),
            Seek(4_096L, 1_000L, 1_000),
        )
        try {
            for (seek in seeks) {
                val opened = engine.open(
                    HandoverRequest(playbackUri, seek.offset, seek.length, FakePayload(bytes, tracker)),
                )
                assertEquals(
                    "reported open length for ${seek.offset}+${seek.length}",
                    seek.expected.toLong(),
                    opened,
                )
                val out = engine.readToEnd()
                assertEquals("read size at ${seek.offset}", seek.expected, out.size)
                assertArrayEquals(
                    bytes.copyOfRange(seek.offset.toInt(), seek.offset.toInt() + seek.expected),
                    out,
                )
            }
        } finally {
            engine.close()
        }

        assertEquals("offline seeks must never open upstream", 0, tracker.upstreamCreated)
        assertEquals(0, tracker.upstreamOpened)
        assertEquals(seeks.size, tracker.localOpened)
        assertEquals(
            seeks.map { it.offset },
            tracker.localOpenPositions,
        )
        assertEquals(seeks.size, tracker.localClosed)
        assertEquals(seeks.sumOf { it.expected.toLong() }, tracker.localBytes)
        SmartTrackBuffer.forget(mediaId)
        assertFalse(file.exists())
    }

    @Test
    fun `a partial buffer serves its downloaded prefix offline and refuses a gap`() = runBlocking {
        val bytes = makePayload(300_000)
        val prefix = 80_000
        val mediaId = "seek-partial-offline"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://seek.example/partial?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val paused = PausedPrefixFetcher(bytes, prefix)
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url),
                fetcher = paused,
                retryDelayMs = 1L,
            )
        }
        paused.started.await()

        val view = SmartTrackBuffer.acquirePlaybackBuffer(playbackUri)
        assertNotNull(view)
        try {
            assertFalse(view!!.complete)
            assertEquals(prefix.toLong(), view.availablePrefix)
            assertEquals(prefix.toLong(), view.availableFrom(0))
            assertTrue(view.availableFrom(prefix - 1L) > 0)
            assertEquals(0L, view.availableFrom(prefix.toLong()))
            val buf = ByteArray(16)
            assertEquals(16, view.readAt(prefix - 16L, buf, 0, buf.size))
            assertArrayEquals(bytes.copyOfRange(prefix - 16, prefix), buf)
            assertEquals("an undownloaded gap is not served as zeroes", 0, view.readAt(prefix.toLong(), buf, 0, buf.size))
        } finally {
            view!!.close()
        }

        val tracker = Tracker().apply { networkAvailable = false }
        val engine = engine(tracker)
        try {
            for (seek in listOf(
                Seek(0L, prefix.toLong(), prefix),
                Seek(50_000L, 10_000L, 10_000),
                Seek(prefix - 100L, 100L, 100),
                Seek(bytes.size.toLong(), -1L, 0),
            )) {
                val opened = engine.open(
                    HandoverRequest(playbackUri, seek.offset, seek.length, FakePayload(bytes, tracker)),
                )
                val out = engine.readToEnd()
                assertEquals(seek.expected, out.size)
                assertArrayEquals(
                    bytes.copyOfRange(seek.offset.toInt(), seek.offset.toInt() + seek.expected),
                    out,
                )
                if (seek.offset < prefix) {
                    assertEquals(seek.expected.toLong(), opened.coerceAtLeast(0L))
                }
            }

            val gap = runCatching {
                engine.open(HandoverRequest(playbackUri, 150_000L, 10_000L, FakePayload(bytes, tracker)))
            }
            assertTrue("offline seek into an unbuffered gap must fail cleanly", gap.exceptionOrNull() is IOException)
            assertEquals("no upstream connection could be opened offline", 0, tracker.upstreamOpened)
        } finally {
            engine.close()
            job.cancel()
            job.join()
        }
        assertTrue("cancelled partial buffer must leave no file", directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `seeking ahead coordinates a bounded range fetch and hands over at the next checkpoint`() = runBlocking {
        val bytes = makePayload(600_000)
        val prefix = 100_000
        val seekOffset = 300_000L
        val mediaId = "seek-ahead"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://seek.example/ahead?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val paused = PausedPrefixFetcher(bytes, prefix)
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url),
                fetcher = paused,
                retryDelayMs = 1L,
            )
        }
        paused.started.await()

        val tracker = Tracker().apply { networkAvailable = true }
        val engine = engine(tracker)
        try {
            // The seek target has not been downloaded: playback opens upstream
            // at that exact byte while the copy job is asked for the range.
            engine.open(HandoverRequest(playbackUri, seekOffset, -1L, FakePayload(bytes, tracker)))
            val (rangeStart, rangeLength) = withTimeout(5_000) { paused.rangeStarted.await() }
            assertEquals(seekOffset, rangeStart)
            assertEquals(
                "seek-ahead range is clipped to the end of the track",
                (bytes.size - seekOffset),
                rangeLength,
            )
            assertFalse("playback starts online until the range is ready", engine.readingFromBuffer)
            assertEquals(seekOffset, tracker.upstreamOpenPositions.single())
            val part = directory.listFiles().orEmpty().single()
            assertEquals("range fetch must not append out of order to the part file", prefix.toLong(), part.length())

            paused.rangeAllow.complete(Unit)
            awaitAvailableFrom(playbackUri, seekOffset)

            val out = engine.readToEnd()
            assertArrayEquals(bytes.copyOfRange(seekOffset.toInt(), bytes.size), out)
            assertEquals(1, tracker.upstreamOpened)
            assertEquals(1, tracker.localOpened)
            assertEquals(1, tracker.upstreamClosed)
            assertEquals("handover occurs at the next 256 KiB checkpoint", 562_144L, tracker.localOpenPositions.single())
            assertEquals(HandoverEngine.HANDOVER_CHECK_EVERY_BYTES, tracker.upstreamBytes)
            assertEquals(bytes.size - seekOffset - HandoverEngine.HANDOVER_CHECK_EVERY_BYTES, tracker.localBytes)
            // Reading to the known end of the track stops locally: no second
            // upstream open is attempted just to discover EOF.
            assertEquals(1, tracker.upstreamCreated)
        } finally {
            engine.close()
            job.cancel()
            job.join()
        }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a low bitrate stream hands over after one second of audio instead of 256 KiB`() = runBlocking {
        val bytes = makePayload(600_000)
        val prefix = 100_000
        val seekOffset = 300_000L
        val mediaId = "seek-ahead-low-bitrate"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://seek.example/low?clen=${bytes.size}"
        val format = StreamFormat(codec = "mp3", kbps = 128)
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap(), format, durationSec = 30)
        val paused = PausedPrefixFetcher(bytes, prefix)
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url, format = format, durationSec = 30),
                fetcher = paused,
                retryDelayMs = 1L,
            )
        }
        paused.started.await()

        val tracker = Tracker().apply { networkAvailable = true }
        val engine = engine(
            tracker = tracker,
            checkBytesFor = { uri -> SmartTrackBuffer.handoverCheckBytesFor(uri) },
            rangeRequestBytesFor = { uri, requested -> SmartTrackBuffer.seekAheadBytesFor(uri, requested) },
        )
        try {
            engine.open(HandoverRequest(playbackUri, seekOffset, -1L, FakePayload(bytes, tracker)))
            val (rangeStart, rangeLength) = withTimeout(5_000) { paused.rangeStarted.await() }
            assertEquals(seekOffset, rangeStart)
            assertEquals("a 128kbps seek-ahead range is four seconds", 128L * 1024, rangeLength)

            paused.rangeAllow.complete(Unit)
            awaitAvailableFrom(playbackUri, seekOffset)

            val out = engine.readToEnd()
            assertArrayEquals(bytes.copyOfRange(seekOffset.toInt(), bytes.size), out)
            assertEquals(
                "one second of 128kbps audio is 16 KiB upstream before handover",
                16L * 1024,
                tracker.upstreamBytesAtFirstLocal,
            )
            assertEquals(seekOffset + 16L * 1024, tracker.localOpenPositions.first())
            // The first handover happened after one second of audio; later
            // reopens can occur at the edges of the paused seek-ahead ranges
            // while the sequential copy is still held by the test.
            assertTrue(tracker.localOpened >= 1)
        } finally {
            engine.close()
            job.cancel()
            job.join()
        }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `seeking during handover closes the old source and starts from the new offset`() = runBlocking {
        val bytes = makePayload(200_000)
        server.dispatcher = wholeBody(bytes)
        val mediaId = "seek-handover"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = server.url("/handover").toString()
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val tracker = Tracker().apply { networkAvailable = true }
        val engine = engine(tracker)
        try {
            // Before any buffer exists, playback streams online from the
            // requested offset.
            engine.open(HandoverRequest(playbackUri, 0L, -1L, FakePayload(bytes, tracker)))
            assertArrayEquals(bytes.copyOfRange(0, 1_000), engine.readExact(1_000))
            // A seek while still streaming closes that source and opens the
            // new offset instead of continuing at the old cursor.
            engine.open(HandoverRequest(playbackUri, 50_000L, -1L, FakePayload(bytes, tracker)))
            assertArrayEquals(bytes.copyOfRange(50_000, 51_000), engine.readExact(1_000))
            assertEquals(listOf(0L, 50_000L), tracker.upstreamOpenPositions)
            assertEquals(1, tracker.upstreamClosed)

            // The copy completes mid-stream. Seeking now hands over to the
            // local file at the requested offset and closes the old stream.
            val file = SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url),
                fetcher = ImmediateFetcher(bytes),
                retryDelayMs = 1L,
            )!!
            val opened = engine.open(HandoverRequest(playbackUri, 120_000L, -1L, FakePayload(bytes, tracker)))
            assertEquals((bytes.size - 120_000).toLong(), opened)
            assertTrue(engine.readingFromBuffer)
            assertEquals(2, tracker.upstreamClosed)
            assertArrayEquals(bytes.copyOfRange(120_000, bytes.size), engine.readToEnd())

            // Seeking again, backwards and bounded, is served by the local
            // random-access view without opening the network.
            val backwards = engine.open(
                HandoverRequest(playbackUri, 4_096L, 5_000L, FakePayload(bytes, tracker)),
            )
            assertEquals(5_000L, backwards)
            assertArrayEquals(bytes.copyOfRange(4_096, 9_096), engine.readToEnd())
            assertEquals(listOf(120_000L, 4_096L), tracker.localOpenPositions)
            assertEquals(1, tracker.localClosed)
        } finally {
            engine.close()
        }
        assertEquals(2, tracker.upstreamCreated)
        assertEquals(2, tracker.upstreamClosed)
        assertEquals(2, tracker.localClosed)
        SmartTrackBuffer.forget(mediaId)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a reader pinned to a filling part follows it through the verified rename`() = runBlocking {
        val bytes = makePayload(200_000)
        val prefix = 60_000
        val mediaId = "seek-rename"
        val playbackUri = "bitchord://watch?v=$mediaId"
        val url = "https://seek.example/rename?clen=${bytes.size}"
        SmartTrackBuffer.recordResolvedStream(playbackUri, url, emptyMap())
        val fetcher = TwoPhaseFetcher(bytes, prefix)
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                mediaId = mediaId,
                playbackUri = playbackUri,
                stream = SmartTrackBuffer.Stream(url),
                fetcher = fetcher,
                retryDelayMs = 1L,
            )
        }
        fetcher.started.await()

        val view = SmartTrackBuffer.acquirePlaybackBuffer(playbackUri)
        assertNotNull(view)
        try {
            assertFalse(view!!.complete)
            assertEquals(prefix.toLong(), view.availablePrefix)
            val before = ByteArray(100)
            assertEquals(100, view.readAt(1_000L, before, 0, before.size))
            assertArrayEquals(bytes.copyOfRange(1_000, 1_100), before)

            fetcher.gate.complete(Unit)
            job.join()

            val file = SmartTrackBuffer.copyForPlayback(playbackUri)?.file
            assertNotNull("the copy must commit under its verified final name", file)
            assertTrue(view.complete)
            assertEquals(bytes.size.toLong(), view.totalBytes)
            val after = ByteArray(500)
            assertEquals(500, view.readAt(150_000L, after, 0, after.size))
            assertArrayEquals(bytes.copyOfRange(150_000, 150_500), after)
        } finally {
            view!!.close()
        }
        SmartTrackBuffer.forget(mediaId)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    private suspend fun awaitAvailableFrom(playbackUri: String, offset: Long) {
        withTimeout(5_000) {
            while (true) {
                val view = SmartTrackBuffer.acquirePlaybackBuffer(playbackUri)
                val ready = view != null && view.availableFrom(offset) > 0
                view?.close()
                if (ready) return@withTimeout
                delay(5)
            }
        }
    }

    private fun engine(
        tracker: Tracker,
        checkBytesFor: (String) -> Long = { HandoverEngine.HANDOVER_CHECK_EVERY_BYTES },
        rangeRequestBytesFor: (String, Long) -> Long = { _, requested -> requested },
    ): HandoverEngine<FakePayload> =
        HandoverEngine(
            createUpstream = { payload ->
                tracker.upstreamCreated++
                NetworkChannel(payload, tracker)
            },
            acquirePlayback = { uri ->
                tracker.localCreated++
                if (tracker.failLocalOpen) {
                    null
                } else {
                    SmartTrackBuffer.acquirePlaybackBuffer(uri)
                }
            },
            onLocalOpen = { _, position, length ->
                if (tracker.upstreamBytesAtFirstLocal < 0) {
                    tracker.upstreamBytesAtFirstLocal = tracker.upstreamBytes
                }
                tracker.localOpened++
                tracker.localOpenPositions += position
                tracker.localOpenLengths += length
            },
            onLocalRead = { _, count ->
                tracker.localBytes += count
            },
            onLocalClose = {
                tracker.localClosed++
            },
            checkBytesFor = checkBytesFor,
            rangeRequestBytesFor = rangeRequestBytesFor,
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

    private data class Seek(val offset: Long, val length: Long, val expected: Int)

    private data class FakePayload(val bytes: ByteArray, val tracker: Tracker)

    private class Tracker {
        var networkAvailable = true
        var failLocalOpen = false
        var upstreamCreated = 0
        var upstreamOpened = 0
        var upstreamClosed = 0
        var upstreamBytes = 0L
        var upstreamBytesAtFirstLocal = -1L
        val upstreamOpenPositions = mutableListOf<Long>()
        var localCreated = 0
        var localOpened = 0
        var localClosed = 0
        var localBytes = 0L
        val localOpenPositions = mutableListOf<Long>()
        val localOpenLengths = mutableListOf<Long>()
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
            tracker.upstreamOpenPositions += position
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
            tracker.upstreamBytes += want
            return want
        }

        override fun close() {
            if (!closed) {
                closed = true
                tracker.upstreamClosed++
            }
        }
    }

    private class PausedPrefixFetcher(
        private val bytes: ByteArray,
        private val prefix: Int,
    ) : SmartBufferFetcher(OkHttpClient()) {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val rangeStarted = CompletableDeferred<Pair<Long, Long>>()
        val rangeAllow = CompletableDeferred<Unit>()

        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            destination.writeBytes(bytes.copyOfRange(0, prefix))
            onProgress(prefix.toLong(), bytes.size.toLong())
            started.complete(Unit)
            gate.await()
            return bytes.size.toLong()
        }

        override suspend fun fetchRange(
            url: String,
            headers: Map<String, String>,
            start: Long,
            length: Long,
            expectedTotal: Long?,
            onRefusal: (Int) -> Unit,
        ): SmartBufferFetcher.RangeResult {
            rangeStarted.complete(start to length)
            rangeAllow.await()
            val end = minOf(start + length, bytes.size.toLong()).toInt()
            return SmartBufferFetcher.RangeResult(
                start = start,
                bytes = bytes.copyOfRange(start.toInt(), end),
                total = bytes.size.toLong(),
            )
        }
    }

    private class TwoPhaseFetcher(
        private val bytes: ByteArray,
        private val prefix: Int,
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
            destination.writeBytes(bytes.copyOfRange(0, prefix))
            onProgress(prefix.toLong(), bytes.size.toLong())
            started.complete(Unit)
            gate.await()
            java.io.FileOutputStream(destination, true).use { sink ->
                sink.write(bytes, prefix, bytes.size - prefix)
            }
            onProgress(bytes.size.toLong(), bytes.size.toLong())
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
}
