package com.music.bitchord.data.listenbrainz

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListenBrainzPlaylistClientTest {

    private lateinit var server: MockWebServer

    @BeforeTest
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun stop() = server.shutdown()

    private fun client(retryDelay: suspend (Long) -> Unit = {}): ListenBrainzPlaylistClient =
        ListenBrainzPlaylistClient(
            client = OkHttpClient(),
            apiBase = server.url("/").toString().trimEnd('/'),
            userAgent = "BitChordTest/1.0",
            retryDelay = retryDelay,
        )

    @Test
    fun validatesTokenWithAuthAndUserAgent() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":200,"user_name":"rob"}"""))
        assertEquals("rob", client().validateToken("tok").getOrThrow())

        val request = server.takeRequest()
        assertEquals("/1/validate-token", request.path)
        assertEquals("Token tok", request.getHeader("Authorization"))
        assertEquals("BitChordTest/1.0", request.getHeader("User-Agent"))
    }

    @Test
    fun encodesUserNameAndOmitsAuthWhenNoToken() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"playlist_count":0,"count":0,"offset":0,"playlists":[]}"""),
        )
        client().playlists("rob space/ü", null, LbPlaylistKind.USER).getOrThrow()

        val request = server.takeRequest()
        val path = assertNotNull(request.path)
        assertTrue(path.startsWith("/1/user/rob%20space%2F%C3%BC/playlists"), path)
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun honoursRateLimitResetAndRetries() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("X-RateLimit-Reset-In", "1"),
        )
        server.enqueue(
            MockResponse().setBody("""{"playlist_count":0,"count":0,"offset":0,"playlists":[]}"""),
        )
        val waits = mutableListOf<Long>()
        val page = client { waits += it }
            .playlists("rob", "tok", LbPlaylistKind.CREATED_FOR)
            .getOrThrow()

        assertEquals(0, page.total)
        assertEquals(listOf(1L), waits)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun httpErrorsBecomeTypedFailures() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val error = assertFailsWith<LbHttpException> {
            client().playlist("8357d30f-beac-4639-bdf3-b969d3a5c424", null).getOrThrow()
        }
        assertEquals(404, error.code)
    }

    @Test
    fun playlistRequestsFullMetadata() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {"playlist":{
                  "identifier":"https://listenbrainz.org/playlist/8357d30f-beac-4639-bdf3-b969d3a5c424",
                  "title":"Road","creator":"rob",
                  "track":[{"title":"Song","creator":"Artist","duration":1000,
                    "identifier":["https://musicbrainz.org/recording/273c17b3-9e39-4dd4-bea7-ecaad28202e7"]}]
                }}
                """.trimIndent(),
            ),
        )
        val detail = client().playlist("8357d30f-beac-4639-bdf3-b969d3a5c424", "tok").getOrThrow()
        assertEquals(1, detail.tracks.size)
        assertEquals("Song", detail.tracks.single().title)

        val request = server.takeRequest()
        assertEquals(
            "/1/playlist/8357d30f-beac-4639-bdf3-b969d3a5c424?fetch_metadata=true",
            request.path,
        )
        assertEquals("Token tok", request.getHeader("Authorization"))
    }

    @Test
    fun unreadableBodyBecomesParseFailure() = runBlocking {
        server.enqueue(MockResponse().setBody("not json"))
        assertFailsWith<LbParseException> {
            client().playlist("8357d30f-beac-4639-bdf3-b969d3a5c424", null).getOrThrow()
        }
        Unit
    }
}
