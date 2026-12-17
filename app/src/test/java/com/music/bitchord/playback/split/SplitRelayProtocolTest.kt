package com.music.bitchord.playback.split

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitRelayProtocolTest {

    @Test
    fun `token matching ignores case and whitespace and rejects empty or wrong`() {
        assertTrue(SplitRelayProtocol.tokenMatches("AB3K9P", "ab3k9p"))
        assertTrue(SplitRelayProtocol.tokenMatches("AB3K9P", "  AB3K9P "))
        assertFalse(SplitRelayProtocol.tokenMatches("AB3K9P", "AB3K9Q"))
        assertFalse(SplitRelayProtocol.tokenMatches("AB3K9P", ""))
        assertFalse(SplitRelayProtocol.tokenMatches("", ""))
    }

    @Test
    fun `sanitize extension preserves allowed audio types and rejects unsafe names`() {
        assertEquals("mp3", SplitRelayServer.sanitizeExtension("song.MP3"))
        assertEquals("flac", SplitRelayServer.sanitizeExtension("my.track.flac"))
        assertEquals("m4a", SplitRelayServer.sanitizeExtension("audio.m4a"))
        assertEquals("mp3", SplitRelayServer.sanitizeExtension("../../evil.exe"))
        assertEquals("mp3", SplitRelayServer.sanitizeExtension("noext"))
    }

    @Test
    fun `remote payload maps opposite ear side from host side`() {
        val hostLeft = SplitEarbudState(enabled = true, hostSide = EarSide.LEFT)
        val payload1 = hostLeft.toRemotePayload()
        assertEquals("Left", payload1.hostSide)
        assertEquals("Right", payload1.earSide)

        val hostRight = SplitEarbudState(enabled = true, hostSide = EarSide.RIGHT)
        val payload2 = hostRight.toRemotePayload()
        assertEquals("Right", payload2.hostSide)
        assertEquals("Left", payload2.earSide)
    }
}
