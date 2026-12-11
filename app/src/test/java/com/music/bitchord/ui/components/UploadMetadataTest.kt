package com.music.bitchord.ui.components

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadMetadataTest {
    @Test
    fun aDifferentRecordingWithTheSameTitleArtistAndDurationIsNotPreferred() {
        val local = Song("local", "Song", "Artist", null, "3:04", albumName = "Studio")
        val other = local.copy(videoId = "other", albumName = "Live")
        assertFalse(other.matchesLocalMetadata(local))
        assertTrue(local.copy(videoId = "upload", albumName = "studio").matchesLocalMetadata(local))
        assertTrue(local.copy(videoId = "untagged", albumName = null).matchesLocalMetadata(local))
    }
}
