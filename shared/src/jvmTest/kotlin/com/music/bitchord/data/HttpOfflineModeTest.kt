package com.music.bitchord.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException

class HttpOfflineModeTest {
    @Test
    fun offlineModeStopsSharedTransportBeforeNetwork() {
        val server = MockWebServer()
        server.enqueue(MockResponse())
        server.start()
        val originalOfflineMode = Http.manualOfflineMode
        try {
            Http.manualOfflineMode = { true }
            assertFailsWith<IOException> {
                Http.transportClient.newCall(
                    Request.Builder().url(server.url("/")).build(),
                ).execute()
            }
            assertEquals(0, server.requestCount)
        } finally {
            Http.manualOfflineMode = originalOfflineMode
            server.shutdown()
        }
    }
}
