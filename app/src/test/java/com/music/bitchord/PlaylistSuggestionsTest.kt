package com.music.bitchord

import com.music.bitchord.data.PlaylistSuggestions
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Suggestions for a playlist YouTube offered none for. */
class PlaylistSuggestionsTest {

    /** An 11-character id, like YouTube's, from a short name. */
    private fun id(name: String) = name.padEnd(11, '_')

    private fun song(name: String, title: String = name, artist: String = "Artist $name", video: Boolean = false) =
        Song(videoId = id(name), title = title, artist = artist, thumbnailUrl = null, isVideo = video)

    @Test
    fun `newest track always seeds, others are drawn from the rest`() {
        val playlist = listOf(song("a"), song("b"), song("c"), song("d"), song("e"))
        val seeds = PlaylistSuggestions.seeds(playlist, Random(1))
        assertEquals(id("e"), seeds.first().videoId)
        assertEquals(3, seeds.size)
        assertEquals(3, seeds.map { it.videoId }.distinct().size)
    }

    @Test
    fun `device files and podcasts never seed`() {
        val playlist = listOf(
            song("a"),
            Song(videoId = "content://1", title = "file", artist = "x", thumbnailUrl = null, localUri = "content://1"),
            song("p").copy(isPodcast = true),
        )
        assertEquals(listOf(id("a")), PlaylistSuggestions.seeds(playlist).map { it.videoId })
        assertTrue(PlaylistSuggestions.seeds(playlist.drop(1)).isEmpty())
    }

    @Test
    fun `stations are interleaved and the playlist's own tracks left out`() {
        val playlist = listOf(song("a"), song("b"))
        val stations = listOf(
            listOf(song("a"), song("x1"), song("x2")),
            listOf(song("b"), song("y1"), song("y2")),
        )
        assertEquals(
            listOf("x1", "y1", "x2", "y2").map(::id),
            PlaylistSuggestions.merge(stations, playlist).map { it.videoId },
        )
    }

    @Test
    fun `the same recording under another id is not suggested`() {
        val playlist = listOf(song("a", title = "Beat It", artist = "Michael Jackson"))
        val reupload = song("z", title = "Beat It (Remastered)", artist = "Michael Jackson")
        assertTrue(PlaylistSuggestions.merge(listOf(listOf(reupload)), playlist).isEmpty())
    }

    @Test
    fun `videos are skipped, duplicates across stations kept once, capped`() {
        val many = (1..30).map { song("s$it") }
        val stations = listOf(listOf(song("v", video = true)) + many, many)
        val picks = PlaylistSuggestions.merge(stations, emptyList())
        assertEquals(PlaylistSuggestions.MAX, picks.size)
        assertEquals(picks.size, picks.map { it.videoId }.distinct().size)
        assertTrue(picks.none { it.isVideo })
    }

    @Test
    fun `pick asks a station per seed and tolerates a failed one`() = runTest {
        val playlist = listOf(song("a"), song("b"))
        val asked = mutableListOf<String>()
        val picks = PlaylistSuggestions.pick(playlist, Random(0)) { videoId ->
            asked += videoId
            if (videoId == id("a")) null else listOf(song("n1"), song("n2"))
        }
        assertEquals(setOf(id("a"), id("b")), asked.toSet())
        assertEquals(listOf("n1", "n2").map(::id), picks.map { it.videoId })
    }
}
