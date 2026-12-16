package com.music.bitchord

import com.music.bitchord.data.stats.TrackEntry
import com.music.bitchord.data.stats.rankedByTimeAndPlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replay's top songs weigh times played alongside time listened, and leave podcasts out. */
class ReplaySongRankTest {

    private data class Row(val id: String, val ms: Long, val plays: Int)

    private fun rank(vararg rows: Row) =
        rows.toList().rankedByTimeAndPlays(ms = { it.ms }, plays = { it.plays }).map { it.id }

    @Test
    fun `short song on repeat beats a long mix heard once`() {
        val mix = Row("mix", ms = 60 * 60_000L, plays = 1)
        val single = Row("single", ms = 40 * 60_000L, plays = 15)
        assertEquals(listOf("single", "mix"), rank(mix, single))
    }

    @Test
    fun `more time wins when plays are equal`() {
        assertEquals(listOf("b", "a"), rank(Row("a", 1_000, 3), Row("b", 2_000, 3)))
    }

    @Test
    fun `more plays wins when time is equal`() {
        assertEquals(listOf("b", "a"), rank(Row("a", 5_000, 1), Row("b", 5_000, 4)))
    }

    @Test
    fun `songs with no counted plays still rank by time`() {
        assertEquals(listOf("b", "a"), rank(Row("a", 1_000, 0), Row("b", 9_000, 0)))
    }

    @Test
    fun `empty list stays empty`() {
        assertEquals(emptyList<String>(), rank())
    }

    private fun track(ms: Long, plays: Int, album: String? = null, podcast: Boolean = false) =
        TrackEntry(id = "t", album = album, ms = ms, plays = plays, podcast = podcast)

    @Test
    fun `a flagged episode is a podcast however short`() {
        assertTrue(track(ms = 60_000, plays = 1, podcast = true).countsAsPodcast())
    }

    @Test
    fun `an unflagged hour-long listen with no album reads as a podcast`() {
        assertTrue(track(ms = 70 * 60_000L, plays = 1).countsAsPodcast())
        assertTrue(track(ms = 25 * 60_000L, plays = 0).countsAsPodcast())
    }

    @Test
    fun `a song on repeat is not a podcast`() {
        assertFalse(track(ms = 60 * 60_000L, plays = 15).countsAsPodcast())
    }

    @Test
    fun `a long track on an album is not a podcast`() {
        assertFalse(track(ms = 40 * 60_000L, plays = 1, album = "Live at Pompeii").countsAsPodcast())
    }

    @Test
    fun `the flag survives a merge`() {
        val merged = track(ms = 1_000, plays = 0).apply { absorb(track(ms = 1_000, plays = 0, podcast = true)) }
        assertTrue(merged.countsAsPodcast())
    }
}
