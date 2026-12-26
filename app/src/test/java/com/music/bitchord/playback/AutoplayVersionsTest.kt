package com.music.bitchord.playback

import com.music.bitchord.data.settings.RecommendationFilter
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoplayVersionsTest {
    private fun song(title: String, artist: String = "Radiohead") =
        Song(videoId = title + artist, title = title, artist = artist, thumbnailUrl = null)

    @Test
    fun prefersAudioAndKeepsGroupOrder() {
        val original = song("Creep")
        val other = song("No Surprises")
        val batch = listOf(
            song("Creep (Live)"), other, song("Creep [한글자막]"),
            song("Creep - Remix"), song("Creep anything here"), original,
        )
        assertEquals(listOf(original, other), groupAutoplayVersions(emptyList(), batch))
        val video = original.copy(isVideo = true, videoId = "video")
        val audio = song("Creep (Audio)")
        assertEquals(listOf(audio), groupAutoplayVersions(emptyList(), listOf(video, audio)))
    }

    @Test
    fun respectsArtistAndWordBoundaries() {
        val keep = listOf(song("Creeping"), song("Creep", "Other"), song("Creep", ""))
        val batch = keep + song("Radiohead - Creep (Acoustic)", "Radiohead - Topic")
        assertEquals(keep, groupAutoplayVersions(listOf(song("Creep")), batch))
    }

    @Test
    fun groupsUnknownLabelsWithoutAnOriginal() {
        val first = song("곡명 (공연)")
        assertEquals(listOf(first), groupAutoplayVersions(emptyList(), listOf(first, song("곡명 — 다른 버전"))))
    }

    @Test
    fun topPicksGroupsDifferentUploadsOnlyWhenEnabled() {
        val first = song("Tangerine", "Greg Shilling").copy(videoId = "album", thumbnailUrl = "blue")
        val second = first.copy(videoId = "single", thumbnailUrl = "black")
        val before = song("Cinnamon Curls", "Tom Misch")
        val after = song("three a.m.", "53 Thieves")
        val station = listOf(before, first, second, after)
        assertEquals(listOf(before, first, after), groupTopPickVersions(station, true))
        assertEquals(station, groupTopPickVersions(station, false))
    }

    @Test
    fun topPicksKeepsOneSingleEditAndPrefersAudioToArtistPrefixedVideo() {
        val single = song("This Side Of Sunshine (Single Edit)", "Butcher Brown")
        val alternate = single.copy(videoId = "alternate", thumbnailUrl = "other")
        val track = song("End of Time", "Olive Jones")
        val video = song("Olive Jones - End of Time (Official Music Video)", "Olive Jones")
            .copy(isVideo = true)
        for (pair in listOf(listOf(track, video), listOf(video, track))) {
            val station = listOf(single, alternate) + pair
            assertEquals(listOf(single, track), groupTopPickVersions(station, true))
            assertEquals(station, groupTopPickVersions(station, false))
        }
    }

    @Test
    fun sharedCreditsAcrossLanguagesAndUploads() {
        val title = "You're Not Saving Me (feat. Olympia Vitalis)"
        val pairs = listOf(
            song(title, "Jackson Homer, Bijoo 및 Triple H Horns") to
                song(title, "Triple H Horns, Jackson Homer 및 Bijoo"),
            song("Got To Be Good", "Gotts Street Park 및 Pip Millett") to
                song("Got To Be Good", "핍 밀렛 및 Gotts Street Park"),
            song("Tidal Wave", "Tom Misch 및 Yussef Dayes") to
                song("Tidal Wave (Live From Malibu)", "Yussef Dayes"),
            song("Not Strong Enough (feat. Brent Smith)", "Apocalyptica") to
                song("Apocalyptica feat. Brent Smith - Not Strong Enough (Official Video)", "Apocalyptica").copy(isVideo = true),
        )
        for ((audio, alternate) in pairs) {
            assertEquals(listOf(audio), groupTopPickVersions(listOf(audio, alternate), true))
            assertEquals(emptyList<Song>(), groupAutoplayVersions(listOf(audio), listOf(alternate)))
            assertEquals(1, groupTopPickVersions(listOf(alternate, audio), true).size)
        }
        val unrelated = song("Tidal Wave", "Another Band")
        assertEquals(listOf(unrelated), groupAutoplayVersions(listOf(pairs[2].first), listOf(unrelated)))
    }

    @Test
    fun filtersStandalonePerformancesIndependentlyOfGrouping() {
        val keep = listOf(song("Live and Let Die"), song("Alive"), song("Live Forever"), song("Tidal Wave"))
        val live = listOf(song("Portrait of Tracy (Live From Malibu)"),
            song("Love Is the Message (Live at Abbey Road Studios) (feat. X)"),
            song("Tidal Wave - LIVE"), song("노래 [라이브]"), song("Another Live in Paris"))
        for (group in listOf(true, false)) {
            assertEquals(keep, groupTopPickVersions(keep + live, group, true))
            assertEquals(emptyList<Song>(), filterStationSongs(emptyList(), live, group, true))
        }
        assertEquals(live, groupTopPickVersions(live, false, false))
    }

    @Test
    fun localizedCreditsUseStableIds() {
        val original = song("Genda (Go Away)", "Alfa Mist").copy(artistId = "UC1")
        val translated = song(original.title, "알파 미스트").copy(isVideo = true,
            artists = listOf(com.music.bitchord.data.model.ArtistRef("알파 미스트", "UC1")))
        val other = song(original.title, "Другой").copy(artistId = "UC2")
        assertEquals(listOf(original, other), groupAutoplayVersions(emptyList(), listOf(translated, original, other)))
        assertEquals(emptyList<Song>(), groupAutoplayVersions(listOf(original), listOf(translated)))
        val sameAlbum = listOf(original.copy(artistId = null, albumId = "MPRE1"),
            translated.copy(artists = emptyList(), albumId = "MPRE1"))
        assertEquals(sameAlbum.take(1), groupTopPickVersions(sameAlbum, true))
        assertEquals(sameAlbum, groupTopPickVersions(sameAlbum, false))
    }

    @Test fun recommendationModes() {
        val unknown = song("Song")
        val official = song("Song (Audio)").copy(isArtTrack = true)
        val live = song("Bird (Live)").copy(isArtTrack = true)
        val video = song("Film").copy(isVideo = true)
        val other = song("Unknown")
        val all = listOf(unknown, official, live, video, other)
        fun result(mode: RecommendationFilter) = filterStationSongs(emptyList(), all, mode)
        assertEquals(all, result(RecommendationFilter.OFF))
        assertEquals(listOf(unknown, live, video, other), result(RecommendationFilter.GROUP))
        assertEquals(listOf(official, live, other), result(RecommendationFilter.PREFER))
        assertEquals(listOf(official), result(RecommendationFilter.STRICT))
        assertEquals(emptyList<Song>(), filterStationSongs(listOf(unknown), all, RecommendationFilter.STRICT))
    }

    @Test fun migrateFilters() {
        assertEquals(RecommendationFilter.OFF, RecommendationFilter.restore(null, false, false))
        assertEquals(RecommendationFilter.GROUP, RecommendationFilter.restore(null, true, false))
        assertEquals(RecommendationFilter.STRICT, RecommendationFilter.restore(null, true, true))
        assertEquals(RecommendationFilter.PREFER, RecommendationFilter.restore("PREFER", true, true))
    }
}
