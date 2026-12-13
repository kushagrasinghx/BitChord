package com.music.bitchord.data

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalMusicSyncMergeTest {

    @Test
    fun `mergeDownloadedAndLocalSongs deduplicates by uri and videoId while keeping downloads first`() {
        val downloads = listOf(
            Song(
                videoId = "yt1",
                title = "Track One",
                artist = "Artist A",
                thumbnailUrl = null,
                localUri = "content://media/1",
            ),
        )
        val local = listOf(
            Song(
                videoId = "yt1",
                title = "Track One (Scanned)",
                artist = "Artist A",
                thumbnailUrl = null,
                localUri = "content://media/1",
            ),
            Song(
                videoId = "local:2",
                title = "Local Only",
                artist = "Artist B",
                thumbnailUrl = null,
                localUri = "content://media/2",
            ),
        )

        val merged = LocalMediaRepository.mergeDownloadedAndLocalSongs(downloads, local)

        assertEquals(2, merged.size)
        assertEquals("Track One", merged[0].title)
        assertEquals("Local Only", merged[1].title)
    }
}
