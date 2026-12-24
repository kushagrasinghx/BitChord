package com.music.bitchord.playback

import android.net.TestUri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Drives the production [SmartTrackBuffer.DataSourceFactory] the way Media3
 * does: open at absolute byte positions, sequential reads, close and re-open
 * on a seek. The only test doubles are the upstream [DataSource] (a byte
 * array that can go offline) and a test-only [TestUri]; the handover engine,
 * the buffered playback view, the part-file writes and the range fetcher are
 * the real ones.
 */
class SmartBufferDataSourceIntegrationTest {

    private lateinit var directory: File
    private lateinit var link: FakeLink
    private lateinit var payload: ByteArray

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("smart-buffer-ds").toFile()
        SmartTrackBuffer.prepare(directory)
    }

    @After
    fun tearDown() {
        SmartTrackBuffer.release()
        directory.deleteRecursively()
    }

    private fun start(payloadSize: Int) {
        payload = ByteArray(payloadSize) { index ->
            if (index < 4) "fLaC"[index].code.toByte() else (index % 251).toByte()
        }
        link = FakeLink(payload)
    }

    private fun playbackUri(mediaId: String) = "bitchord://watch?v=$mediaId"

    private fun streamUrl() = "https://link.example/audio?clen=${payload.size}"

    private fun dataSource(): DataSource =
        SmartTrackBuffer.DataSourceFactory(link.upstreamFactory).createDataSource()

    private fun open(ds: DataSource, uri: String, position: Long = 0L, length: Long = -1L): Long =
        ds.open(DataSpec(TestUri(uri), position, length))

    private fun readUpTo(ds: DataSource, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (out.size() < limit) {
            val want = minOf(buffer.size, limit - out.size())
            val read = ds.read(buffer, 0, want)
            if (read < 0) break
            if (read == 0) continue
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun readExactly(ds: DataSource, count: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (out.size() < count) {
            val want = minOf(buffer.size, count - out.size())
            val read = ds.read(buffer, 0, want)
            if (read < 0) break
            if (read == 0) continue
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * The copy job's fetcher over the same [FakeLink]: it writes [payload] in
     * small steps, can be paused after a prefix, and fails like the network
     * when the link is offline.
     */
    private inner class LinkFetcher(
        private val step: Int = 16 * 1024,
        private val pauseAfter: Int = Int.MAX_VALUE,
    ) : SmartBufferFetcher(OkHttpClient()) {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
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
            var written = destination.length()
            while (written < payload.size) {
                link.failIfOffline()
                if (written >= pauseAfter && !reached.isCompleted) {
                    reached.complete(Unit)
                    resume.await()
                }
                val (start, count) = link.slice(written, minOf(step.toLong(), payload.size - written.toLong()))
                if (count <= 0) break
                written = link.appendTo(destination, payload.copyOfRange(start, start + count), written)
                onProgress(written, payload.size.toLong())
            }
            return written
        }

        override suspend fun fetchRange(
            url: String,
            headers: Map<String, String>,
            start: Long,
            length: Long,
            expectedTotal: Long?,
            onRefusal: (Int) -> Unit,
        ): SmartBufferFetcher.RangeResult {
            link.failIfOffline()
            rangeStarted.complete(start to length)
            rangeAllow.await()
            val (from, count) = link.slice(start, minOf(length, 64L * 1024))
            return SmartBufferFetcher.RangeResult(from.toLong(), payload.copyOfRange(from, from + count), payload.size.toLong())
        }
    }

    @Test
    fun `a seek inside a partial copy is served from disk without upstream`() = runBlocking {
        start(600_000)
        val uri = playbackUri("seek-partial")
        val fetcher = LinkFetcher(pauseAfter = 200_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("seek-partial", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val ds = dataSource()
        try {
            link.offline.set(true)
            for (position in listOf(0L, 150_000L, 40_000L, 199_000L)) {
                val opened = open(ds, uri, position)
                assertEquals(
                    "a partial copy still knows where the track ends",
                    payload.size - position,
                    opened,
                )
                val bytes = readUpTo(ds, 1_000)
                assertArrayEquals(
                    "bytes at $position",
                    payload.copyOfRange(position.toInt(), position.toInt() + bytes.size),
                    bytes,
                )
            }
        } finally {
            ds.close()
            fetcher.resume.complete(Unit)
            job.cancel()
            job.join()
        }
    }

    @Test
    fun `repeated seeks in both directions read exact bytes from a complete copy`() = runBlocking {
        start(600_000)
        val uri = playbackUri("seek-stress")
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val fetcher = LinkFetcher()
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("seek-stress", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        job.join()
        assertTrue("complete copy is published", SmartTrackBuffer.hasCopy("seek-stress"))

        val ds = dataSource()
        try {
            link.offline.set(true)
            val random = java.util.Random(42L)
            repeat(200) {
                val position = random.nextInt(payload.size).toLong()
                val length = when (random.nextInt(4)) {
                    0 -> -1L
                    1 -> 1L
                    2 -> 4_096L
                    else -> random.nextInt(payload.size - position.toInt()) + 1L
                }
                try {
                    open(ds, uri, position, length)
                } catch (e: IOException) {
                    throw AssertionError("open of seek $position+$length went upstream", e)
                }
                val want = if (length < 0) payload.size - position.toInt() else minOf(length.toInt(), payload.size - position.toInt())
                val read = try {
                    readExactly(ds, want)
                } catch (e: IOException) {
                    throw AssertionError("upstream was needed at seek $position+$length", e)
                }
                assertArrayEquals(
                    "seek $position+$length",
                    payload.copyOfRange(position.toInt(), position.toInt() + read.size),
                    read,
                )
            }
        } finally {
            ds.close()
        }
        assertEquals("a complete copy never needs upstream", 0, link.upstreamOpens.get())
    }

    @Test
    fun `random seeks while a partial copy is filling always read the right bytes`() = runBlocking {
        start(600_000)
        val uri = playbackUri("seek-filling")
        val fetcher = LinkFetcher(pauseAfter = 100_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("seek-filling", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val ds = dataSource()
        try {
            val random = java.util.Random(7L)
            repeat(120) {
                val position = random.nextInt(payload.size).toLong()
                val length = when (random.nextInt(3)) {
                    0 -> -1L
                    1 -> 1L
                    else -> 20_000L
                }
                // A range fetch for the seek target is gated, so most reads
                // come from upstream while the copy stays at its prefix.
                open(ds, uri, position, length)
                val want = if (length < 0) {
                    minOf(16_384, payload.size - position.toInt())
                } else {
                    minOf(length.toInt(), payload.size - position.toInt())
                }
                val read = readExactly(ds, want)
                assertArrayEquals(
                    "seek $position+$length",
                    payload.copyOfRange(position.toInt(), position.toInt() + read.size),
                    read,
                )
            }
        } finally {
            ds.close()
            fetcher.resume.complete(Unit)
            job.cancel()
            job.join()
        }
    }

    @Test
    fun `two readers on one partial copy do not disturb each other`() = runBlocking {
        start(600_000)
        val uri = playbackUri("two-readers")
        val fetcher = LinkFetcher(pauseAfter = 200_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("two-readers", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val a = dataSource()
        val b = dataSource()
        try {
            open(a, uri, 0L)
            open(b, uri, 150_000L)
            assertArrayEquals(payload.copyOfRange(0, 100_000), readExactly(a, 100_000))
            assertArrayEquals(payload.copyOfRange(150_000, 200_000), readExactly(b, 50_000))
            // b seeks backward; a must keep its own cursor.
            open(b, uri, 10_000L)
            assertArrayEquals(payload.copyOfRange(10_000, 15_000), readExactly(b, 5_000))
            assertArrayEquals(payload.copyOfRange(100_000, 150_000), readExactly(a, 50_000))
        } finally {
            a.close()
            b.close()
            fetcher.resume.complete(Unit)
            job.cancel()
            job.join()
        }
    }

    @Test
    fun `a pinned reader keeps reading across the part-to-final rename`() = runBlocking {
        start(300_000)
        val uri = playbackUri("rename")
        val fetcher = LinkFetcher(pauseAfter = 200_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("rename", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val ds = dataSource()
        try {
            open(ds, uri, 0L)
            val first = readExactly(ds, 150_000)
            assertArrayEquals(payload.copyOfRange(0, 150_000), first)

            // The copy finishes and the part is renamed while this reader is
            // pinned to the old path.
            fetcher.resume.complete(Unit)
            withTimeout(10_000) { job.join() }
            assertTrue(SmartTrackBuffer.hasCopy("rename"))

            val rest = readExactly(ds, 150_000)
            assertArrayEquals(payload.copyOfRange(150_000, 300_000), rest)
        } finally {
            ds.close()
            SmartTrackBuffer.forget("rename")
        }
    }

    @Test
    fun `a source substitution never serves the previous rendition's copy`() = runBlocking {
        start(300_000)
        val uri = playbackUri("substitute")
        val firstUrl = streamUrl()
        SmartTrackBuffer.recordResolvedStream(uri, firstUrl, emptyMap())
        val first = LinkFetcher()
        val firstJob = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("substitute", uri, SmartTrackBuffer.Stream(firstUrl), first, retryDelayMs = 1L)
        }
        firstJob.join()
        assertTrue(SmartTrackBuffer.hasCopy("substitute"))

        // The resolver substitutes another source under the same playback URI.
        val secondUrl = "https://other.example/audio?clen=${payload.size}"
        SmartTrackBuffer.recordResolvedStream(uri, secondUrl, emptyMap())
        assertNull(
            "the copy of the old rendition must not be offered to the new stream",
            SmartTrackBuffer.acquirePlaybackBuffer(uri),
        )
        assertFalse(SmartTrackBuffer.hasCopy("substitute"))

        // A restarted copy belongs to the new stream and serves offline reads.
        val second = LinkFetcher()
        val secondJob = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("substitute", uri, SmartTrackBuffer.Stream(secondUrl), second, retryDelayMs = 1L)
        }
        secondJob.join()
        assertTrue(SmartTrackBuffer.hasCopy("substitute"))
        assertEquals(secondUrl, SmartTrackBuffer.copyForPlayback(uri)?.streamUrl)

        link.offline.set(true)
        val ds = dataSource()
        try {
            open(ds, uri, 100_000L)
            assertArrayEquals(payload.copyOfRange(100_000, 120_000), readExactly(ds, 20_000))
        } finally {
            ds.close()
            SmartTrackBuffer.forget("substitute")
        }
    }

    @Test
    fun `a forward seek fetches the range while online and continues at the exact byte`() = runBlocking {
        start(600_000)
        val uri = playbackUri("seek-ahead")
        val fetcher = LinkFetcher(pauseAfter = 100_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download("seek-ahead", uri, SmartTrackBuffer.Stream(streamUrl()), fetcher, retryDelayMs = 1L)
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val ds = dataSource()
        try {
            val target = 350_000L
            open(ds, uri, target)
            val (rangeStart, _) = withTimeout(5_000) { fetcher.rangeStarted.await() }
            assertEquals(target, rangeStart)
            fetcher.rangeAllow.complete(Unit)
            val first = readExactly(ds, 50_000)
            assertArrayEquals(payload.copyOfRange(target.toInt(), target.toInt() + 50_000), first)
        } finally {
            ds.close()
            fetcher.resume.complete(Unit)
            job.cancel()
            job.join()
        }
    }

    @Test
    fun `a disconnect after a prefix keeps the prefix available to a recovering player`() = runBlocking {
        start(600_000)
        val uri = playbackUri("offline")
        val fetcher = LinkFetcher(pauseAfter = 300_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                "offline",
                uri,
                SmartTrackBuffer.Stream(streamUrl()),
                fetcher,
                retryDelayMs = 1L,
                retryWindowMs = 200L,
            )
        }
        withTimeout(5_000) { fetcher.reached.await() }

        val ds = dataSource()
        try {
            // Playback reads through the downloaded prefix and on upstream.
            open(ds, uri)
            val listened = readExactly(ds, 320_000)
            assertArrayEquals(payload.copyOfRange(0, 320_000), listened)

            // The network goes away; the copy's next request fails and its
            // retry window runs out.
            link.offline.set(true)
            fetcher.resume.complete(Unit)
            withTimeout(10_000) { job.join() }

            // The player recovers at the position it has reached. The bytes
            // before the cut are on disk and must still be served from it.
            ds.close()
            open(ds, uri, 100_000L)
            val resumed = readExactly(ds, 50_000)
            assertArrayEquals(payload.copyOfRange(100_000, 150_000), resumed)
            assertEquals("no upstream was opened while offline", 1, link.upstreamOpens.get())
            assertTrue("the copy is not reported whole", SmartTrackBuffer.copyForPlayback(uri) == null)
        } finally {
            ds.close()
            SmartTrackBuffer.forget("offline")
        }
    }

    @Test
    fun `reconnecting resumes the same part file instead of starting over`() = runBlocking {
        start(600_000)
        val uri = playbackUri("reconnect")
        val fetcher = LinkFetcher(pauseAfter = 100_000)
        SmartTrackBuffer.recordResolvedStream(uri, streamUrl(), emptyMap())
        val job = launch(Dispatchers.Default) {
            SmartTrackBuffer.download(
                "reconnect",
                uri,
                SmartTrackBuffer.Stream(streamUrl()),
                fetcher,
                retryDelayMs = 1L,
                retryWindowMs = 10_000L,
            )
        }
        withTimeout(5_000) { fetcher.reached.await() }
        assertEquals(1, directory.listFiles().orEmpty().size)

        // Drop the link and let the copy fail a few times, then bring it back.
        link.offline.set(true)
        fetcher.resume.complete(Unit)
        delay(100)
        link.offline.set(false)
        withTimeout(10_000) { job.join() }

        assertTrue("the resumed copy is whole", SmartTrackBuffer.hasCopy("reconnect"))
        val ready = SmartTrackBuffer.copyForPlayback(uri)!!.file
        assertArrayEquals(payload, ready.readBytes())
        assertEquals(1, directory.listFiles().orEmpty().size)
        SmartTrackBuffer.forget("reconnect")
    }
}
