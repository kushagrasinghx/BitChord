package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeFeedPolicyTest {
    private fun track(id: String, title: String = "Track $id", isVideo: Boolean = false) = ShelfItem(
        title = title,
        subtitle = "Artist $id",
        thumbnailUrl = null,
        videoId = id,
        browseId = null,
        isVideo = isVideo,
    )

    @Test
    fun `zen mode strips video, raw trending, new releases, and moods while keeping personal and language shelves`() {
        val shelves = listOf(
            HomeShelf("Recents", listOf(track("1")), layout = ShelfLayout.LIST),
            HomeShelf("Hindi Recommendations", listOf(track("2")), layout = ShelfLayout.LIST),
            HomeShelf("Trending in India · Hindi", listOf(track("3")), layout = ShelfLayout.LIST),
            HomeShelf("Albums & singles", listOf(track("4")), layout = ShelfLayout.CARDS),
            HomeShelf("Music videos", listOf(track("5", isVideo = true)), layout = ShelfLayout.VIDEO),
            HomeShelf("Trending", listOf(track("6")), layout = ShelfLayout.LIST),
            HomeShelf("Moods & genres", listOf(track("7")), layout = ShelfLayout.CARDS),
            HomeShelf("Mixed for you", listOf(track("8"), track("9", isVideo = true)), layout = ShelfLayout.CARDS),
        )

        val filtered = HomeFeedPolicy.filterShelves(
            shelves,
            HomeFeedFilterConfig(zenMode = true, replaceRawTrendingWithLanguageTrending = true),
        )

        assertEquals(
            listOf("Recents", "Hindi Recommendations", "Trending in India · Hindi", "Mixed for you"),
            filtered.map { it.title },
        )
        assertEquals(listOf("8"), filtered.last().items.map { it.videoId })
    }

    @Test
    fun `language trending replaces raw generic trending without hiding curated india trending`() {
        val shelves = listOf(
            HomeShelf("Recents", listOf(track("1")), layout = ShelfLayout.LIST),
            HomeShelf("Trending", listOf(track("2")), layout = ShelfLayout.LIST),
            HomeShelf("Trending in India · Tamil", listOf(track("3")), layout = ShelfLayout.LIST),
        )

        val filtered = HomeFeedPolicy.filterShelves(
            shelves,
            HomeFeedFilterConfig(replaceRawTrendingWithLanguageTrending = true),
        )

        assertEquals(listOf("Recents", "Trending in India · Tamil"), filtered.map { it.title })
    }

    @Test
    fun `insertLanguageShelves places curated shelves right after Recents and replaces old ones`() {
        val existing = listOf(
            HomeShelf("Recents", listOf(track("1")), layout = ShelfLayout.LIST),
            HomeShelf("Tamil Recommendations", listOf(track("old")), layout = ShelfLayout.LIST),
            HomeShelf("Listen again", listOf(track("2")), layout = ShelfLayout.LIST),
        )
        val fresh = listOf(
            HomeShelf("Hindi Recommendations", listOf(track("3")), layout = ShelfLayout.LIST),
            HomeShelf("Trending in India · Hindi", listOf(track("4")), layout = ShelfLayout.LIST),
        )

        val merged = HomeFeedPolicy.insertLanguageShelves(existing, fresh)
        assertEquals(
            listOf("Recents", "Hindi Recommendations", "Trending in India · Hindi", "Listen again"),
            merged.map { it.title },
        )
        assertEquals(listOf("Recents", "Listen again"), HomeFeedPolicy.removeLanguageShelves(merged).map { it.title })
    }

    @Test
    fun `supplement browse ids are skipped in zen mode`() {
        val zen = HomeFeedFilterConfig(zenMode = true)
        assertFalse(HomeFeedPolicy.shouldFetchSupplementBrowseId("FEmusic_new_releases", zen))
        assertFalse(HomeFeedPolicy.shouldFetchSupplementBrowseId("FEmusic_explore", zen))
        assertTrue(HomeFeedPolicy.shouldFetchSupplementBrowseId("FEmusic_new_releases", HomeFeedFilterConfig()))
    }

    @Test
    fun `language csv round trip and song interleaving dedupes across languages`() {
        val parsed = MusicLanguage.parseCsv("hi, ta, invalid, hi, en")
        assertEquals(listOf(MusicLanguage.HINDI, MusicLanguage.TAMIL, MusicLanguage.ENGLISH), parsed)
        assertEquals("hi,ta,en", MusicLanguage.toCsv(parsed))

        val interleaved = LanguageRecommendations.interleaveDistinctSongs(
            listOf(
                listOf(
                    Song("v1", "Song One", "Artist A", null),
                    Song("v2", "Song Two", "Artist B", null),
                ),
                listOf(
                    Song("v1-dup", "Song One", "Artist A", null),
                    Song("v3", "Song Three", "Artist C", null),
                ),
            ),
        )
        assertEquals(listOf("v1", "v3", "v2"), interleaved.map { it.videoId })
        assertTrue(HomeFeedPolicy.isNoisyTitle("Movie Title Announcement (Promo)"))
        assertFalse(HomeFeedPolicy.isNoisyTitle("Ennamo Yeadho"))
    }
}
