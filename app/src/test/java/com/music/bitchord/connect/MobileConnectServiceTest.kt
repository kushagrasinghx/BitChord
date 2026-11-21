package com.music.bitchord.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MobileConnectServiceTest {

    @Before
    fun setUp() {
        MobileConnectService.resetForTesting()
    }

    @Test
    fun testDeckSwitching() {
        MobileConnectService.setDeck(ActiveDeck.MOBILE)
        assertEquals(ActiveDeck.MOBILE, MobileConnectService.activeDeck.value)

        val switchedToLaptop = MobileConnectService.switchDeck()
        assertEquals(ActiveDeck.LAPTOP, switchedToLaptop)
        assertEquals(ActiveDeck.LAPTOP, MobileConnectService.activeDeck.value)

        val switchedBackToMobile = MobileConnectService.switchDeck()
        assertEquals(ActiveDeck.MOBILE, switchedBackToMobile)
        assertEquals(ActiveDeck.MOBILE, MobileConnectService.activeDeck.value)
    }

    @Test
    fun testInitialLaptopState() {
        val state = MobileConnectService.laptopState.value
        assertFalse(state.isPlaying)
        assertEquals(0L, state.positionMs)
        assertEquals(0, state.queue.size)
    }

    @Test
    fun testPlaySongOptimisticUpdate() {
        val song = com.music.bitchord.data.model.Song(
            videoId = "test_vid_1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            thumbnailUrl = "https://example.com/art.jpg"
        )
        MobileConnectService.playSong(song)
        val state = MobileConnectService.laptopState.value
        assertTrue(state.isPlaying)
        assertEquals("test_vid_1", state.currentSong?.id)
        assertEquals("Blinding Lights", state.currentSong?.title)
        assertEquals("The Weeknd", state.currentSong?.artist)
        assertEquals("https://example.com/art.jpg", state.currentSong?.artworkUrl)
    }

    @Test
    fun testPlayQueueOptimisticUpdate() {
        val songs = listOf(
            com.music.bitchord.data.model.Song(
                videoId = "s1",
                title = "Song 1",
                artist = "Artist 1",
                thumbnailUrl = "https://example.com/s1.jpg"
            ),
            com.music.bitchord.data.model.Song(
                videoId = "s2",
                title = "Song 2",
                artist = "Artist 2",
                thumbnailUrl = "https://example.com/s2.jpg"
            )
        )
        MobileConnectService.playQueue(songs, 1)
        val state = MobileConnectService.laptopState.value
        assertTrue(state.isPlaying)
        assertEquals("s2", state.currentSong?.id)
        assertEquals("Song 2", state.currentSong?.title)
        assertEquals(1, state.queueIndex)
        assertEquals(2, state.queue.size)
    }

    @Test
    fun testTransportControlsOptimisticUpdate() {
        MobileConnectService.seekTo(12345L)
        assertEquals(12345L, MobileConnectService.laptopState.value.positionMs)

        val before = MobileConnectService.laptopState.value.isPlaying
        MobileConnectService.playPause()
        assertEquals(!before, MobileConnectService.laptopState.value.isPlaying)
    }
}
