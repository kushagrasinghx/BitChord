package com.music.bitchord.playback

import android.net.TestUri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reproduces Media3's reused-DataSource lifecycle for a DASH track: the same
 * DataSource instance opens the initialization segment, is closed, then opens
 * media segments. The persistent segment scope and manifest-driven prefetch
 * must keep running across these closes and then serve every segment locally
 * with the network disabled.
 */
class SmartTrackBufferSegmentLifecycleTest {

    private lateinit var server: MockWebServer
    private lateinit var directory: File
    private lateinit var upstream: FakeUpstream
    private lateinit var manifest: String

    private val mediaId = "dash-lifecycle"
    private val renditionKey = "bitchord://watch?v=dash-lifecycle&q=flac"
    private val segments = linkedMapOf<String, ByteArray>()
    private val mediaRequests = CountDownLatch(1)

    private val flacInitPath = "/flac/0.mp4"
    private val flacMediaPaths = listOf("/flac/1.mp4", "/flac/2.mp4", "/flac/3.mp4")
    private val heaacInitPath = "/heaac/0.mp4"
    private val heaacMediaPaths = listOf("/heaac/1.mp4", "/heaac/2.mp4", "/heaac/3.mp4")

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        directory = Files.createTempDirectory("smart-buffer-segments").toFile()
        SmartTrackBuffer.prepare(directory)

