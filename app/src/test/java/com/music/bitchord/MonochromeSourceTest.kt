package com.music.bitchord

import androidx.media3.common.MimeTypes
import com.music.bitchord.data.Http
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.MonochromeSource
import com.music.bitchord.data.sources.ModuleSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.addon.DetectedFormat
import com.music.bitchord.data.sources.addon.SourceFormats
import com.music.bitchord.data.sources.monochrome.MonochromeClient
import com.music.bitchord.data.sources.monochrome.MonochromeEndpoints
import com.music.bitchord.data.sources.monochrome.MonochromeSession
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class MonochromeSourceTest {

    private lateinit var server: MockWebServer
    private val routes = mutableMapOf<String, (RecordedRequest) -> MockResponse>()
    private val seen = mutableListOf<RecordedRequest>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                val path = request.requestUrl?.encodedPath.orEmpty()
                val handler = routes[path]
                return handler?.invoke(request) ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        DeviceCodecs.forced = true
        AppSettings.dolbyAtmos.value = true
    }

    @After
    fun tearDown() {
        server.shutdown()
        DeviceCodecs.forced = null
        AppSettings.dolbyAtmos.value = true
        Http.LocalManifests.clear()
        MonochromeSession.clear()
        MonochromeEndpoints.resetForTest()
    }

    private fun baseUrl() = server.url("").toString().trimEnd('/')

    private fun jsonResponse(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun source(
        url: String = baseUrl(),
        pickedQuality: String? = null,
    ) = MonochromeSource(
        SourceConfig(
            id = "mono-1",
            kind = SourceKind.MONOCHROME,
            label = "Monochrome",
            baseUrl = url,
            qualityOptions = MonochromeSource.DEFAULT_QUALITY_OPTIONS,
            pickedQuality = pickedQuality,
        ),
    )

    private fun b64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test
    fun `health succeeds when hifi-api search answers with items`() = runBlocking {
        routes["/search/"] = { jsonResponse("""{"version":"2.0","data":{"items":[]}}""") }

        val health = source().health()
        assertTrue("expected Ok, got $health", health is SourceHealth.Ok)
    }

    @Test
    fun `health reports unreachable when endpoint returns HTML challenge`() = runBlocking {
        routes["/search/"] = {
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><body>Just a moment...</body></html>")
        }

        val health = source().health()
        assertTrue("expected Unreachable, got $health", health is SourceHealth.Unreachable)
    }

    @Test
    fun `instances json fails over to healthy mirror`() = runBlocking {
        val secondary = MockWebServer()
        secondary.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.requestUrl?.encodedPath == "/search/") {
                    jsonResponse(
                        """{"version":"2.0","data":{"items":[{"id":123,"title":"Let Down","duration":299,"audioQuality":"LOSSLESS","artists":[{"name":"Radiohead"}]}]}}""",
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        secondary.start()
        try {
            val secondaryUrl = secondary.url("").toString().trimEnd('/')
            routes["/instances.json"] = {
                jsonResponse(
                    """{"apis":[{"url":"${baseUrl()}/broken"},{"url":"$secondaryUrl"}]}""",
                )
            }
            routes["/broken/search/"] = { MockResponse().setResponseCode(503) }

            val s = source(url = "${baseUrl()}/instances.json")
            val health = s.health()
            assertTrue("expected Ok after failover, got $health", health is SourceHealth.Ok)

            val songs = s.search("let down", limit = 5, waitForAll = false, request = null, target = null)
            assertEquals(1, songs.size)
            assertEquals("Let Down", songs.first().title)
            assertEquals("Radiohead", songs.first().artist)
        } finally {
            secondary.shutdown()
        }
    }

    @Test
    fun `search maps hifi-api metadata, tidal cover uuid, and quality flags`() = runBlocking {
        routes["/search/"] = {
            jsonResponse(
                """
                {
                  "version": "2.0",
                  "data": {
                    "items": [
                      {
                        "id": 58990515,
                        "title": "Let Down",
                        "duration": 299,
                        "audioQuality": "HI_RES_LOSSLESS",
                        "audioModes": ["STEREO"],
                        "allowStreaming": true,
                        "streamReady": true,
                        "artists": [{"name": "Radiohead"}],
                        "album": {"title": "OK Computer", "cover": "e77e4cc0-6cd0-4522-807d-88aeac488065"}
                      },
                      {
                        "id": 999,
                        "title": "Blocked Track",
                        "duration": 200,
                        "allowStreaming": false,
                        "artists": [{"name": "Nobody"}]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        }

        val songs = source().search("let down", limit = 10, waitForAll = false, request = null, target = null)
        assertEquals(1, songs.size)
        val song = songs.first()
        assertEquals(SourceRegistry.trackKey("mono-1", "58990515"), song.videoId)
        assertEquals("Let Down", song.title)
        assertEquals("Radiohead", song.artist)
        assertEquals("OK Computer", song.albumName)
        assertEquals("4:59", song.durationText)
        assertEquals(
            "https://resources.tidal.com/images/e77e4cc0/6cd0/4522/807d/88aeac488065/1280x1280.jpg",
            song.thumbnailUrl,
        )
        assertEquals(ModuleSource.LOSSLESS, song.sourceQuality)
        assertTrue(song.sourceHiRes)
    }

    @Test
    fun `stream decodes BTS lossless flac manifest`() = runBlocking {
        val btsJson = """{"mimeType":"audio/flac","codecs":"flac","encryptionType":"NONE","urls":["https://cdn.example.com/track.flac"]}"""
        routes["/track/"] = { req ->
            assertEquals("48717877", req.requestUrl?.queryParameter("id"))
            assertEquals(MonochromeClient.QUALITY_HI_RES, req.requestUrl?.queryParameter("quality"))
            jsonResponse(
                """
                {
                  "version": "2.0",
                  "data": {
                    "trackId": 48717877,
                    "audioMode": "STEREO",
                    "audioQuality": "LOSSLESS",
                    "manifestMimeType": "application/vnd.tidal.bts",
                    "manifest": "${b64(btsJson)}",
                    "bitDepth": 16,
                    "sampleRate": 44100
                  }
                }
                """.trimIndent(),
            )
        }

        val stream = source().stream("48717877", StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("https://cdn.example.com/track.flac", stream!!.url)
        assertEquals("flac", stream.format.codec)
        assertEquals(16, stream.format.bitDepth)
        assertEquals(44100, stream.format.sampleRateHz)
        assertNull(StreamContainer.manifestMimeOf(stream.url))
    }

    @Test
    fun `stream decodes hi-res DASH MPD manifest and serves it over Http client`() = runBlocking {
        val mpdXml = """<?xml version="1.0" encoding="UTF-8"?><MPD><Period><AdaptationSet><Representation codecs="flac" bandwidth="4500000"><SegmentTemplate initialization="https://cdn.example.com/init.mp4" media="https://cdn.example.com/seg-${'$'}Number${'$'}.m4s" startNumber="1"><SegmentTimeline><S d="1000" r="1"/></SegmentTimeline></SegmentTemplate></Representation></AdaptationSet></Period></MPD>"""
        routes["/track/"] = {
            jsonResponse(
                """
                {
                  "version": "2.0",
                  "data": {
                    "trackId": 777,
                    "audioMode": "STEREO",
                    "audioQuality": "HI_RES_LOSSLESS",
                    "manifestMimeType": "application/dash+xml",
                    "manifest": "${b64(mpdXml)}",
                    "bitDepth": 24,
                    "sampleRate": 96000
                  }
                }
                """.trimIndent(),
            )
        }

        val stream = source().stream("777", StreamRequest.Lossless)
        assertNotNull(stream)
        assertTrue(stream!!.url.startsWith("https://${Http.LocalManifests.HOST}/monochrome/"))
        assertTrue(stream.url.endsWith(".mpd"))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamContainer.manifestMimeOf(stream.url))
        assertEquals("flac", stream.format.codec)
        assertEquals(24, stream.format.bitDepth)
        assertEquals(96000, stream.format.sampleRateHz)

        val fetched = Http.client.newCall(Request.Builder().url(stream.url).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("Content-Type").orEmpty().contains("application/dash+xml"))
            resp.body?.string().orEmpty()
        }
        assertEquals(mpdXml, fetched)
    }

    @Test
    fun `stream refuses encrypted BTS or DASH manifest`() = runBlocking {
        val encryptedBts = """{"mimeType":"audio/flac","codecs":"flac","encryptionType":"WIDEVINE","urls":["https://cdn.example.com/enc.flac"]}"""
        routes["/track/"] = {
            jsonResponse(
                """{"version":"2.0","data":{"manifestMimeType":"application/vnd.tidal.bts","manifest":"${b64(encryptedBts)}"}}""",
            )
        }
        assertNull(source().stream("1", StreamRequest.Lossless))

        val encryptedMpd = """<MPD><Period><AdaptationSet><ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011"/></AdaptationSet></Period></MPD>"""
        routes["/track/"] = {
            jsonResponse(
                """{"version":"2.0","data":{"manifestMimeType":"application/dash+xml","manifest":"${b64(encryptedMpd)}"}}""",
            )
        }
        assertNull(source().stream("2", StreamRequest.Lossless))
    }

    @Test
    fun `stream uses pickedQuality and maps Best to HIGH`() = runBlocking {
        val btsJson = """{"mimeType":"audio/flac","codecs":"flac","encryptionType":"NONE","urls":["https://cdn.example.com/16bit.flac"]}"""
        routes["/track/"] = {
            jsonResponse(
                """{"version":"2.0","data":{"audioQuality":"LOSSLESS","manifestMimeType":"application/vnd.tidal.bts","manifest":"${b64(btsJson)}"}}""",
            )
        }

        val s = source(pickedQuality = MonochromeClient.QUALITY_LOSSLESS)
        s.stream("10", StreamRequest.Lossless)
        s.stream("10", StreamRequest.Best)

        val qualities = synchronized(seen) { seen.mapNotNull { it.requestUrl?.queryParameter("quality") } }
        assertEquals(listOf(MonochromeClient.QUALITY_LOSSLESS, MonochromeClient.QUALITY_HIGH), qualities)
    }

    @Test
    fun `SourceFormats identify recognises bare hifi-api root without manifest`() = runBlocking {
        routes["/search/"] = {
            jsonResponse("""{"version":"2.0","data":{"items":[{"id":1,"title":"Test"}]}}""")
        }

        val detected = SourceFormats.identify(baseUrl()).getOrThrow()
        assertTrue("expected Monochrome, got $detected", detected is DetectedFormat.Monochrome)
        detected as DetectedFormat.Monochrome
        assertFalse(detected.isInstanceList)
        assertEquals(baseUrl(), detected.baseUrl)
    }

    @Test
    fun `SourceFormats identify maps monochrome st URL to search-api root`() = runBlocking {
        val detected = SourceFormats.identify("https://monochrome.st/").getOrThrow()
        assertTrue("expected Monochrome, got $detected", detected is DetectedFormat.Monochrome)
        detected as DetectedFormat.Monochrome
        assertEquals(MonochromeSession.DEFAULT_API_ROOT, detected.baseUrl)
        assertFalse(detected.isInstanceList)
    }

    @Test
    fun `monochrome st search maps catalog tracks with millisecond durations`() = runBlocking {
        routes["/catalog/search/tracks"] = {
            jsonResponse(
                """
                {
                  "tracks": [
                    {
                      "trackId": "154049687815458816",
                      "title": "Let Down",
                      "artistNames": ["Radiohead"],
                      "artwork": "https://search-api.monochrome.st/default/proxy/mi/cover.jpg",
                      "duration": 299560,
                      "playable": true
                    },
                    {
                      "trackId": "111",
                      "title": "Unplayable",
                      "artistNames": ["Nobody"],
                      "duration": 180000,
                      "playable": false
                    }
                  ]
                }
                """.trimIndent(),
            )
        }

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(
                id = "mono-st",
                kind = SourceKind.MONOCHROME,
                label = "Monochrome",
                baseUrl = baseUrl(),
                qualityOptions = MonochromeSource.MONOCHROME_ST_QUALITY_OPTIONS,
                pickedQuality = MonochromeClient.QUALITY_LOSSLESS,
            ),
            client = client,
        )

        val songs = s.search("let down", limit = 10, waitForAll = false, request = null, target = null)
        assertEquals(1, songs.size)
        val song = songs.first()
        assertEquals(SourceRegistry.trackKey("mono-st", "154049687815458816"), song.videoId)
        assertEquals("Let Down", song.title)
        assertEquals("Radiohead", song.artist)
        assertEquals("5:00", song.durationText)
        assertEquals(ModuleSource.LOSSLESS, song.sourceQuality)
    }

    @Test
    fun `monochrome st session exchange and play attaches s query param and handles 401`() = runBlocking {
        routes["/session"] = {
            jsonResponse("""{"session":"sess-xyz","expires":9999999999}""")
        }
        routes["/play/154049687815458816"] = { req ->
            val sParam = req.requestUrl?.queryParameter("s")
            if (sParam == "sess-xyz") {
                jsonResponse("""{"url":"/default/track/154049687815458816","format":"flac","lossless":true}""")
            } else {
                MockResponse().setResponseCode(401)
            }
        }

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(
                id = "mono-st",
                kind = SourceKind.MONOCHROME,
                label = "Monochrome",
                baseUrl = baseUrl(),
                qualityOptions = MonochromeSource.MONOCHROME_ST_QUALITY_OPTIONS,
                pickedQuality = MonochromeClient.QUALITY_LOSSLESS,
            ),
            client = client,
        )

        // Before verification: 401 flags needsVerification and returns null stream.
        assertNull(s.stream("154049687815458816", StreamRequest.Lossless))
        assertTrue(MonochromeSession.needsVerification.value)

        // After user completes Turnstile and token is exchanged: stream succeeds with ?s=.
        MonochromeSession.exchangeTurnstileToken("turnstile-tok", endpoint = "${baseUrl()}/session").getOrThrow()
        assertTrue(MonochromeSession.verified.value)
        assertFalse(MonochromeSession.needsVerification.value)

        val stream = s.stream("154049687815458816", StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("${baseUrl()}/default/track/154049687815458816?s=sess-xyz", stream!!.url)
        assertEquals("flac", stream.format.codec)
    }

    @Test
    fun `MonochromeEndpoints refreshFromGitHub updates apiRoot and challengeOrigin`() = runBlocking {
        routes["/js/source-picker.js"] = {
            MockResponse().setResponseCode(200).setBody("export const API_ROOT = 'https://api-new.monochrome.example';")
        }
        routes["/js/playback-session.js"] = {
            MockResponse().setResponseCode(200).setBody(
                "const SESSION_ENDPOINT = 'https://api-new.monochrome.example/session';\nconst CHALLENGE_ORIGIN = 'https://web-new.monochrome.example';",
            )
        }
        routes["/INSTANCES.md"] = { MockResponse().setResponseCode(404) }

        val changed = MonochromeEndpoints.refreshFromGitHub(
            force = true,
            sourcePickerUrl = "${baseUrl()}/js/source-picker.js",
            playbackSessionUrl = "${baseUrl()}/js/playback-session.js",
            instancesMdUrl = "${baseUrl()}/INSTANCES.md",
        ).getOrThrow()

        assertTrue(changed)
        assertEquals("https://api-new.monochrome.example", MonochromeEndpoints.apiRoot())
        assertEquals("https://web-new.monochrome.example", MonochromeEndpoints.challengeOrigin())
        assertEquals("https://web-new.monochrome.example/challenge", MonochromeEndpoints.challengeUrl())
        assertEquals("https://api-new.monochrome.example/session", MonochromeEndpoints.sessionEndpoint())
        assertTrue(MonochromeClient.isMonochromeStBase("https://web-new.monochrome.example"))
    }

    @Test
    fun `circuit breaker skips monochrome after consecutive failures until cooldown elapses`() = runBlocking {
        routes["/catalog/search/tracks"] = { MockResponse().setResponseCode(503) }
        routes["/default/search/tracks"] = { MockResponse().setResponseCode(503) }

        var now = 1_000L
        val client = MonochromeClient(baseUrl(), useTracksApi = true, clockMs = { now })
        val s = MonochromeSource(
            SourceConfig(
                id = "mono-st",
                kind = SourceKind.MONOCHROME,
                label = "Monochrome",
                baseUrl = baseUrl(),
            ),
            client = client,
        )

        // A single failed track/search does not blackhole subsequent songs.
        assertTrue(s.search("song 1", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null).isEmpty())
        assertFalse(client.isCoolingDown())
        assertTrue(s.search("song 2", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null).isEmpty())
        assertFalse(client.isCoolingDown())

        // Reaching DEFAULT_COOLDOWN_THRESHOLD consecutive failures opens cooldown.
        assertTrue(s.search("song 3", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null).isEmpty())
        assertTrue(client.isCoolingDown())
        val callsAfterThreshold = synchronized(seen) { seen.size }

        // Next track skips immediately with zero network requests while cooling down.
        assertTrue(s.search("song 4", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null).isEmpty())
        assertNull(s.stream("123", StreamRequest.Lossless))
        assertEquals(callsAfterThreshold, synchronized(seen) { seen.size })

        // Once upstream recovers after cooldown elapses, search works again.
        now += MonochromeClient.COOLDOWN_MS + 1L
        assertFalse(client.isCoolingDown())
        routes["/catalog/search/tracks"] = {
            jsonResponse("""{"tracks":[{"trackId":"42","title":"Recovered","artistNames":["Artist"],"duration":200000,"playable":true}]}""")
        }
        val recovered = s.search("song 5", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null)
        assertEquals(1, recovered.size)
        assertEquals("Recovered", recovered.first().title)
    }

    @Test
    fun `tracks search merges default native IDs ahead of catalog x IDs and topResults`() = runBlocking {
        routes["/catalog/search/tracks"] = {
            jsonResponse(
                """
                {
                  "topResults": [
                    {"entityType":"track","trackId":"x:abc","title":"Kesariya","artistNames":["Arijit Singh"],"duration":268000,"playable":true}
                  ],
                  "tracks": [
                    {"trackId":"x:def","title":"Apna Bana Le","artistNames":["Sachin-Jigar"],"duration":261000,"playable":true}
                  ]
                }
                """.trimIndent(),
            )
        }
        routes["/default/search/tracks"] = {
            jsonResponse(
                """
                {
                  "tracks": [
                    {"trackId":"168077969254801408","title":"Kesariya","artistNames":["Pritam","Arijit Singh"],"duration":268000,"playable":true}
                  ]
                }
                """.trimIndent(),
            )
        }

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(id = "mono-st", kind = SourceKind.MONOCHROME, label = "Monochrome", baseUrl = baseUrl()),
            client = client,
        )
        val songs = s.search("kesariya", limit = 10, waitForAll = false, request = null, target = null)
        assertEquals(3, songs.size)
        assertEquals(SourceRegistry.trackKey("mono-st", "168077969254801408"), songs.first().videoId)
    }

    @Test
    fun `stream falls back to listen endpoint for direct FLAC audio when play misses`() = runBlocking {
        MonochromeSession.save("sess-listen", 9999999999L)
        routes["/play/x:track1"] = { MockResponse().setResponseCode(404) }
        routes["/listen/x:track1"] = { req ->
            assertEquals("sess-listen", req.requestUrl?.queryParameter("s"))
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "audio/flac")
                .setHeader("X-Lossless", "true")
                .setBody("fLaCmockbytes")
        }

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(id = "mono-st", kind = SourceKind.MONOCHROME, label = "Monochrome", baseUrl = baseUrl()),
            client = client,
        )
        val stream = s.stream("x:track1", StreamRequest.Lossless)
        assertNotNull(stream)
        assertEquals("${baseUrl()}/listen/x:track1?q=lossless&s=sess-listen", stream!!.url)
        assertEquals("flac", stream.format.codec)
        assertEquals(true, stream.format.isLossless)
    }

    @Test
    fun `TrackMatcher secondaryArtistQuery and trailing noise strip improve YouTube matches`() {
        val target = TrackMatcher.Target(
            title = "Kesariya Remastered (From \"Brahmastra\") | Visualizer",
            artist = "Pritam, Arijit Singh",
            durationSec = 268,
        )
        assertEquals(listOf("kesariya pritam", "kesariya"), TrackMatcher.queries(target))
        assertEquals("kesariya arijit singh", TrackMatcher.secondaryArtistQuery(target))
    }

    @Test
    fun `unverified session skips playback substitution at zero network cost`() = runBlocking {
        routes["/catalog/search/tracks"] = {
            jsonResponse("""{"tracks":[{"trackId":"42","title":"Song","artistNames":["Artist"],"duration":200000,"playable":true}]}""")
        }
        MonochromeSession.markNeedsVerification()

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(
                id = "mono-st",
                kind = SourceKind.MONOCHROME,
                label = "Monochrome",
                baseUrl = baseUrl(),
            ),
            client = client,
        )

        // Playback substitution search & stream skip immediately (0 HTTP calls).
        assertTrue(s.search("song", limit = 5, waitForAll = false, request = StreamRequest.Lossless, target = null).isEmpty())
        assertNull(s.stream("42", StreamRequest.Lossless))
        assertEquals(0, synchronized(seen) { seen.size })

        // Explicit user search (request == null) still returns catalog results.
        assertEquals(1, s.search("song", limit = 5, waitForAll = false, request = null, target = null).size)
    }

    @Test
    fun `fast default search result is not blocked by stalled catalog endpoint`() = runBlocking {
        routes["/default/search/tracks"] = {
            jsonResponse(
                """{"tracks":[{"trackId":"154014286732070912","title":"Blinding Lights","artistNames":["The Weeknd"],"duration":200040,"playable":true}]}""",
            )
        }
        routes["/catalog/search/tracks"] = {
            jsonResponse("""{"tracks":[{"trackId":"x:slow","title":"Blinding Lights","artistNames":["The Weeknd"],"duration":200040,"playable":true}]}""")
                .setHeadersDelay(3_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

        val client = MonochromeClient(baseUrl(), useTracksApi = true)
        val s = MonochromeSource(
            SourceConfig(id = "mono-st", kind = SourceKind.MONOCHROME, label = "Monochrome", baseUrl = baseUrl()),
            client = client,
        )
        val started = System.currentTimeMillis()
        val songs = s.search("blinding lights the weeknd", limit = 10, waitForAll = false, request = null, target = null)
        val elapsedMs = System.currentTimeMillis() - started

        assertEquals(1, songs.size)
        assertEquals(SourceRegistry.trackKey("mono-st", "154014286732070912"), songs.first().videoId)
        assertTrue("expected fast return despite slow catalog, took ${elapsedMs}ms", elapsedMs < 3_000L)
    }
}
