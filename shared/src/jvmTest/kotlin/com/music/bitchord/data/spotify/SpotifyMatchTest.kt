package com.music.bitchord.data.spotify

import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class SpotifyMatchTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun song(id: String, title: String, artist: String, duration: String? = null) =
        Song(videoId = id, title = title, artist = artist, thumbnailUrl = null, durationText = duration)

    private fun track(title: String, artist: String, durationMs: Int = 0, album: String? = null) =
        SpotifyTrack(id = "t", title = title, artist = artist, album = album, durationMs = durationMs, imageUrl = null)

    private fun pick(track: SpotifyTrack, candidates: List<Song>, language: String? = null) =
        SpotifyImporter.pickMatch(candidates, SpotifyImporter.targetOf(track), language)

    // Shape taken from a live embed page on 2026-12-03: `uri`, `title`,
    // `subtitle` and a millisecond `duration`, and no album.
    @Test
    fun embedTracksKeepTheirIdAndLength() {
        val entity = json.parseToJsonElement(
            """
            {"trackList":[
              {"uri":"spotify:track:1o9mAOmNm3wT2NdyGV1Ard","title":"Babydoll","subtitle":"Jamie Miller",
               "duration":178822,"isPlayable":true},
              {"uri":"spotify:track:blank","title":"  ","subtitle":"Nobody","duration":1000}
            ]}
            """.trimIndent(),
        ).jsonObject
        val track = SpotifyImporter.parseEmbedTracks(entity).single()
        assertEquals("1o9mAOmNm3wT2NdyGV1Ard", track.id)
        assertEquals("Babydoll", track.title)
        assertEquals("Jamie Miller", track.artist)
        assertEquals(178822, track.durationMs)
        assertNull(track.album)
    }

    @Test
    fun olderEmbedShapeStillReadsNameAndArtists() {
        val entity = json.parseToJsonElement(
            """{"tracks":[{"name":"Song","artists":[{"name":"A"},{"name":"B"}]}]}""",
        ).jsonObject
        val track = SpotifyImporter.parseEmbedTracks(entity).single()
        assertEquals("Song", track.title)
        assertEquals("A, B", track.artist)
        assertEquals(0, track.durationMs)
    }

    @Test
    fun anAcceptedCandidateIsConfident() {
        val right = song("ok", "Kesariya", "Arijit Singh", "4:28")
        val outcome = pick(track("Kesariya", "Arijit Singh", 268_000), listOf(right))
        assertEquals(right, assertIs<SpotifyMatchOutcome.Confident>(outcome).song)
    }

    @Test
    fun aRowTheMatcherRefusedIsOnlyAGuess() {
        // A karaoke take: the version marker makes it a different recording,
        // but it is all the search found, so it is still offered, labelled.
        val karaoke = song("k", "Kesariya (Karaoke Version)", "Sing King", "4:28")
        val outcome = pick(track("Kesariya", "Arijit Singh", 268_000), listOf(karaoke))
        assertEquals(karaoke, assertIs<SpotifyMatchOutcome.Guessed>(outcome).song)
    }

    @Test
    fun anEmptySearchIsMissing() {
        assertIs<SpotifyMatchOutcome.Missing>(pick(track("Kesariya", "Arijit Singh"), emptyList()))
        assertNull(SpotifyMatchOutcome.Missing.song)
    }

    @Test
    fun lengthPicksTheRightCutOverTheFirstRow() {
        val extended = song("ext", "Kesariya", "Arijit Singh", "5:50")
        val single = song("single", "Kesariya", "Arijit Singh", "4:28")
        val outcome = pick(track("Kesariya", "Arijit Singh", 268_000), listOf(extended, single))
        assertEquals(single, assertIs<SpotifyMatchOutcome.Confident>(outcome).song)
    }

    @Test
    fun languageSkipsRowsMarkedAsAnotherLanguage() {
        val tamil = song("ta", "Kesariya (Tamil)", "Arijit Singh")
        val hindi = song("hi", "Kesariya", "Arijit Singh")
        val outcome = pick(track("Kesariya", "Arijit Singh"), listOf(tamil, hindi), language = "Hindi")
        assertEquals(hindi, assertIs<SpotifyMatchOutcome.Confident>(outcome).song)
    }

    @Test
    fun languageFallbackToAnUnacceptedRowIsAGuess() {
        val tamil = song("ta", "Kesariya (Tamil)", "Arijit Singh")
        val other = song("o", "Something Else", "Someone")
        val outcome = pick(track("Kesariya", "Arijit Singh"), listOf(tamil, other), language = "Hindi")
        assertEquals(other, assertIs<SpotifyMatchOutcome.Guessed>(outcome).song)
    }

    @Test
    fun noPreferenceMeansNoLanguageFilter() {
        assertNull(SpotifyImporter.cleanLanguage("No Preference"))
        assertNull(SpotifyImporter.cleanLanguage(" multilingual "))
        assertNull(SpotifyImporter.cleanLanguage("  "))
        assertEquals("Hindi", SpotifyImporter.cleanLanguage(" Hindi "))
    }
}
