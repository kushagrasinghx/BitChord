package com.music.bitchord.playback.connect

import androidx.media3.common.Player
import com.music.bitchord.data.connect.ConnectProtocol
import com.music.bitchord.data.connect.ConnectTrack
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.connect.DesktopConnectPlayback.Companion.isLocalOnlySong
import com.music.bitchord.playback.connect.DesktopConnectPlayback.Companion.toAndroidSong
import com.music.bitchord.playback.connect.DesktopConnectPlayback.Companion.toConnectTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DesktopConnectPlaybackTest {

    @Test
    fun trackConversionRoundTripsMetadata() {
        val song = Song(
            videoId = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            albumName = "Whenever You Need Somebody",
            thumbnailUrl = "https://example.com/art.jpg",
            durationText = "3:33",
            isVideo = true,
            queueTier = QueueTier.AUTOPLAY,
        )
        val wire = song.toConnectTrack()
        assertEquals("dQw4w9WgXcQ", wire.videoId)
        assertEquals(213_000L, wire.durationMs)
        assertTrue(wire.isVideo)
        assertTrue(wire.fromAutoplay)

        val restored = wire.toAndroidSong()
        assertEquals(song.videoId, restored.videoId)
        assertEquals(song.title, restored.title)
        assertEquals(song.artist, restored.artist)
        assertEquals("3:33", restored.durationText)
        assertEquals(QueueTier.AUTOPLAY, restored.queueTier)
    }

    @Test
    fun localOnlySongsAreDetected() {
        val localFile = Song(
            videoId = "local:1234",
            title = "Voice Memo",
            artist = "Unknown",
            thumbnailUrl = null,
            localUri = "content://media/external/audio/media/1234",
        )
        val downloadedYoutube = Song(
            videoId = "dQw4w9WgXcQ",
            title = "Downloaded Song",
            artist = "Artist",
            thumbnailUrl = null,
            localPath = "/data/downloads/dQw4w9WgXcQ.m4a",
        )
        assertTrue(isLocalOnlySong(localFile))
        assertFalse(isLocalOnlySong(downloadedYoutube))
    }

    @Test
    fun repeatModeMapsToWireProtocol() {
        assertEquals(ConnectProtocol.REPEAT_OFF, DesktopConnectPlayback.toWireRepeat(Player.REPEAT_MODE_OFF))
        assertEquals(ConnectProtocol.REPEAT_ONE, DesktopConnectPlayback.toWireRepeat(Player.REPEAT_MODE_ONE))
        assertEquals(ConnectProtocol.REPEAT_ALL, DesktopConnectPlayback.toWireRepeat(Player.REPEAT_MODE_ALL))
    }

    @Test
    fun preferredAddressPicksIpv4OverLinkLocalIpv6() {
        val linkLocalV6 = InetAddress.getByName("fe80::925c:3a8f:855c:4d57")
        val lanV4 = InetAddress.getByName("192.168.1.42")
        val loopbackV4 = InetAddress.getByName("127.0.0.1")

        assertEquals(
            "192.168.1.42",
            DesktopConnectController.pickPreferredAddress(listOf(linkLocalV6, loopbackV4, lanV4)),
        )
        assertNull(DesktopConnectController.pickPreferredAddress(listOf(linkLocalV6)))
    }

    @Test
    fun usableHostRejectsScopedAndLinkLocalIpv6() {
        assertTrue(DesktopConnectController.isUsableHost("192.168.1.42"))
        assertTrue(DesktopConnectController.isUsableHost("100.64.12.8"))
        assertTrue(DesktopConnectController.isUsableHost("2001:db8::1"))
        assertFalse(DesktopConnectController.isUsableHost("fe80::925c:3a8f:855c:4d57%wlan0"))
        assertFalse(DesktopConnectController.isUsableHost("fe80::925c:3a8f:855c:4d57"))
        assertFalse(DesktopConnectController.isUsableHost("[fe80::1]"))
        assertFalse(DesktopConnectController.isUsableHost("0.0.0.0"))
        assertFalse(DesktopConnectController.isUsableHost("::1"))
    }

    @Test
    fun formatHostForUrlBracketsIpv6AndStripsScope() {
        assertEquals("192.168.1.42", DesktopConnectController.formatHostForUrl("192.168.1.42"))
        assertEquals("[2001:db8::1]", DesktopConnectController.formatHostForUrl("2001:db8::1"))
        assertEquals("[2001:db8::1]", DesktopConnectController.formatHostForUrl("[2001:db8::1]"))
        assertEquals("[2001:db8::1]", DesktopConnectController.formatHostForUrl("2001:db8::1%wlan0"))
    }
}
