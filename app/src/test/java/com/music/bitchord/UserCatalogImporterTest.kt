package com.music.bitchord

import com.music.bitchord.data.catalogs.UserCatalogImporter
import com.music.bitchord.data.catalogs.parseUserCatalog
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserCatalogImporterTest {

    private fun song(title: String, artist: String) = Song(
        videoId = "v:${title.hashCode()}",
        title = title,
        artist = artist,
        thumbnailUrl = null,
    )

    /** Fake shelf: every query returns its title's song, except "Missing". */
    private val shelf: suspend (String, String, String) -> List<Song> = { query, _, _ ->
        val title = query.substringBeforeLast(" ").ifEmpty { query }
        if (title == "Missing") emptyList() else listOf(song(title, "x"))
    }

    @Test
    fun `loose tracks become one playlist named after the catalog`() = runTest {
        val catalog = parseUserCatalog(
            """{"name":"Drives","items":[
               {"title":"One","artist":"A"},{"title":"Two","artist":"B"}]}""",
        ).getOrThrow()
        val saved = mutableMapOf<String, List<Song>>()
        val seen = mutableListOf<Pair<Int, Int>>()
        val report = UserCatalogImporter.import(
            catalog,
            search = shelf,
            savePlaylist = { name, songs ->
                saved[name] = songs
                "catalog:$name"
            },
            onProgress = { done, total -> seen.add(done to total) },
        )
        assertEquals(listOf("Drives"), report.playlistNames)
        assertEquals(listOf("catalog:Drives"), report.savedIds)
        assertEquals(2, report.resolved)
        assertTrue(report.failures.isEmpty())
        assertEquals(listOf("One", "Two"), saved.getValue("Drives").map { it.title })
        assertEquals(listOf(1 to 2, 2 to 2), seen)
    }

    @Test
    fun `playlist entries become their own playlists and failures name indices`() = runTest {
        val catalog = parseUserCatalog(
            """{"name":"Mix","items":[
               {"title":"Hits","tracks":[
                 {"title":"Found","artist":"A"},{"title":"Missing","artist":"B"}]},
               {"title":"Loose","artist":"C"}]}""",
        ).getOrThrow()
        val saved = mutableMapOf<String, List<Song>>()
        val report = UserCatalogImporter.import(
            catalog,
            search = shelf,
            savePlaylist = { name, songs ->
                saved[name] = songs
                "catalog:$name"
            },
        )
        assertEquals(listOf("Hits", "Mix (tracks)"), report.playlistNames)
        assertEquals(2, report.resolved)
        assertEquals(listOf("item 0: track 1: no match for 'Missing' by 'B'"), report.failures)
    }

    @Test
    fun `an addon-only track still matches`() = runTest {
        val catalog = parseUserCatalog(
            """[{"title":"Rare Cut","artist":"Indie Band"}]""",
        ).getOrThrow()
        val addonSong = Song(
            videoId = "addon:cfg123:Rare Cut",
            title = "Rare Cut",
            artist = "Indie Band",
            thumbnailUrl = null,
        )
        val saved = mutableMapOf<String, List<Song>>()
        val report = UserCatalogImporter.import(
            catalog,
            search = { query, _, _ -> if (query.startsWith("Rare Cut")) listOf(addonSong) else emptyList() },
            savePlaylist = { name, songs ->
                saved[name] = songs
                "catalog:$name"
            },
        )
        assertEquals(1, report.resolved)
        assertEquals("addon:cfg123:Rare Cut", saved.getValue("Imported catalog").single().videoId)
    }

    @Test
    fun `nothing resolving fails the import`() = runTest {
        val catalog = parseUserCatalog("""[{"title":"Ghost","artist":"Nobody"}]""").getOrThrow()
        var saved = 0
        val error = runCatching {
            UserCatalogImporter.import(
                catalog,
                search = { _, _, _ -> emptyList() },
                savePlaylist = { _, _ ->
                    saved++
                    "catalog:x"
                },
            )
        }.exceptionOrNull()?.message
        assertEquals("no tracks matched anything playable", error)
        assertEquals(0, saved)
    }
}
