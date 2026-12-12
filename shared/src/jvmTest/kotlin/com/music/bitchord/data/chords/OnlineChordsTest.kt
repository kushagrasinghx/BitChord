package com.music.azmusic.data.chords

import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFails

class OnlineChordsTest {
    private fun page(data: String): String {
        val json = """{"store":{"page":{"data":$data}}}"""
        return "<div class=\"js-store\" data-content=\"${json.replace("&", "&amp;").replace("\"", "&quot;")}\"></div>"
    }
    @Test fun filtersOtherTabTypesAndUntrustedLinks() {
        val html = page("""{"results":[
            {"type":"Chords","song_name":"Song","artist_name":"Artist","version":2,"tab_url":"https://tabs.ultimate-guitar.com/tab/artist/song-chords-1"},
            {"type":"Tabs","tab_url":"https://tabs.ultimate-guitar.com/tab/artist/song-tabs-2"},
            {"type":"Chords","tab_url":"https://evil.example/tab/artist/song-chords-1"}
        ]}""")
        val results = parseChordSearch(html)
        assertEquals(1, results.size)
        assertEquals("Song", results.single().title)
        assertEquals("2", results.single().version)
    }
    @Test fun convertsPublicChordMarkup() {
        assertEquals("[C]Hello [Am]world", parseChordPage(page(
            """{"tab_view":{"wiki_tab":{"content":"[tab][ch]C[/ch]Hello [ch]Am[/ch]world[/tab]"}}}"""
        )))
    }
    @Test fun exactTitleAndArtistRequiredForAutomaticSelection() {
        val version = ChordVersion("My Song", "Artist", "1", "https://tabs.ultimate-guitar.com/tab/artist/my-song-chords-1")
        assertEquals(version, bestChordMatch(listOf(version), "MY SONG!", "artist"))
        assertNull(bestChordMatch(listOf(version), "My Song", "Other artist"))
        assertNull(bestChordMatch(listOf(version), "Other Song", "Artist"))
        assertNull(bestChordMatch(listOf(version), "My Song", ""))
    }
    @Test fun rejectsUnsafeUrlsAndMissingPages() {
        assertFalse(isChordPage("http://tabs.ultimate-guitar.com/tab/abc"))
        assertFalse(isChordPage("https://tabs.ultimate-guitar.com.evil.example/tab/abc"))
        assertFalse(isChordPage("https://tabs.ultimate-guitar.com/search.php"))
        assertFails { parseChordPage("<html>Access denied</html>") }
    }
    @Test fun emptySearchIsNotAnError() {
        assertEquals(emptyList(), parseChordSearch(page("""{"results":[]}""")))
    }

    @Test fun parsesChordtelaResultsWithAttribution() {
        val html = """<h2 class="post-title"><a href="/2026/01/artist-song.html">Kunci Gitar Artist - Song</a></h2>"""
        val result = parseIndonesianChordSearch(html, ChordSource.CHORDTELA).single()
        assertEquals("Song", result.title)
        assertEquals("Artist", result.artist)
        assertEquals(ChordSource.CHORDTELA, result.source)
        assertEquals("https://www.chordtela.com/2026/01/artist-song.html", result.url)
    }
    @Test fun parsesChordIndonesiaAndRejectsAdLinks() {
        val html = """<h2 class="entry-title"><a href="https://www.chordindonesia.com/artist-song.html">Artist - Song</a></h2>
            <h2 class="entry-title"><a href="https://evil.example/song.html">Ad</a></h2>"""
        assertEquals(1, parseIndonesianChordSearch(html, ChordSource.CHORD_INDONESIA).size)
    }
    @Test fun preservesChordChartLinesAndStripsScripts() {
        val html = """<div class="entry-content"><pre>C  Am<br>Sing a song<br>F  G/B<script>evil()</script></pre></div>"""
        assertEquals("[C]  [Am]\nSing a song\n[F]  [G/B]", parseIndonesianChordPage(html, ChordSource.CHORD_INDONESIA))
        assertEquals("[Verse]\n[C] [G]\nCome home", bracketChordLines("[Verse]\nC G\nCome home"))
    }
    @Test fun doesNotTreatChallengesAsEmptySearches() {
        assertFails { parseIndonesianChordSearch("<html>Verify you are human</html>", ChordSource.CHORDTELA) }
        assertEquals(emptyList(), parseIndonesianChordSearch("""<div class="no-results">Not found</div>""", ChordSource.CHORD_INDONESIA))
    }
    @Test fun sourceAndPageHostMustMatch() {
        assertFalse(isChordPage("https://www.chordtela.com/song.html", ChordSource.CHORD_INDONESIA))
        assertFalse(isChordPage("https://www.chordtela.com.evil.example/song.html", ChordSource.CHORDTELA))
        assertFalse(isChordPage("https://www.chordtela.com/song.html?redirect=evil", ChordSource.CHORDTELA))
    }
    @Test fun parsesTelaboxContainerWithoutPostBodyAncestor() {
        val html = """<div class="telabox"><pre>C  G<br>Song lyrics</pre></div>"""
        assertEquals("[C]  [G]\nSong lyrics", parseIndonesianChordPage(html, ChordSource.CHORDTELA))
    }
    @Test fun redirectGuardAllowsOnlyKnownSecureProviderOrigins() {
        assertTrue(isAllowedChordRequest("https://www.chordtela.com/search?q=song".toHttpUrl()))
        assertTrue(isAllowedChordRequest("https://tabs.ultimate-guitar.com/tab/a/song-1".toHttpUrl()))
        assertFalse(isAllowedChordRequest("https://evil.example/".toHttpUrl()))
        assertFalse(isAllowedChordRequest("https://www.chordtela.com.evil.example/".toHttpUrl()))
        assertFalse(isAllowedChordRequest("http://www.chordtela.com/".toHttpUrl()))
        assertFalse(isAllowedChordRequest("https://www.chordtela.com:444/".toHttpUrl()))
        assertFalse(isAllowedChordRequest("https://user:secret@www.chordtela.com/".toHttpUrl()))
    }
    @Test fun matchesCleanMetadataWithoutLosingRecordingVariants() {
        val version = ChordVersion("Song", "Artist", "1", "https://tabs.ultimate-guitar.com/tab/a/song-1")
        assertEquals(version, bestChordMatch(listOf(version), "Song (Official Video)", "Artist - Topic"))
        assertNull(bestChordMatch(listOf(version), "Song (Acoustic)", "Artist"))
        assertNull(bestChordMatch(listOf(version), "Song (Live)", "Artist"))
    }
}