        segments[flacInitPath] = ByteArray(619) { index -> (index % 251).toByte() }
        flacMediaPaths.forEachIndexed { index, path ->
            segments[path] = ByteArray(4_000 + index * 137) { at -> ((at + index * 17) % 251).toByte() }
        }
        segments[heaacInitPath] = ByteArray(400) { index -> (255 - index % 251).toByte() }
        heaacMediaPaths.forEachIndexed { index, path ->
            segments[path] = ByteArray(1_000 + index) { at -> ((at + 90 + index) % 251).toByte() }
        }
        manifest = manifestXml()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: request.path.orEmpty().substringBefore('?')
                if (path == "/manifest.mpd") {
                    return MockResponse().setResponseCode(200)
                        .setBody(manifest)
                }
                val bytes = segments[path] ?: return MockResponse().setResponseCode(404)
                if (flacMediaPaths.any { path == it }) mediaRequests.countDown()
                val range = request.getHeader("Range")
                if (range == null) {
                    return MockResponse().setResponseCode(200)
                        .setHeader("Content-Length", bytes.size.toString())
                        .setBody(Buffer().write(bytes))
                }
                val start = range.removePrefix("bytes=").substringBefore('-').toLong()
                if (start >= bytes.size) {
                    return MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${bytes.size}")
                }
                val count = bytes.size - start.toInt()
                val response = MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                    .setHeader("Content-Length", count.toString())
                    .setBody(Buffer().write(bytes, start.toInt(), count))
                // Keep the media prefetch in flight across DataSource.close().
                if (flacMediaPaths.any { path == it }) {
                    response.setBodyDelay(300, TimeUnit.MILLISECONDS)
                }
                return response
            }
        }

        val payloads = HashMap<String, ByteArray>()
        segments.forEach { (path, bytes) -> payloads[segmentUrl(path)] = bytes }
        upstream = FakeUpstream(payloads)
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        SmartTrackBuffer.release()
        directory.deleteRecursively()
    }

    @Test
    fun `segments survive DataSource close and serve locally offline including seeks`() = runBlocking {
        val manifestUrl = server.url("/manifest.mpd").toString()
        SmartTrackBuffer.markManifestTracked(
            mediaId = mediaId,
            renditionKey = renditionKey,
            manifest = SmartTrackBuffer.Stream(manifestUrl),
        )
        val factory = SmartTrackBuffer.DataSourceFactory(
            upstream = upstream.factory,
            mediaIdProvider = { mediaId },
            renditionKeyProvider = { renditionKey },
        )
        val dataSource = factory.createDataSource()

        val initUrl = segmentUrl(flacInitPath)
        val mediaUrls = flacMediaPaths.map(::segmentUrl)
        val allUrls = listOf(initUrl) + mediaUrls
        val openInit = openAt(dataSource, initUrl)
        val initBytes = readFully(dataSource, initUrl, openInit.toInt())
        dataSource.close()
        assertArrayEquals(segments[flacInitPath], initBytes)

        // Wait until prefetch for a media segment is in flight, then close the
        // reused DataSource while the persistent scope still owns those jobs.
        assertTrue("media prefetch did not start", mediaRequests.await(8, TimeUnit.SECONDS))
        dataSource.close()
        awaitCompleteSegments(allUrls)

        val initIdentity = SmartTrackBuffer.segmentIdentityFor(initUrl)
        assertNotNull(initIdentity)
        assertEquals(SmartTrackBuffer.SegmentKind.INITIALIZATION, initIdentity!!.kind)
        assertEquals(0, initIdentity.ordinal)
        assertEquals("flac", initIdentity.codec)
        assertEquals(mediaId, initIdentity.mediaId)
        assertEquals(renditionKey, initIdentity.renditionKey)
        assertEquals(manifestUrl, initIdentity.manifestUrl)

        mediaUrls.forEachIndexed { index, url ->
            val identity = SmartTrackBuffer.segmentIdentityFor(url)
            assertNotNull("missing identity for $url", identity)
            assertEquals(SmartTrackBuffer.SegmentKind.MEDIA, identity!!.kind)
            assertEquals(index + 1, identity.ordinal)
            assertEquals(if (index < 2) 1.0 else 0.5, identity.durationSec!!, 1e-9)
            assertEquals("flac", identity.codec)
            assertEquals(renditionKey, identity.renditionKey)
        }
        // Only the active representation is prefetched.
        assertNull(SmartTrackBuffer.segmentIdentityFor(segmentUrl(heaacInitPath)))
        heaacMediaPaths.forEach { path ->
            assertNull(SmartTrackBuffer.segmentIdentityFor(segmentUrl(path)))
        }
        // Once the plan is known, a URL it does not list (another track's
        // read-ahead through the same factory) is not filed under this track.
        assertTrue(SmartTrackBuffer.shouldCacheSegment(mediaId, renditionKey, mediaUrls.first()))
        assertFalse(
            SmartTrackBuffer.shouldCacheSegment(mediaId, renditionKey, "https://elsewhere.example/next/1.mp4"),
        )
        assertFalse(
            SmartTrackBuffer.shouldCacheSegment(mediaId, renditionKey, segmentUrl(heaacMediaPaths.first())),
        )

        // Network is now completely unavailable: neither the segment fetcher
        // nor the upstream DataSource can reach anything.
        runCatching { server.shutdown() }
        upstream.offline = true
        val upstreamOpensBeforeOffline = upstream.opens.get()

        // The same reused DataSource reads every completed segment locally.
        allUrls.forEachIndexed { index, url ->
            val expected = if (index == 0) segments[flacInitPath] else segments[flacMediaPaths[index - 1]]
            val declared = openAt(dataSource, url)
            val bytes = readFully(dataSource, url, declared.toInt())
            dataSource.close()
            assertArrayEquals("local bytes for $url", expected, bytes)
        }

        // Seeking into a segment is served from local storage as well.
        val seekUrl = mediaUrls[1]
        val seekPosition = 1_234L
        val seekLength = 500L
        val slice = ByteArray(seekLength.toInt())
        val opened = dataSource.open(
            DataSpec(TestUri(seekUrl), seekPosition, seekLength),
        )
        assertTrue(opened >= 0)
        var filled = 0
        while (filled < slice.size) {
            val read = dataSource.read(slice, filled, slice.size - filled)
            if (read < 0) break
            if (read > 0) filled += read
        }
        dataSource.close()
        assertEquals(slice.size, filled)
        assertArrayEquals(
            segments[flacMediaPaths[1]]!!.copyOfRange(seekPosition.toInt(), (seekPosition + seekLength).toInt()),
            slice,
        )

        // Local opens and reads never touched upstream while offline.
        assertEquals(upstreamOpensBeforeOffline, upstream.opens.get())
    }

    @Test
    fun `changing rendition discards old local segments and prefetches the new one`() = runBlocking {
        val manifestUrl = server.url("/manifest.mpd").toString()
        SmartTrackBuffer.markManifestTracked(
            mediaId = mediaId,
            renditionKey = renditionKey,
            manifest = SmartTrackBuffer.Stream(manifestUrl),
        )
        val factory = SmartTrackBuffer.DataSourceFactory(
            upstream = upstream.factory,
            mediaIdProvider = { mediaId },
            renditionKeyProvider = { renditionKey },
        )
        val dataSource = factory.createDataSource()
        val flacAll = listOf(segmentUrl(flacInitPath)) + flacMediaPaths.map(::segmentUrl)
        val initLength = openAt(dataSource, flacAll.first())
        assertArrayEquals(segments[flacInitPath], readFully(dataSource, flacAll.first(), initLength.toInt()))
        dataSource.close()
        awaitCompleteSegments(flacAll)

        val newRenditionKey = "bitchord://watch?v=dash-lifecycle&q=low"
        SmartTrackBuffer.markManifestTracked(
            mediaId = mediaId,
            renditionKey = newRenditionKey,
            manifest = SmartTrackBuffer.Stream(manifestUrl),
        )
        // Old rendition copies and identities are gone, never reused.
        flacAll.forEach { url ->
            assertNull(SmartTrackBuffer.acquirePlaybackBuffer(url))
            assertNull(SmartTrackBuffer.segmentIdentityFor(url))
        }

        val newFactory = SmartTrackBuffer.DataSourceFactory(
            upstream = upstream.factory,
            mediaIdProvider = { mediaId },
            renditionKeyProvider = { newRenditionKey },
        )
        val newSource = newFactory.createDataSource()
        val heaacUrls = listOf(segmentUrl(heaacInitPath)) + heaacMediaPaths.map(::segmentUrl)
        val newInitLength = openAt(newSource, heaacUrls.first())
        assertArrayEquals(
            segments[heaacInitPath],
            readFully(newSource, heaacUrls.first(), newInitLength.toInt()),
        )
        newSource.close()
        awaitCompleteSegments(heaacUrls)
        heaacUrls.forEach { url ->
            assertEquals(newRenditionKey, SmartTrackBuffer.segmentIdentityFor(url)?.renditionKey)
        }
        flacAll.forEach { url ->
            assertNull(SmartTrackBuffer.acquirePlaybackBuffer(url))
        }
    }

    private suspend fun awaitCompleteSegments(urls: List<String>) {
        try {
            withTimeout(15_000) {
                while (true) {
                    val pending = urls.filter { url ->
                        val view = SmartTrackBuffer.acquirePlaybackBuffer(url)
                        val complete = view?.complete == true
                        view?.close()
                        !complete
                    }
                    if (pending.isEmpty()) return@withTimeout
                    delay(25)
                }
            }
        } catch (e: Throwable) {
            val missing = urls.filter { url ->
                val view = SmartTrackBuffer.acquirePlaybackBuffer(url)
                val ok = view?.complete == true
                view?.close()
                !ok
            }
            throw AssertionError("segments never completed: $missing", e)
        }
    }

    private fun openAt(dataSource: DataSource, url: String, position: Long = 0L): Long =
        dataSource.open(DataSpec(TestUri(url), position, -1L))

    private fun readFully(dataSource: DataSource, url: String, expectedLength: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(2_048)
        while (out.size() < expectedLength) {
            val want = minOf(buffer.size, expectedLength - out.size())
            val read = dataSource.read(buffer, 0, want)
            if (read < 0) break
            if (read > 0) out.write(buffer, 0, read)
        }
        assertEquals("length read for $url", expectedLength, out.size())
        return out.toByteArray()
    }

    private fun segmentUrl(path: String): String =
        server.url("$path?token=a&sig=b").toString()

    private fun manifestXml(): String {
        fun xml(url: String) = url.replace("&", "&amp;")
        fun representation(id: String, codecs: String, bandwidth: Int, path: String): String {
            val init = xml(segmentUrl("$path/0.mp4"))
            val mediaBase = server.url("$path/").toString()
            val media = xml("$mediaBase${'$'}Number${'$'}.mp4?token=a&sig=b")
            return """
                <Representation id="$id" codecs="$codecs" bandwidth="$bandwidth" audioSamplingRate="44100">
                  <SegmentTemplate timescale="1000" initialization="$init" media="$media" startNumber="1">
                    <SegmentTimeline><S d="1000" r="1"/><S d="500"/></SegmentTimeline>
                  </SegmentTemplate>
                </Representation>
            """.trimIndent()
        }
        return """<?xml version='1.0' encoding='UTF-8'?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2.5S">
              <Period id="0">
                <AdaptationSet id="0" contentType="audio" mimeType="audio/mp4">
                  ${representation("HEAACV1", "mp4a.40.5", 97002, "/heaac")}
                  ${representation("FLAC,44100,16", "flac", 900005, "/flac")}
                </AdaptationSet>
              </Period>
            </MPD>"""
    }

    private class FakeUpstream(private val payloads: Map<String, ByteArray>) {
        val opens = AtomicInteger()
        @Volatile var offline = false

        val factory = DataSource.Factory { Source() }

        private inner class Source : DataSource {
            private var uri: TestUri? = null
            private var bytes: ByteArray? = null
            private var position = 0

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                if (offline) throw IOException("network unavailable")
                val url = dataSpec.uri.toString()
                val payload = payloads[url] ?: throw IOException("HTTP 404 for $url")
                val start = dataSpec.position.toInt().coerceIn(0, payload.size)
                val end = if (dataSpec.length < 0) {
                    payload.size
                } else {
                    minOf(payload.size, start + dataSpec.length.toInt())
                }
                bytes = payload.copyOfRange(start, end)
                position = 0
                uri = dataSpec.uri as TestUri
                opens.incrementAndGet()
                return bytes!!.size.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (offline) throw IOException("network unavailable")
                val data = bytes ?: throw IOException("not open")
                if (position >= data.size) return -1
                val count = minOf(length, data.size - position)
                System.arraycopy(data, position, buffer, offset, count)
                position += count
                return count
            }

            override fun getUri(): TestUri? = uri

            override fun close() {
                bytes = null
            }
        }
    }
}
