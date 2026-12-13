package com.music.bitchord.data.playlist

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistM3uExporterTest {

    @Test
    fun `parseDurationSeconds handles mm ss, hh mm ss, and invalid inputs`() {
        assertEquals(215, PlaylistM3uExporter.parseDurationSeconds("3:35"))
        assertEquals(3723, PlaylistM3uExporter.parseDurationSeconds("1:02:03"))
        assertEquals(-1, PlaylistM3uExporter.parseDurationSeconds(null))
        assertEquals(-1, PlaylistM3uExporter.parseDurationSeconds("live"))
        assertEquals(-1, PlaylistM3uExporter.parseDurationSeconds("1:2:3:4"))
    }

    @Test
    fun `formatM3u8 writes EXTM3U header, playlist tag, EXTINF and locations`() {
        val songs = listOf(
            Song(
                videoId = "abc123",
                title = "Night\nDrive",
                artist = "Kavinsky",
                thumbnailUrl = null,
                durationText = "4:18",
            ),
            Song(
                videoId = "local:9",
                title = "Local Track",
                artist = "",
                thumbnailUrl = null,
                durationText = null,
                localUri = "content://media/external/audio/media/9",
            ),
        )

        val output = PlaylistM3uExporter.formatM3u8("Road Trip", songs)
        val expected = """
            |#EXTM3U
            |#PLAYLIST:Road Trip
            |#EXTINF:258,Kavinsky - Night Drive
            |https://music.youtube.com/watch?v=abc123
            |#EXTINF:-1,Local Track
            |content://media/external/audio/media/9
            |
        """.trimMargin()

        assertEquals(expected, output)
    }

    @Test
    fun `suggestedFileName strips illegal filename characters`() {
        assertEquals("My_Mix_2026.m3u8", PlaylistM3uExporter.suggestedFileName("My/Mix:2026"))
        assertEquals("playlist.m3u8", PlaylistM3uExporter.suggestedFileName("   "))
    }
}
