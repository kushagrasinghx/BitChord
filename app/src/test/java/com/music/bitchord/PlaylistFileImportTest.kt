package com.music.bitchord

import com.music.bitchord.data.importer.ImportedTrack
import com.music.bitchord.data.importer.PlaylistFileException
import com.music.bitchord.data.importer.PlaylistFileParser
import com.music.bitchord.data.importer.PlaylistFileResolver
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistFileImportTest {

    private fun parse(name: String, content: String) = PlaylistFileParser.parse(name, content.toByteArray())

    private fun reasonFor(name: String, content: String) =
        runCatching { parse(name, content) }.exceptionOrNull().let { (it as PlaylistFileException).reason }

    @Test
    fun `csv with video ids keeps quotes, commas and leading hyphens`() {
        val playlist = parse(
            "Good_songs.csv",
            "Title,Artist,Album,YouTube Video ID\n" +
                "\"Mind Over Matter (Reprise)\",\"Young the Giant\",\"\",LpRby_Osyjc\n" +
                "\"Say \"\"hi\"\", then go\",\"s0rrow\",\"\",-ryNfrDCpmI\n",
        )
        assertEquals("Good songs", playlist.name)
        assertEquals(listOf("LpRby_Osyjc", "-ryNfrDCpmI"), playlist.tracks.map { it.videoId })
        assertEquals("Say \"hi\", then go", playlist.tracks[1].title)
        assertNull(playlist.tracks[0].album)
    }

    @Test
    fun `exportify columns are recognised`() {
        val track = parse(
            "liked.csv",
            "Track URI,Track Name,Artist URI(s),Artist Name(s),Album Name,Duration (ms)\n" +
                "spotify:track:abc,Song,spotify:artist:x,Band,Record,215000\n",
        ).tracks.single()
        assertEquals(ImportedTrack("Song", "Band", "Record", null, 215_000), track)
    }

    @Test
    fun `semicolons, a link column and a quoted line break`() {
        val track = parse(
            "list.csv",
            "title;artist;url;duration\n\"Two\nLines\";Band;https://youtu.be/dQw4w9WgXcQ;3:05\n",
        ).tracks.single()
        assertEquals("Two\nLines", track.title)
        assertEquals("dQw4w9WgXcQ", track.videoId)
        assertEquals(185_000, track.durationMs)
    }

    @Test
    fun `m3u names, durations and links`() {
        val playlist = parse(
            "mix.m3u8",
            "#EXTM3U\n#PLAYLIST:Road trip\n#EXTINF:200,Band - Song\n" +
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=x\n/sdcard/Music/Other%20Band - Tune.mp3\n",
        )
        assertEquals("Road trip", playlist.name)
        assertEquals(ImportedTrack("Song", "Band", null, "dQw4w9WgXcQ", 200_000), playlist.tracks[0])
        assertEquals(ImportedTrack("Tune", "Other Band"), playlist.tracks[1])
    }

    @Test
    fun `plain text lines`() {
        val tracks = parse("a.txt", "1. Band - Song\n\nJust a title\nhttps://youtu.be/dQw4w9WgXcQ\n").tracks
        assertEquals(ImportedTrack("Song", "Band"), tracks[0])
        assertEquals(ImportedTrack("Just a title"), tracks[1])
        assertEquals("dQw4w9WgXcQ", tracks[2].videoId)
    }

    @Test
    fun `json, xspf and pls`() {
        val json = parse(
            "a.json",
            """{"name":"J","tracks":[{"title":"Song","artists":[{"name":"A"},{"name":"B"}]}]}""",
        )
        assertEquals("J", json.name)
        assertEquals("A, B", json.tracks.single().artist)

        val xspf = parse(
            "a.xspf",
            "<?xml version=\"1.0\"?><playlist><title>X</title><trackList><track>" +
                "<title>Song &amp; Dance</title><creator>Band</creator></track></trackList></playlist>",
        )
        assertEquals("X", xspf.name)
        assertEquals(ImportedTrack("Song & Dance", "Band"), xspf.tracks.single())

        val pls = parse("a.pls", "[playlist]\nFile1=https://youtu.be/dQw4w9WgXcQ\nTitle1=Band - Song\nLength1=10\n")
        assertEquals(ImportedTrack("Song", "Band", null, "dQw4w9WgXcQ", 10_000), pls.tracks.single())
    }

    @Test
    fun `files with nothing to import are refused`() {
        assertEquals(PlaylistFileException.Reason.UNSUPPORTED, reasonFor("a.xlsx", "PK\u0003\u0004"))
        assertEquals(PlaylistFileException.Reason.EMPTY, reasonFor("a.csv", "Title,Artist\n"))
        assertEquals(PlaylistFileException.Reason.EMPTY, reasonFor("a.txt", "  \n"))
    }

    @Test
    fun `only rows without an id are searched for, and order is kept`() = runBlocking {
        val searched = mutableListOf<String>()
        val result = PlaylistFileResolver.resolve(
            tracks = listOf(
                ImportedTrack("Missing"),
                ImportedTrack("Known", "Band", videoId = "dQw4w9WgXcQ"),
                ImportedTrack("Found"),
            ),
            search = { track ->
                synchronized(searched) { searched += track.title }
                Song("found", track.title, "", null).takeIf { track.title == "Found" }
            },
            lookup = { null },
        )
        assertEquals(listOf("dQw4w9WgXcQ", "found"), result.songs.map { it.videoId })
        assertEquals(listOf("Missing"), result.unmatched.map { it.title })
        assertEquals(listOf("Found", "Missing"), searched.sorted())
    }
}
