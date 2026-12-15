package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackMatcherAccentsTest {
    private fun song(
        title: String,
        artist: String,
        album: String? = null,
        duration: String? = null,
        id: String = "x",
    ) = Song(videoId = id, title = title, artist = artist, thumbnailUrl = null, albumName = album, durationText = duration)

    @Test
    fun conflictingRegionalLanguageTagsAreRejected() {
        val tamil = song(
            title = "Odiyamma (From \"Hi Nanna\") [TAMIL]",
            artist = "Dhruv Vikram, Shruti Haasan",
            album = "Odiyamma (From \"Hi Nanna\") [TAMIL]",
            duration = "3:15",
            id = "ta",
        )
        val telugu = song(
            title = "Odiyamma (From \"Hi Nanna\") [TELUGU]",
            artist = "Dhruv Vikram, Shruti Haasan",
            album = "Odiyamma (From \"Hi Nanna\") [TELUGU]",
            duration = "3:15",
            id = "te",
        )
        val target = TrackMatcher.Target(
            title = "Odiyamma (From \"Hi Nanna\") [TELUGU]",
            artist = "Dhruv Vikram, Shruti Haasan",
            durationSec = 195,
            album = "Hi Nanna (Telugu)",
        )
        assertNull(TrackMatcher.score(tamil, target))
        assertEquals(telugu, TrackMatcher.best(listOf(tamil, telugu), target))

        val malayalamAlbum = song(
            title = "Idhe Idhe",
            artist = "Hesham Abdul Wahab",
            album = "Hi Nanna (Malayalam)",
            duration = "3:35",
            id = "ml",
        )
        val teluguAlbum = song(
            title = "Idhe Idhe",
            artist = "Hesham Abdul Wahab",
            album = "Hi Nanna (Telugu)",
            duration = "3:35",
            id = "te2",
        )
        val hiNannaTelugu = TrackMatcher.Target(
            title = "Idhe Idhe",
            artist = "Hesham Abdul Wahab",
            durationSec = 215,
            album = "Hi Nanna (Telugu)",
        )
        assertNull(TrackMatcher.score(malayalamAlbum, hiNannaTelugu))
        assertEquals(teluguAlbum, TrackMatcher.best(listOf(malayalamAlbum, teluguAlbum), hiNannaTelugu))
    }

    @Test
    fun fullerArtistOverlapAndTopicCleanupBreakTies() {
        val kaviraj = song(
            title = "Idhe Idhe (From \"Hi Nanna\")",
            artist = "Hesham Abdul Wahab, Kaviraj",
            album = "Idhe Idhe (From \"Hi Nanna\")",
            duration = "3:35",
            id = "kaviraj",
        )
        val krishnaKanth = song(
            title = "Idhe Idhe (From \"Hi Nanna\")",
            artist = "Hesham Abdul Wahab, Krishna Kanth",
            album = "Idhe Idhe (From \"Hi Nanna\")",
            duration = "3:35",
            id = "krishna",
        )
        val target = TrackMatcher.Target(
            title = "Idhe Idhe (From \"Hi Nanna\")",
            artist = "Hesham Abdul Wahab, Krishna Kanth, Sid Sriram",
            durationSec = 215,
            album = "Idhe Idhe (From \"Hi Nanna\")",
        )
        assertEquals(krishnaKanth, TrackMatcher.best(listOf(kaviraj, krishnaKanth), target))
        assertEquals("billie eilish", TrackMatcher.primaryArtist("Billie Eilish - Topic"))
    }

    @Test
    fun aTurkishTitleMatchesItsUnaccentedUpload() {
        assertTrue(TrackMatcher.matches(song("Simarik", "Tarkan"), "Şımarık", "Tarkan"))
        assertTrue(TrackMatcher.matches(song("Şımarık", "Tarkan"), "Simarik", "Tarkan"))
    }

    @Test
    fun anAccentedArtistMatchesItsUnaccentedSpelling() {
        assertTrue(TrackMatcher.matches(song("Nilüfer", "Muslum Gurses"), "Nilüfer", "Müslüm Gürses"))
    }

    @Test
    fun aDifferentTitleStillDoesNotMatch() {
        assertFalse(TrackMatcher.matches(song("Kuzu Kuzu", "Tarkan"), "Şımarık", "Tarkan"))
    }

    @Test
    fun otherScriptsKeepTheirMarks() {
        // Hindi vowel signs are combining marks; they tell these two words apart.
        assertTrue(TrackMatcher.foldLatin("दिल") != TrackMatcher.foldLatin("दल"))
    }

    @Test
    fun aCjkTitlesAccentedRomanizationStillFilesTheUpload() {
        // The bracketed romaji is compared with the other title's (folded) core.
        val cjk = TrackMatcher.parseTitle("東京 (Tōkyō)")
        val latin = TrackMatcher.parseTitle("Tōkyō")
        assertTrue(TrackMatcher.isTranslationMatch(cjk, latin))
        assertTrue(TrackMatcher.isTranslationMatch(latin, cjk))
    }
}
