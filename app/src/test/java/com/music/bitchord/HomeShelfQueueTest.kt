package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueCoordinator
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.QueueSource
import com.music.bitchord.playback.buildPlaybackQueue
import com.music.bitchord.playback.canPlayAll
import com.music.bitchord.playback.toPlayableSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelfQueueTest {

    private fun songItem(
        id: String,
        title: String = "Track $id",
        subtitle: String = "Artist $id",
        isVideo: Boolean = false,
    ) = ShelfItem(
        title = title,
        subtitle = subtitle,
        thumbnailUrl = "https://example.com/$id.jpg",
        videoId = id,
        browseId = null,
        isVideo = isVideo,
    )

    private fun albumItem(
        id: String,
        title: String = "Album $id",
    ) = ShelfItem(
        title = title,
        subtitle = "Album • Artist $id",
        thumbnailUrl = "https://example.com/$id.jpg",
        videoId = null,
        browseId = id,
    )

    @Test
    fun `tapping a song in Quick picks queues all shelf songs starting at the tapped track`() {
        val items = listOf(songItem("s1"), songItem("s2"), songItem("s3"), songItem("s4"))
        val shelf = HomeShelf("Quick picks", items, layout = ShelfLayout.LIST)

        val queue = shelf.buildPlaybackQueue(items[2])
        assertNotNull(queue)
        assertEquals(listOf("s1", "s2", "s3", "s4"), queue!!.songs.map { it.videoId })
        assertEquals(2, queue.startIndex)
    }

    @Test
    fun `play all builds a queue starting at the first track`() {
        val items = listOf(songItem("s1"), songItem("s2"), songItem("s3"))
        val shelf = HomeShelf("Quick picks", items, layout = ShelfLayout.LIST)

        val queue = shelf.buildPlaybackQueue()
        assertNotNull(queue)
        assertEquals(listOf("s1", "s2", "s3"), queue!!.songs.map { it.videoId })
        assertEquals(0, queue.startIndex)
    }

    @Test
    fun `mixed shelf queues only playable songs in order and returns null for album taps`() {
        val items = listOf(
            songItem("s1"),
            albumItem("MPRE1"),
            songItem("s2"),
            albumItem("VL1"),
            songItem("s3"),
        )
        val shelf = HomeShelf("Listen again", items, layout = ShelfLayout.LIST)

        val tappedSongQueue = shelf.buildPlaybackQueue(items[2])
        assertNotNull(tappedSongQueue)
        assertEquals(listOf("s1", "s2", "s3"), tappedSongQueue!!.songs.map { it.videoId })
        assertEquals(1, tappedSongQueue.startIndex)

        val playAllQueue = shelf.buildPlaybackQueue()
        assertNotNull(playAllQueue)
        assertEquals(listOf("s1", "s2", "s3"), playAllQueue!!.songs.map { it.videoId })
        assertEquals(0, playAllQueue.startIndex)

        assertNull(shelf.buildPlaybackQueue(items[1]))
    }

    @Test
    fun `duplicate videoIds resolve to the specific tapped item instance`() {
        val first = songItem("dup", title = "Song A")
        val middle = songItem("other", title = "Song B")
        val second = songItem("dup", title = "Song A")
        val shelf = HomeShelf("Recents", listOf(first, middle, second))

        val queue = shelf.buildPlaybackQueue(second)
        assertNotNull(queue)
        assertEquals(2, queue!!.startIndex)
    }

    @Test
    fun `toPlayableSong extracts artist from subtitle and preserves video flag`() {
        val song = songItem(
            id = "v1",
            title = "Track One",
            subtitle = "Song • Chelsea Wolfe • 2024",
            isVideo = true,
        ).toPlayableSong()

        assertNotNull(song)
        assertEquals("v1", song!!.videoId)
        assertEquals("Track One", song.title)
        assertEquals("Chelsea Wolfe", song.artist)
        assertTrue(song.isVideo)
        assertNull(albumItem("MPRE1").toPlayableSong())
    }

    @Test
    fun `canPlayAll requires at least two playable tracks`() {
        val quickPicks = HomeShelf("Quick picks", listOf(songItem("s1"), songItem("s2")), layout = ShelfLayout.LIST)
        val mixed = HomeShelf("Listen again", listOf(songItem("s1"), albumItem("a1"), songItem("s2")), layout = ShelfLayout.LIST)
        val singleSong = HomeShelf("Recents", listOf(songItem("s1")))
        val albumsOnly = HomeShelf("Albums", listOf(albumItem("a1"), albumItem("a2")))
        val oneStraySong = HomeShelf("From your library", listOf(albumItem("a1"), songItem("s1"), albumItem("a2")))

        assertTrue(quickPicks.canPlayAll())
        assertTrue(mixed.canPlayAll())
        assertFalse(singleSong.canPlayAll())
        assertFalse(albumsOnly.canPlayAll())
        assertFalse(oneStraySong.canPlayAll())
    }

    @Test
    fun `shelf queue integrates with context queue preserving user queue and home source`() {
        val items = listOf(songItem("qp1"), songItem("qp2"), songItem("qp3"), songItem("qp4"))
        val shelf = HomeShelf("Quick picks", items, layout = ShelfLayout.LIST)
        val shelfQueue = shelf.buildPlaybackQueue(items[2])!!

        val userQueued = Song(
            videoId = "u1",
            title = "User Track",
            artist = "User Artist",
            thumbnailUrl = null,
            queueTier = QueueTier.USER_QUEUE,
            queueEntryId = "entry-u1",
        )
        val currentTimeline = listOf(
            Song("old", "Old", "Artist", null, queueTier = QueueTier.CONTEXT),
            userQueued,
            Song("auto", "Auto", "Artist", null, queueTier = QueueTier.AUTOPLAY),
        )

        val result = QueueCoordinator.buildContextQueue(
            currentTimeline = currentTimeline,
            currentIndex = 0,
            newContextSongs = shelfQueue.songs,
            selectedIndex = shelfQueue.startIndex,
            contextSource = QueueSource(shelf.title, PlaybackSourceType.HOME),
        )

        // Preceding shelf tracks stay in history for Previous; USER_QUEUE sits right after selected.
        assertEquals(2, result.startIndex)
        assertEquals(listOf("qp1", "qp2", "qp3", "u1", "qp4"), result.timeline.map { it.videoId })
        assertEquals(QueueTier.USER_QUEUE, result.timeline[3].queueTier)
        assertEquals("Quick picks", result.timeline[2].playbackSource)
        assertEquals(PlaybackSourceType.HOME, result.timeline[2].playbackSourceType)
        assertEquals("Quick picks", result.timeline[4].playbackSource)
        assertEquals(PlaybackSourceType.HOME, result.timeline[4].playbackSourceType)
    }

    @Test
    fun `shuffle starting order keeps tapped shelf song first and includes all remaining shelf songs`() {
        val items = (1..10).map { songItem("qp$it") }
        val shelf = HomeShelf("Quick picks", items, layout = ShelfLayout.LIST)
        val shelfQueue = shelf.buildPlaybackQueue(items[4])!!

        val shuffled = QueueShuffle.startingOrder(shelfQueue.songs, shelfQueue.startIndex)
        assertEquals("qp5", shuffled.first().videoId)
        assertEquals(shelfQueue.songs.map { it.videoId }.toSet(), shuffled.map { it.videoId }.toSet())
        assertEquals(shelfQueue.songs.size, shuffled.size)
    }
}
