package com.music.bitchord.download

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedSongMetadataTest {
    @Test
    fun `saved explicit status survives serialization and offline song reconstruction`() {
        for (isExplicit in listOf(true, false, null)) {
            val metadata = SavedSongMetadata(
                videoId = "song",
                title = "Song",
                artist = "Artist",
                uri = "file:///song.webm",
                isExplicit = isExplicit,
            )
            val restored = Json.decodeFromString<SavedSongMetadata>(Json.encodeToString(metadata))

            assertEquals(isExplicit, restored.toSong().isExplicit)
            assertEquals(isExplicit, restored.toSong(videoId = "collection-alias").isExplicit)
        }
    }

    @Test
    fun `older downloads without an explicit flag retain unknown status`() {
        val metadata = Json.decodeFromString<SavedSongMetadata>(
            """{"videoId":"song","title":"Song","artist":"Artist","uri":"file:///song.webm"}""",
        )

        assertNull(metadata.toSong().isExplicit)
    }
}
