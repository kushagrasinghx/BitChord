package com.music.bitchord.data.listenbrainz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parsing checks against responses recorded from api.listenbrainz.org. */
class ListenBrainzJspfTest {

    private fun resource(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/listenbrainz/$name")) { "missing $name" }
            .bufferedReader().use { it.readText() }

    @Test
    fun userPlaylistPageKeepsOrderCountsAndSourcePatch() {
        val page = ListenBrainzJspf.parsePlaylistsPage(resource("playlists.json"), LbPlaylistKind.USER)
        assertEquals(105, page.total)
        assertEquals(3, page.count)
        assertEquals(0, page.offset)
        assertEquals(3, page.playlists.size)

        val first = page.playlists[0]
        assertEquals("8357d30f-beac-4639-bdf3-b969d3a5c424", first.mbid)
        assertEquals("Copy of Daily Jams for rob, 2025-09-19 Fri", first.title)
        assertEquals("rob", first.creator)
        assertEquals("daily-jams", first.sourcePatch)
        assertFalse(first.isYearInMusic)
        assertFalse(first.isMadeForYou, "a user copy is not a generated playlist")
        assertFalse(first.isUserCreated, "a copied Daily Jams carries a source patch")

        val authored = page.playlists[1]
        assertEquals("Great daily jams!", authored.title)
        assertNull(authored.sourcePatch)
        assertNull(authored.createdFor)
        assertTrue(authored.isUserCreated)
        assertFalse(authored.isMadeForYou)
    }

    @Test
    fun createdForPageMarksGeneratedPlaylists() {
        val page = ListenBrainzJspf.parsePlaylistsPage(resource("createdfor.json"), LbPlaylistKind.CREATED_FOR)
        assertEquals(3, page.playlists.size)
        val first = page.playlists[0]
        assertEquals("rob", first.createdFor)
        assertEquals("troi-bot", first.creator)
        assertEquals("daily-jams", first.sourcePatch)
        assertTrue(first.isMadeForYou)
        assertFalse(first.isUserCreated)
        assertTrue(first.title.startsWith("Daily Jams for rob"))
    }

    @Test
    fun yearInMusicIsNotMadeForYou() {
        val yim = LbPlaylistSummary(
            mbid = "00000000-0000-0000-0000-000000000000",
            title = "Top Discoveries of 2025 for rob",
            creator = "listenbrainz",
            annotation = "",
            kind = LbPlaylistKind.CREATED_FOR,
            sourcePatch = "top-discoveries-of-2025",
            createdFor = "rob",
            isPublic = true,
            date = "2025-12-01T00:00:00Z",
            lastModified = null,
            copiedFromDeleted = false,
            trackCount = 10,
        )
        assertTrue(yim.isYearInMusic)
        assertFalse(yim.isMadeForYou)
        assertTrue(yim.copy(sourcePatch = "top-missed-recordings-of-2025").isYearInMusic)
    }

    @Test
    fun fullPlaylistReadsTracksAndCoverArt() {
        val detail = assertNotNull(ListenBrainzJspf.parsePlaylist(resource("playlist.json")))
        assertEquals("8357d30f-beac-4639-bdf3-b969d3a5c424", detail.summary.mbid)
        assertEquals(50, detail.tracks.size)
        assertEquals(50, detail.summary.trackCount)

        val track = detail.tracks[0]
        assertEquals("Indoor Kid", track.title)
        assertEquals("Sløtface", track.artist)
        assertEquals("AWAKE/ASLEEP", track.album)
        assertEquals(170000, track.durationMs)
        assertEquals("273c17b3-9e39-4dd4-bea7-ecaad28202e7", track.recordingMbid)
        assertEquals("1ae28889-7c6e-47f6-b50e-6440e293b5a3", track.caaReleaseMbid)
        assertEquals(
            "https://coverartarchive.org/release/1ae28889-7c6e-47f6-b50e-6440e293b5a3/front-250",
            ListenBrainzJspf.coverArtUrl(track.caaReleaseMbid),
        )
    }

    @Test
    fun noMetadataResponseYieldsNoTracks() {
        val detail = assertNotNull(ListenBrainzJspf.parsePlaylist(resource("playlist_no_metadata.json")))
        assertEquals("Copy of Daily Jams for rob, 2025-09-19 Fri", detail.summary.title)
        assertTrue(detail.tracks.isEmpty(), "tracks without titles cannot be shown or matched")
    }

    @Test
    fun validateTokenReadsUserName() {
        assertEquals(
            "rob",
            ListenBrainzJspf.parseValidatedUsername("""{"code":200,"message":"Token is valid.","valid":true,"user_name":"rob"}"""),
        )
        assertNull(ListenBrainzJspf.parseValidatedUsername("""{"code":400,"error":"You need to provide an Authorization token."}"""))
        assertNull(ListenBrainzJspf.parseValidatedUsername("not json"))
    }

    @Test
    fun identifiersExtractUuids() {
        assertEquals(
            "8357d30f-beac-4639-bdf3-b969d3a5c424",
            ListenBrainzJspf.playlistMbid("https://listenbrainz.org/playlist/8357d30f-beac-4639-bdf3-b969d3a5c424"),
        )
        assertEquals("8357d30f-beac-4639-bdf3-b969d3a5c424", ListenBrainzJspf.playlistMbid("8357d30f-beac-4639-bdf3-b969d3a5c424"))
        assertNull(ListenBrainzJspf.playlistMbid("https://listenbrainz.org/playlist/short"))
        assertEquals(
            "273c17b3-9e39-4dd4-bea7-ecaad28202e7",
            ListenBrainzJspf.recordingMbid(
                listOf(
                    "https://musicbrainz.org/artist/279e7d66-17a4-40fc-b4a6-1999742399df",
                    "https://musicbrainz.org/recording/273c17b3-9e39-4dd4-bea7-ecaad28202e7",
                ),
            ),
        )
        assertNull(ListenBrainzJspf.recordingMbid(emptyList()))
    }

    @Test
    fun newestFirstSortsByDate() {
        val list = listOf(
            LbPlaylistSummary("a", "old", "", "", LbPlaylistKind.USER, null, null, null, "2024-01-01T00:00:00Z", null, false, 0),
            LbPlaylistSummary("b", "new", "", "", LbPlaylistKind.USER, null, null, null, "2026-01-01T00:00:00Z", null, false, 0),
            LbPlaylistSummary("c", "none", "", "", LbPlaylistKind.USER, null, null, null, null, null, false, 0),
        )
        assertEquals(listOf("b", "a", "c"), list.newestFirst(10).map { it.mbid })
        assertEquals(1, list.newestFirst(1).size)
    }

    @Test
    fun malformedJsonIsEmptyNotCrash() {
        val page = ListenBrainzJspf.parsePlaylistsPage("not json", LbPlaylistKind.USER)
        assertTrue(page.playlists.isEmpty())
        assertNull(ListenBrainzJspf.parsePlaylist("{}"))
        assertNull(ListenBrainzJspf.parsePlaylist("""{"playlist":{"title":"no identifier"}}"""))
    }
}
