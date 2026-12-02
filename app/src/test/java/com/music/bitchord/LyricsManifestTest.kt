package com.music.bitchord

import com.music.bitchord.data.lyrics.LyricsManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsManifestTest {

    @Test
    fun `a full manifest parses`() {
        val doc = LyricsManifest.parseDocument(
            """{"name":"Home server","version":1,"query":"/lyrics","wordTimings":true}""",
        )
        assertEquals("Home server", doc.name)
        assertEquals("/lyrics", doc.query)
        assertTrue(doc.wordTimings)
    }

    @Test
    fun `unsupported versions and missing pieces are refused`() {
        assertTrue(runCatching {
            LyricsManifest.parseDocument("""{"name":"X","version":2,"query":"/l"}""")
        }.isFailure)
        assertTrue(runCatching {
            LyricsManifest.parseDocument("""{"name":"X","version":1}""")
        }.isFailure)
        assertTrue(runCatching { LyricsManifest.parseDocument("not json") }.isFailure)
    }

    @Test
    fun `relative query paths join the manifest url`() {
        assertEquals(
            "https://example.com/lyrics",
            LyricsManifest.resolveQueryBase("https://example.com/lyrics-manifest.json", "/lyrics"),
        )
        assertEquals(
            "https://example.com/lyrics",
            LyricsManifest.resolveQueryBase("https://example.com/lyrics-manifest.json", "lyrics"),
        )
        assertEquals(
            "https://other.example/q",
            LyricsManifest.resolveQueryBase("https://example.com/lyrics-manifest.json", "https://other.example/q"),
        )
    }

    @Test
    fun `query urls carry the lookup`() {
        val url = LyricsManifest.queryUrl("https://example.com/lyrics", "Tum Hi Ho", "Arijit Singh", "Aashiqui 2", 200_000L)
        assertTrue(url.startsWith("https://example.com/lyrics?"))
        assertTrue(url.contains("durationMs=200000"))
        assertTrue(url.contains("title=Tum%20Hi%20Ho"))
    }

    @Test
    fun `json answers become word-timed lines`() {
        val lines = LyricsManifest.parseResponse(
            """{"lines":[
               {"t":12000,"x":"hello world","w":[[12000,"hello"],[12500,"world"]]},
               {"t":18000,"x":"second line"}]}""",
        )!!
        assertEquals(2, lines.size)
        assertEquals("hello world", lines[0].text)
        assertEquals(listOf("hello", "world"), lines[0].words.map { it.text })
        assertEquals(12_500L, lines[0].words[0].endMs)
        assertTrue(lines[0].isWordSynced)
        assertTrue(lines[1].words.isEmpty())
    }

    @Test
    fun `plain lrc answers parse as lrc`() {
        val lines = LyricsManifest.parseResponse("[00:12.00] first line\n[00:20.00] second\n")!!
        assertEquals("first line", lines.first { it.text.isNotEmpty() }.text)
    }

    @Test
    fun `unusable bodies are a miss`() {
        assertNull(LyricsManifest.parseResponse(""))
        assertNull(LyricsManifest.parseResponse("   "))
        assertNull(LyricsManifest.parseResponse("""{"nope":[]}"""))
        assertNull(LyricsManifest.parseResponse("""{"lines":[]}"""))
        assertNull(LyricsManifest.parseResponse("just words, no stamps"))
    }

    @Test
    fun `bad lines drop out, good ones stay`() {
        val lines = LyricsManifest.parseResponse(
            """{"lines":[{"t":-5,"x":"backwards"},{"x":"no time"},{"t":1000,"x":"kept"}]}""",
        )!!
        assertEquals(listOf("kept"), lines.map { it.text })
    }
}
