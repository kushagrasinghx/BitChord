package com.music.bitchord.playback

import com.music.bitchord.data.model.SPOTIFY_MISSING_PREFIX
import com.music.bitchord.data.model.SPOTIFY_PENDING_PREFIX
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShuffleStartIndexTest {

    private fun song(id: String) = Song(videoId = id, title = id, artist = "A", thumbnailUrl = null)

    @Test
    fun `a shuffled list starts on a song that plays`() {
        val songs = listOf(song("${SPOTIFY_PENDING_PREFIX}x"), song("a"), song("${SPOTIFY_MISSING_PREFIX}y"), song("b"))
        repeat(200) { seed ->
            val index = shuffleStartIndex(songs, Random(seed))!!
            assertTrue("seed $seed picked $index", index == 1 || index == 3)
        }
    }

    @Test
    fun `it doesn't always start on the first song`() {
        val songs = (0 until 10).map { song("s$it") }
        val starts = (0 until 50).map { shuffleStartIndex(songs, Random(it)) }.toSet()
        assertTrue(starts.size > 1)
    }

    @Test
    fun `nothing playable, nothing to start`() {
        assertNull(shuffleStartIndex(listOf(song("${SPOTIFY_PENDING_PREFIX}x")), Random(1)))
        assertNull(shuffleStartIndex(emptyList(), Random(1)))
        assertEquals(0, shuffleStartIndex(listOf(song("only")), Random(1)))
    }
}
