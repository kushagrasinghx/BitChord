package com.music.bitchord.data.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ArtistCreditsTest {
    private fun song(
        artist: String = "Lead",
        artistId: String? = null,
        artists: List<ArtistRef> = emptyList(),
    ) = Song(
        videoId = "video",
        title = "Title",
        artist = artist,
        thumbnailUrl = null,
        artistId = artistId,
        artists = artists,
    )

    @Test
    fun keepsEveryCreditedArtistInBylineOrder() {
        val artists = song(
            artist = "A, B & C",
            artistId = "a",
            artists = listOf(
                ArtistRef("A", "a"),
                ArtistRef("B", "b"),
                ArtistRef("C", "c"),
            ),
        ).openableArtists()

        assertEquals(listOf("A", "B", "C"), artists.map { it.name })
        assertEquals(listOf("a", "b", "c"), artists.map { it.browseId })
    }

    @Test
    fun foldsTheLeadIntoACreditListThatAlreadyNamesIt() {
        val artists = song(
            artist = "Lisa",
            artistId = "lisa",
            artists = listOf(ArtistRef("Lisa", "lisa")),
        ).openableArtists()

        assertEquals(listOf(ArtistRef("Lisa", "lisa")), artists)
    }

    @Test
    fun addsTheLeadWhenTheRowListedNoCredits() {
        val artists = song(artist = "Lisa", artistId = "lisa").openableArtists()

        assertEquals(listOf(ArtistRef("Lisa", "lisa")), artists)
    }

    @Test
    fun removesCreditsThatSpellOneArtistDifferently() {
        val artists = song(
            artist = "Beyoncé",
            artistId = "beyonce",
            artists = listOf(
                ArtistRef("Beyonce", "beyonce-1"),
                ArtistRef("BEYONCÉ", "beyonce-2"),
            ),
        ).openableArtists()

        assertEquals(listOf("Beyonce"), artists.map { it.name })
    }

    @Test
    fun leavesOutACreditWithNoChannel() {
        val artists = song(
            artist = "A, B",
            artistId = "a",
            artists = listOf(
                ArtistRef("A", "a"),
                ArtistRef("B"),
            ),
        ).openableArtists()

        assertEquals(listOf(ArtistRef("A", "a")), artists)
    }
}
