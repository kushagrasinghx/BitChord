package com.music.bitchord.data.spotify

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyLikeSyncTest {

    private fun song(
        title: String = "Espresso",
        artist: String = "Sabrina Carpenter",
        duration: String? = "2:55",
        album: String? = "Short n' Sweet",
    ) = Song(
        videoId = "abcdefghijk",
        title = title,
        artist = artist,
        thumbnailUrl = null,
        durationText = duration,
        albumName = album,
    )

    private fun track(
        id: String,
        title: String = "Espresso",
        artist: String = "Sabrina Carpenter",
        durationMs: Int = 175_000,
        album: String? = "Short n' Sweet",
    ) = SpotifyTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        imageUrl = null,
    )

    @Test
    fun picksTheMatchingRecordingOverACover() {
        val hits = listOf(
            track(id = "cover", artist = "The Cover Band", durationMs = 181_000),
            track(id = "real"),
        )
        assertEquals("real", SpotifyLikeSync.bestSpotifyMatch(song(), hits)?.id)
    }

    @Test
    fun refusesATrackWithADifferentTitle() {
        val hits = listOf(track(id = "other", title = "Please Please Please"))
        assertNull(SpotifyLikeSync.bestSpotifyMatch(song(), hits))
    }

    @Test
    fun emptySearchIsNoMatch() {
        assertNull(SpotifyLikeSync.bestSpotifyMatch(song(), emptyList()))
    }
}
