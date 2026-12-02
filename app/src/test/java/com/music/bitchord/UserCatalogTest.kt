package com.music.bitchord

import com.music.bitchord.data.catalogs.parseUserCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserCatalogTest {

    @Test
    fun `track catalog parses`() {
        val catalog = parseUserCatalog(
            """{"name":"Late Night Drives","type":"track","items":[
               {"isrc":"USRC11903813","title":"Late Night","artist":"Some Artist","album":"Small Hours"},
               {"isrc":"GBUM71029604","title":"Another One","artist":"Someone Else"}]}""",
        ).getOrThrow()
        assertEquals("Late Night Drives", catalog.name)
        assertEquals(2, catalog.items.size)
        assertEquals("USRC11903813", catalog.items[0].isrc)
        assertEquals("Small Hours", catalog.items[0].album)
    }

    @Test
    fun `bare array is accepted with a default name`() {
        val catalog = parseUserCatalog(
            """[{"title":"One","artist":"A"},{"title":"Two","artist":"B"}]""",
        ).getOrThrow()
        assertEquals("Imported catalog", catalog.name)
        assertEquals(2, catalog.items.size)
    }

    @Test
    fun `playlist entry carries its own tracks`() {
        val catalog = parseUserCatalog(
            """{"name":"Road Trip","items":[
               {"title":"90s Road Trip","tracks":[
                 {"isrc":"USGF19942501","title":"Smells Like Teen Spirit","artist":"Nirvana"},
                 {"isrc":"GBAAW9500189","title":"Wonderwall","artist":"Oasis"}]}]}""",
        ).getOrThrow()
        assertEquals(1, catalog.items.size)
        val entry = catalog.items[0]
        assertTrue(entry.isPlaylist)
        assertEquals(2, entry.tracks.size)
        assertEquals("Nirvana", entry.tracks[0].artist)
    }

    @Test
    fun `isrc dashes and case are normalised`() {
        val catalog = parseUserCatalog(
            """[{"isrc":"us-rc1-1903813","title":"T","artist":"A"}]""",
        ).getOrThrow()
        assertEquals("USRC11903813", catalog.items[0].isrc)
    }

    @Test
    fun `errors name the item index`() {
        assertEquals(
            "item 1: title required",
            parseUserCatalog("""[{"title":"Ok","artist":"A"},{"artist":"B"}]""")
                .exceptionOrNull()?.message,
        )
        assertEquals(
            "item 0: isrc",
            parseUserCatalog("""[{"isrc":"nope","title":"T","artist":"A"}]""")
                .exceptionOrNull()?.message,
        )
        assertEquals(
            "item 0: track 1: artist required",
            parseUserCatalog(
                """{"name":"P","items":[{"title":"Mix","tracks":[
                   {"title":"T1","artist":"A1"},{"title":"T2"}]}]}""",
            ).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `repeated identifiers collapse to the first`() {
        val catalog = parseUserCatalog(
            """[{"isrc":"USRC11903813","title":"Late Night","artist":"Some Artist"},
                {"isrc":"usrc11903813","title":"Late Night (Remaster)","artist":"Some Artist"},
                {"title":"Other","artist":"Someone"},
                {"title":"Other","artist":"Someone Else's Cover"}]""",
        ).getOrThrow()
        // Same ISRC twice collapses; the two name-only rows differ by artist.
        assertEquals(3, catalog.items.size)
        val nameless = parseUserCatalog(
            """[{"title":"Same","artist":"Band"},{"title":"Same","artist":"Band"}]""",
        ).getOrThrow()
        assertEquals(1, nameless.items.size)
    }

    @Test
    fun `empty and oversized catalogs are refused`() {
        assertTrue(parseUserCatalog("""{"name":"E","items":[]}""").isFailure)
        assertTrue(parseUserCatalog("not json").isFailure)
        val many = (0 until 501).joinToString(",", "[", "]") { """{"title":"T$it","artist":"A$it"}""" }
        assertEquals(
            "too many items (at most 500)",
            parseUserCatalog(many).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `duration stays optional but must be a number`() {
        val ok = parseUserCatalog("""[{"title":"T","artist":"A"}]""").getOrThrow()
        assertNull(ok.items[0].durationMs)
        assertEquals(
            200_000L,
            parseUserCatalog("""[{"title":"T","artist":"A","durationMs":200000}]""")
                .getOrThrow().items[0].durationMs,
        )
        assertEquals(
            "item 0: durationMs must be a number",
            parseUserCatalog("""[{"title":"T","artist":"A","durationMs":"long"}]""")
                .exceptionOrNull()?.message,
        )
    }
}
