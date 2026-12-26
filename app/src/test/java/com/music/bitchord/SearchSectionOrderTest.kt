package com.music.bitchord

import com.music.bitchord.data.model.SearchSectionKind
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSectionOrderTest {
    @Test
    fun restoreKeepsEverySectionOnce() {
        assertEquals(SearchSectionKind.entries, SearchSectionKind.restore(null))
        val expected = listOf("ARTISTS", "ALBUMS", "SONGS", "PLAYLISTS", "MORE")
        assertEquals(expected, SearchSectionKind.restore("ARTISTS,ALBUMS,UNKNOWN,ARTISTS").map { it.name })
        assertEquals(expected, SearchSectionKind.restore(expected.joinToString(",")).map { it.name })
    }
}
