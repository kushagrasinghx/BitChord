package com.my.kizzy.gateway

import com.my.kizzy.gateway.entities.presence.Activity
import com.my.kizzy.gateway.entities.presence.Presence
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A push that is waiting for a session and the replay that `READY` triggers
 * wake together. Discord rate-limits presence updates, so the two must
 * publish the presence once between them, not once each.
 */
class DiscordGatewayPresenceOnceTest {

    private lateinit var server: MockWebServer
    private val presences = AtomicInteger()

    @BeforeTest
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun stop() = server.shutdown()

    private fun gateway() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            when {
                text.contains("\"op\":1,") -> webSocket.send("""{"op":11}""")
                text.contains("\"op\":2,") -> webSocket.send(
                    """{"op":0,"t":"READY","s":1,"d":{"session_id":"s","resume_gateway_url":"ws://${server.hostName}:${server.port}"}}""",
                )
                text.contains("\"op\":3,") -> presences.incrementAndGet()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }
    }

    @Test
    fun aPresenceWaitingForASessionIsPublishedOnce(): Unit = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(gateway()))
        val socket = DiscordWebSocket(
            token = "token",
            gatewayUrl = server.url("/?v=9&encoding=json").toString().replace("http", "ws"),
        )
        try {
            val presence = Presence(activities = listOf(Activity(name = "BitChord", details = "Song")))
            withTimeout(15_000) { socket.sendActivity(presence) }
            // Room for a second frame to arrive, if one was sent.
            Thread.sleep(1_500)
            assertEquals(1, presences.get())
        } finally {
            socket.close()
        }
    }
}
