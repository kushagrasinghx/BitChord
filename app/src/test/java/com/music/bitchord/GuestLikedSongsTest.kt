package com.music.bitchord

import com.music.bitchord.data.GuestLikedCodec
import com.music.bitchord.data.GuestLikedSongs
import com.music.bitchord.data.GuestLikedSync
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GuestLikedSongsTest {

    @Before
    fun setUp() {
        GuestLikedSongs.resetForTest()
    }

    @After
    fun tearDown() {
        GuestLikedSongs.resetForTest()
    }

    private fun song(
        id: String,
        title: String = "Title $id",
        artist: String = "Artist $id",
        thumb: String? = "https://img.example/$id.jpg",
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = thumb,
        durationText = "3:21",
        artistId = "UC$id",
        albumId = "MPREb$id",
        albumName = "Album $id",
    )

    @Test
    fun `toggleLike keeps newest first, deduplicates, and unlikes cleanly`() {
        val first = song("v1")
        val second = song("v2")

        assertTrue(GuestLikedSongs.toggleLike(first))
        assertTrue(GuestLikedSongs.toggleLike(second))
        assertEquals(listOf("v2", "v1"), GuestLikedSongs.songs.value.map { it.videoId })
        assertTrue(GuestLikedSongs.isLiked("v1"))
        assertTrue(GuestLikedSongs.isLiked("v2"))

        // Unliking removes it cleanly without touching other entries.
        assertFalse(GuestLikedSongs.toggleLike(first))
        assertEquals(listOf("v2"), GuestLikedSongs.songs.value.map { it.videoId })
        assertFalse(GuestLikedSongs.isLiked("v1"))

        // Blank video IDs are ignored.
        assertFalse(GuestLikedSongs.toggleLike(song("   ")))
        assertEquals(listOf("v2"), GuestLikedSongs.songs.value.map { it.videoId })

        // Direct removal removes without re-adding.
        GuestLikedSongs.remove("v2")
        assertTrue(GuestLikedSongs.songs.value.isEmpty())
        GuestLikedSongs.remove("v2")
        assertTrue(GuestLikedSongs.songs.value.isEmpty())
    }

    @Test
    fun `codec round trips song metadata and skips invalid entries`() {
        val original = listOf(
            song("v1", thumb = "https://img/1.jpg").copy(isVideo = true),
            song("v2", thumb = null),
        )
        val encoded = GuestLikedCodec.encode(original + song(""))
        val decoded = GuestLikedCodec.decode(encoded)

        assertEquals(2, decoded.size)
        assertEquals("v1", decoded[0].videoId)
        assertEquals("Title v1", decoded[0].title)
        assertEquals("Artist v1", decoded[0].artist)
        assertEquals("https://img/1.jpg", decoded[0].thumbnailUrl)
        assertEquals("3:21", decoded[0].durationText)
        assertEquals("UCv1", decoded[0].artistId)
        assertEquals("MPREbv1", decoded[0].albumId)
        assertEquals("Album v1", decoded[0].albumName)
        assertTrue(decoded[0].isVideo)
        assertEquals("v2", decoded[1].videoId)
        assertFalse(decoded[1].isVideo)

        val withMalformed = """[{"title":"missing id"},{"videoId":"","title":"blank"},{"videoId":"v3","title":"ok","artist":"a"}]"""
        assertEquals(listOf("v3"), GuestLikedCodec.decode(withMalformed).map { it.videoId })
    }

    @Test
    fun `sync pushes oldest first so newest ends up at the top of Liked Music`() = runTest {
        val pushed = mutableListOf<String>()
        val synced = mutableListOf<String>()
        var pauses = 0

        // Guest liked v1 first, then v2, then v3 -> stored newest-first [v3, v2, v1].
        val result = GuestLikedSync.sync(
            pendingNewestFirst = listOf(song("v3"), song("v2"), song("v1")),
            rate = { id ->
                pushed += id
                Result.success(Unit)
            },
            onSynced = { id -> synced += id },
            pause = { pauses++ },
        )

        assertFalse(result.failed)
        assertEquals(0, result.remainingCount)
        assertEquals(listOf("v1", "v2", "v3"), pushed)
        assertEquals(listOf("v1", "v2", "v3"), synced)
        assertEquals(setOf("v1", "v2", "v3"), result.syncedIds)
        assertEquals(2, pauses)
    }

    @Test
    fun `sync skips network call for songs already liked online`() = runTest {
        val rated = mutableListOf<String>()
        val synced = mutableListOf<String>()

        val result = GuestLikedSync.sync(
            pendingNewestFirst = listOf(song("v3"), song("v2"), song("v1")),
            alreadyOnlineIds = setOf("v2"),
            rate = { id ->
                rated += id
                Result.success(Unit)
            },
            onSynced = { id -> synced += id },
            pause = {},
        )

        assertFalse(result.failed)
        assertEquals(listOf("v1", "v3"), rated)
        assertEquals(listOf("v1", "v2", "v3"), synced)
    }

    @Test
    fun `sync stops on failure and leaves failed and remaining items pending`() = runTest {
        GuestLikedSongs.toggleLike(song("v1"))
        GuestLikedSongs.toggleLike(song("v2"))
        GuestLikedSongs.toggleLike(song("v3"))

        val result = GuestLikedSync.sync(
            pendingNewestFirst = GuestLikedSongs.songs.value,
            rate = { id ->
                if (id == "v2") Result.failure(IllegalStateException("offline"))
                else Result.success(Unit)
            },
            onSynced = { id -> GuestLikedSongs.markSynced(id) },
            pause = {},
        )

        assertTrue(result.failed)
        assertEquals(setOf("v1"), result.syncedIds)
        assertEquals(2, result.remainingCount)
        assertEquals(listOf("v3", "v2"), GuestLikedSongs.songs.value.map { it.videoId })
    }

    @Test
    fun `sync stops cleanly when listener signs out or switches account`() = runTest {
        var active = true
        val rated = mutableListOf<String>()

        val result = GuestLikedSync.sync(
            pendingNewestFirst = listOf(song("v3"), song("v2"), song("v1")),
            shouldContinue = { active },
            rate = { id ->
                rated += id
                if (id == "v1") active = false
                Result.success(Unit)
            },
            onSynced = {},
            pause = {},
        )

        assertFalse(result.failed)
        assertEquals(listOf("v1"), rated)
        assertEquals(2, result.remainingCount)
    }

    @Test
    fun `claimed guest likes are isolated to the signing-in account until cleared`() {
        GuestLikedSongs.toggleLike(song("v1"))
        GuestLikedSongs.claimForAccount("accA")

        assertEquals(listOf("v1"), GuestLikedSongs.pendingForAccount("accA").map { it.videoId })
        assertTrue(GuestLikedSongs.pendingForAccount("accB").isEmpty())

        // Marking the last item synced releases the claim so future guest sessions can bind cleanly.
        GuestLikedSongs.markSynced("v1")
        assertFalse(GuestLikedSongs.hasPendingSongs())

        GuestLikedSongs.toggleLike(song("v2"))
        assertEquals(listOf("v2"), GuestLikedSongs.pendingForAccount("accB").map { it.videoId })
    }
}
