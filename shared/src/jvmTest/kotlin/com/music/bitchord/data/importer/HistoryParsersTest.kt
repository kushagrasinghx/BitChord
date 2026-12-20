package com.music.bitchord.data.importer

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryParsersTest {

    @Test
    fun spotifyExtendedParsesIsoTimestampAndSkipsPodcastsAndShortPlays() {
        val json = """
            [
              {"ts":"2024-05-01T12:00:00Z","ms_played":180000,
               "master_metadata_track_name":"Creep","master_metadata_album_artist_name":"Radiohead",
               "master_metadata_album_album_name":"Pablo Honey","spotify_track_uri":"spotify:track:abc"},
              {"ts":"2024-05-01T12:05:00Z","ms_played":400000,
               "master_metadata_track_name":null,"master_metadata_album_artist_name":null,
               "episode_name":"Some podcast"},
              {"ts":"2024-05-01T12:10:00Z","ms_played":5000,
               "master_metadata_track_name":"Skipped","master_metadata_album_artist_name":"Artist"}
            ]
        """.trimIndent()
        val plays = HistoryParsers.parse("StreamingHistory_music_0.json", json)
        assertEquals(1, plays.size)
        val play = plays.single()
        assertEquals("Creep", play.title)
        assertEquals("Radiohead", play.artist)
        assertEquals("Pablo Honey", play.album)
        assertEquals(180_000L, play.ms)
        assertEquals(ImportSource.SPOTIFY_EXTENDED, play.source)
        assertEquals(Instant.parse("2024-05-01T12:00:00Z").epochSecond, play.timestamp)
    }

    @Test
    fun spotifyOldParsesLocalEndTime() {
        val json = """
            [{"endTime":"2024-05-01 12:00","artistName":"Radiohead","trackName":"Creep","msPlayed":180000}]
        """.trimIndent()
        val plays = HistoryParsers.parse("StreamingHistory0.json", json)
        assertEquals(1, plays.size)
        assertEquals("Creep", plays.single().title)
        assertTrue(plays.single().timestamp > 1_700_000_000L)
        assertEquals(ImportSource.SPOTIFY_OLD, plays.single().source)
    }

    @Test
    fun exportifyCsvMatchesHeadersWithSpacesAndSkipsEpisodes() {
        val csv = """
            Track URI,Track Name,Artist Name(s),Album Name,Track Duration (ms),Added At
            spotify:track:1,Creep,"Radiohead",Pablo Honey,238000,2024-05-01T12:00:00Z
            spotify:episode:2,"Some Episode","Host",Podcast,3600000,2024-05-02T12:00:00Z
        """.trimIndent()
        val plays = HistoryParsers.parse("exportify.csv", csv)
        assertEquals(1, plays.size)
        val play = plays.single()
        assertEquals("Creep", play.title)
        assertEquals("Radiohead", play.artist)
        assertEquals("Pablo Honey", play.album)
        assertEquals(238_000L, play.ms)
        assertEquals(ImportSource.EXPORTIFY, play.source)
    }

    @Test
    fun lastFmExporterParsesNestedArtistAndDurationSeconds() {
        val json = """
            [{"artist":{"name":"Radiohead"},"name":"Creep","album":{"name":"Pablo Honey"},
              "uts":1714564800,"duration":238,"mbid":"rec-1"}]
        """.trimIndent()
        val plays = HistoryParsers.parse("lastfm-export.json", json)
        assertEquals(1, plays.size)
        val play = plays.single()
        assertEquals("Creep", play.title)
        assertEquals("Radiohead", play.artist)
        assertEquals(238_000L, play.ms)
        assertEquals(238, play.durationSec)
        assertEquals(1714564800L, play.timestamp)
        assertEquals(ImportSource.LASTFM, play.source)
    }
}
