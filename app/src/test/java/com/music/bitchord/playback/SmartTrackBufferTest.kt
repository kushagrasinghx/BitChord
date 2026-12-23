package com.music.bitchord.playback

import com.music.bitchord.data.sources.SourceStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
