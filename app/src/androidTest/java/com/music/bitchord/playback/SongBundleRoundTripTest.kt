package com.music.bitchord.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A song survives the trips the session makes it take: into a command's Bundle and back,
 * and into a MediaItem's extras and back. Each value has to come out with the type its
 * reader asks for; a String put where an Int is read comes back as the reader's default.
 */
@RunWith(AndroidJUnit4::class)
class SongBundleRoundTripTest {

    private val full = Song(
        videoId = "vid123",
        title = "Title",
        artist = "Artist",
        thumbnailUrl = "https://example.invalid/t.jpg",
        durationText = "3:21",
        artistId = "UCartist",
        artists = listOf(ArtistRef("Artist", "UCartist"), ArtistRef("Feature", null)),
        albumId = "MPREb_album",
        albumName = "Album",
        isVideo = true,
        isVideoOrigin = true,
        setVideoId = "set1",
        queueTier = QueueTier.USER_QUEUE,
        queueEntryId = "entry-1",
        radioName = "Radio",
        localUri = "content://media/1",
        downloadFormat = "opus",
        localPath = "/sdcard/x.opus",
        sourceQuality = "HIGH",
        isExplicit = true,
        playbackSource = "Home",
        playbackSourceType = PlaybackSourceType.SEARCH,
        playbackSourceId = "src-1",
    )

    private val bare = Song(videoId = "vid9", title = "T", artist = "A", thumbnailUrl = null)

    /** What a command bundle carries: everything above except the fields it never sent. */
    private fun Song.carriedByBundle() = copy(isExplicit = isExplicit ?: false)

    @Test
    fun aFullSongSurvivesItsCommandBundle() {
        assertEquals(full.carriedByBundle(), songFromBundle(full.toSongBundle()))
    }

    @Test
    fun aBareSongSurvivesItsCommandBundle() {
        assertEquals(bare.carriedByBundle(), songFromBundle(bare.toSongBundle()))
    }

    @Test
    fun aSongSurvivesItsMediaItemExtras() {
        val back = full.toMediaItem().toSong()
        assertEquals(full.queueTier, back.queueTier)
        assertEquals(full.queueEntryId, back.queueEntryId)
        assertEquals(full.radioName, back.radioName)
        assertEquals(full.playbackSource, back.playbackSource)
        assertEquals(full.playbackSourceType, back.playbackSourceType)
        assertEquals(full.playbackSourceId, back.playbackSourceId)
        assertEquals(full.localPath, back.localPath)
        assertEquals(full.durationText, back.durationText)
    }
}
