package com.music.bitchord.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpServerTest {

    private class FakeHost : McpPlaybackHost {
        var lastAction: String? = null
        var lastVolume: Int? = null

        override fun getNowPlaying() = NowPlayingSnapshot(
            id = "vid123",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            positionMs = 45_000,
            durationMs = 243_000,
            isPlaying = true,
        )

        override fun getQueue() = listOf(
            QueueTrackSnapshot("vid123", "Midnight City", "M83", 243_000),
            QueueTrackSnapshot("vid456", "Intro", "The xx", 127_000),
        )

        override fun playbackControl(action: String, positionMs: Long?): Boolean {
            lastAction = action
            return true
        }

        override fun setVolume(levelPercent: Int): Boolean {
            lastVolume = levelPercent
            return true
        }

        override fun searchTracks(query: String) = listOf(
            QueueTrackSnapshot("vid789", "Search Hit: $query", "Artist", 200_000),
        )
    }

    @Test
    fun `initialize and tools_list return valid MCP responses`() {
        val server = HemuMcpServer(FakeHost())
        val init = Json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"initialize"}"""),
        ).jsonObject
        assertEquals("hemu-android", init["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val tools = Json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""),
        ).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertTrue(tools.size >= 5)
    }

    @Test
    fun `tools_call dispatches playback_control and get_now_playing`() {
        val host = FakeHost()
        val server = HemuMcpServer(host)

        val ctrl = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"playback_control","arguments":{"action":"next"}}}""",
        )
        assertEquals("next", host.lastAction)
        assertTrue(ctrl.contains("next"))

        val np = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_now_playing"}}""",
        )
        assertTrue(np.contains("Midnight City"))
    }
}
