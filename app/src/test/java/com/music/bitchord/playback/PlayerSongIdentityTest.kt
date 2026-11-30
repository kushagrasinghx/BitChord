package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The player menu decides whether a track has a download to delete by looking
 * its `videoId` up in the download record. The player only ever sees a [Song]
 * that has been through a [androidx.media3.common.MediaItem], so an id dropped
 * or replaced on that trip would hide the Delete row for exactly the tracks the
 * Downloads page offers it on.
 */
class PlayerSongIdentityTest {

    @Test
    fun `a queued song keeps the id the download record is keyed by`() {
        val song = Song(
            videoId = "abc123",
            title = "Track",
            artist = "Artist",
            thumbnailUrl = null,
        )

        assertEquals(song.videoId, song.toMediaItem().toSong().videoId)
    }
}
