package com.music.azmusic.data.chords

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
}
