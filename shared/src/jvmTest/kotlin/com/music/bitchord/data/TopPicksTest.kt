package com.music.bitchord.data

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPick
import com.music.bitchord.data.model.TopPickKind
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TopPicksTest {

    private fun song(title: String, artist: ArtistRef, id: String = "v-$title") = Song(
        videoId = id,
        title = title,
        artist = artist.name,
        thumbnailUrl = null,
        artists = listOf(artist),
    )

    @Test
    fun rankingBlendsHistoryLocalChartAndLearnedAffinity() {
        val ranked = TopPicks.rankArtists(
            history = listOf(
                song("one", ArtistRef("Recent", "UC_recent")),
                song("two", ArtistRef("Older", "UC_older")),
            ),
            local = listOf(ArtistRef("Favourite", "UC_favourite")),
            affinity = mapOf("UC_older" to 100.0),
        )
        val names = ranked.map { it.name }
        // The long memory lifts an artist that only just missed the history.
        assertEquals("Older", names.first())
        assertTrue("Recent" in names)
        assertTrue("Favourite" in names)
    }

    @Test
    fun rankingIgnoresChannelsThatAreNotArtistsAndVariousArtists() {
        val ranked = TopPicks.rankArtists(
            history = listOf(
                song("one", ArtistRef("Various Artists", "UC_various")),
                song("two", ArtistRef("Real", "UC_real")),
                song("three", ArtistRef("No channel", "playlist:123")),
            ),
            local = emptyList(),
        )
        assertEquals(listOf("Real"), ranked.map { it.name })
    }

    @Test
    fun rotationPrefersArtistsTheLastRowDidNotShow() {
        val ranked = (1..6).map { ArtistRef("Artist $it", "UC_$it") }
        val recent = setOf("UC_1", "UC_2", "UC_3")
        val picked = TopPicks.selectArtists(ranked, 3, recent, Random(7))
        assertEquals(3, picked.size)
        assertEquals(3, picked.distinctBy { it.browseId }.size)
        assertTrue(picked.none { it.browseId in recent })
    }

    @Test
    fun rotationFallsBackToFamiliarNamesWhenThereAreTooFewFreshOnes() {
        val ranked = listOf(
            ArtistRef("Fresh", "UC_fresh"),
            ArtistRef("Shown", "UC_shown"),
            ArtistRef("Also shown", "UC_also"),
        )
        val picked = TopPicks.selectArtists(ranked, 3, setOf("UC_shown", "UC_also"), Random(2))
        assertEquals(3, picked.size)
        assertEquals("Fresh", picked.first().name)
        assertEquals(3, picked.distinctBy { it.browseId }.size)
    }

    @Test
    fun affinityDecaysAndLearnsFromHistoryAndPlayCounts() {
        val local = TopPicks.LocalTaste(
            artists = listOf(ArtistRef("Local", "UC_local"), ArtistRef("Small", "UC_small")),
            artistPlays = mapOf("UC_local" to 20, "UC_small" to 1),
        )
        val next = TopPicks.updateAffinity(
            previous = mapOf("UC_old" to 10.0),
            history = listOf(song("played", ArtistRef("Played", "UC_played"))),
            local = local,
        )
        // Yesterday decays but survives a build where the artist isn't heard.
        assertEquals(6.0, next.getValue("UC_old"), 0.001)
        // Today's history and chart both add.
        assertTrue(next.getValue("UC_played") >= 1.0)
        assertTrue(next.getValue("UC_local") > next.getValue("UC_small"))
    }

    @Test
    fun twoBuildsInARowDoNotRepeatArtistsWhileThePoolHasFreshOnes() {
        val ranked = (1..8).map { ArtistRef("Artist $it", "UC_$it") }
        val first = TopPicks.selectArtists(ranked, 3, emptySet(), Random(1))
        val shown = first.mapNotNull { it.browseId }.toSet()
        val second = TopPicks.selectArtists(ranked, 3, shown, Random(1))
        assertTrue(second.none { it.browseId in shown })
    }

    @Test
    fun oneCardPerArtistKeepsTheFirstAndDropsLaterNamesBothCapitalisations() {
        fun pick(kind: TopPickKind, artist: String?) = TopPick(kind = kind, artistName = artist)
        val cards = listOf(
            pick(TopPickKind.ARTIST_AND_SIMILAR, "Adele"),
            pick(TopPickKind.NEW_RELEASE_MIX, null),
            pick(TopPickKind.FEATURED_ARTIST, " adele "),
            pick(TopPickKind.MOOD, null),
            pick(TopPickKind.ARTIST_AND_SIMILAR, "Coldplay"),
        )
        val kept = TopPicks.onePerArtist(cards)
        assertEquals(listOf("Adele", null, null, "Coldplay"), kept.map { it.artistName })
    }

    @Test
    fun theLeadArtistNeverComesBackAsAnotherCard() {
        fun pick(kind: TopPickKind, artist: String?) = TopPick(kind = kind, artistName = artist)
        val kept = TopPicks.onePerArtist(
            cards = listOf(
                pick(TopPickKind.ARTIST_AND_SIMILAR, "Adele"),
                pick(TopPickKind.MOOD, null),
                pick(TopPickKind.ARTIST_AND_SIMILAR, "Coldplay"),
            ),
            preUsed = setOf("adele"),
        )
        assertEquals(listOf(null, "Coldplay"), kept.map { it.artistName })
    }
}
