package com.music.bitchord.data.importer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryDedupeTest {

    private fun play(
        timestamp: Long,
        title: String,
        artist: String,
        source: ImportSource,
        ms: Long = 200_000,
    ) = ImportedPlay(
        timestamp = timestamp,
        title = title,
        artist = artist,
        ms = ms,
        source = source,
    )

    @Test
    fun spotifyAndLastFmCountOnce() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Creep", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(1_120, "Creep", "Radiohead", ImportSource.LASTFM),
            ),
        )
        assertEquals(1, result.kept.size)
        assertEquals(1, result.dropped)
        assertEquals(ImportSource.SPOTIFY_OLD, result.kept.single().source)
    }

    @Test
    fun genuineRepeatsSurviveOnBothSides() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Karma Police", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(1_300, "Karma Police", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(1_120, "Karma Police", "Radiohead", ImportSource.LASTFM),
                play(1_420, "Karma Police", "Radiohead", ImportSource.LASTFM),
            ),
        )
        assertEquals(2, result.kept.size)
        assertEquals(2, result.dropped)
    }

    @Test
    fun lastFmOnlyPlaysAreKept() {
        val result = HistoryDedupe.dedupe(
            listOf(play(1_000, "Lucky", "Radiohead", ImportSource.LASTFM)),
        )
        assertEquals(1, result.kept.size)
        assertEquals(0, result.dropped)
    }

    @Test
    fun exportifyRowsOverlappingHistoryAreDropped() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Creep", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(2_000, "Creep", "Radiohead", ImportSource.EXPORTIFY),
                play(2_000, "New Song", "Radiohead", ImportSource.EXPORTIFY),
            ),
        )
        assertEquals(2, result.kept.size)
        assertEquals(0, result.dropped)
        assertEquals(1, result.exportifyOverlap)
        assertTrue(result.kept.any { it.title == "New Song" })
    }

    @Test
    fun exportifyRowsOverlappingPhoneHistoryAreDropped() {
        val result = HistoryDedupe.dedupe(
            listOf(play(2_000, "Creep", "Radiohead", ImportSource.EXPORTIFY)),
            existingKeys = setOf(HistoryDedupe.key("Creep", "Radiohead")),
        )
        assertTrue(result.kept.isEmpty())
        assertEquals(1, result.exportifyOverlap)
    }

    @Test
    fun keepOverlapFlagKeepsExportifyRows() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Creep", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(2_000, "Creep", "Radiohead", ImportSource.EXPORTIFY),
            ),
            keepExportifyOverlap = true,
        )
        assertEquals(2, result.kept.size)
        assertEquals(0, result.exportifyOverlap)
    }

    @Test
    fun zeroWindowDisablesTimeDedupe() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Creep", "Radiohead", ImportSource.SPOTIFY_OLD),
                play(1_120, "Creep", "Radiohead", ImportSource.LASTFM),
            ),
            windowSec = 0,
        )
        assertEquals(2, result.kept.size)
        assertEquals(0, result.dropped)
    }

    @Test
    fun featuredCreditUsesTheLeadArtist() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Song", "A feat. B", ImportSource.SPOTIFY_OLD),
                play(1_120, "Song", "A", ImportSource.LASTFM),
            ),
        )
        assertEquals(1, result.kept.size)
        assertEquals(1, result.dropped)
    }

    @Test
    fun accentsFoldForMatching() {
        val result = HistoryDedupe.dedupe(
            listOf(
                play(1_000, "Halo", "Beyoncé", ImportSource.SPOTIFY_OLD),
                play(1_120, "Halo", "Beyonce", ImportSource.LASTFM),
            ),
        )
        assertEquals(1, result.kept.size)
        assertEquals(1, result.dropped)
    }

    @Test
    fun longTrackWidensTheWindow() {
        val dropped = HistoryDedupe.dedupe(
            listOf(
                play(0, "Epic", "A", ImportSource.SPOTIFY_EXTENDED, ms = 600_000),
                play(600, "Epic", "A", ImportSource.LASTFM),
            ),
        )
        assertEquals(1, dropped.kept.size)
        assertEquals(1, dropped.dropped)

        val kept = HistoryDedupe.dedupe(
            listOf(
                play(0, "Epic", "A", ImportSource.SPOTIFY_EXTENDED, ms = 600_000),
                play(700, "Epic", "A", ImportSource.LASTFM),
            ),
        )
        assertEquals(2, kept.kept.size)
        assertEquals(0, kept.dropped)
    }

    @Test
    fun keysMatchStoredTitlesAndArtists() {
        assertEquals(
            HistoryDedupe.key("Creep", "Radiohead"),
            HistoryDedupe.key("Creep", "Radiohead"),
        )
        assertEquals(
            HistoryDedupe.key("Creep", "Radiohead feat. Someone"),
            HistoryDedupe.key("Creep", "Radiohead"),
        )
        assertTrue(HistoryDedupe.key("Beyoncé", "A") == HistoryDedupe.key("Beyonce", "A"))
    }
}
