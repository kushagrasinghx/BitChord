package com.music.bitchord.data.innertube

import com.music.bitchord.data.model.ArtistRef
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AlbumPageCreditTest {
    @Test
    fun `localized album tracks inherit the linked header artist`() {
        val page = Json.parseToJsonElement(
            """
            {
              "header": {"musicResponsiveHeaderRenderer": {
                "straplineTextOne": {"runs": [$yui]},
                "subtitle": {"runs": [{"text":"アルバム"},{"text":" • "},{"text":"2012"}]},
                "buttons": [{"musicPlayButtonRenderer": {"playNavigationEndpoint": {
                  "watchPlaylistEndpoint": {"playlistId":"OLAK5uy_album"}
                }}}]
              }},
              "contents": [${track("you")}, ${track("guest", """{"text":"Guest vocalist"}""")}]
            }
            """.trimIndent(),
        )

        val (albumTrack, guestTrack) = InnertubeParser.collectSongsDeep(page)
        assertEquals("YUI", albumTrack.artist)
        assertEquals("UC_yui", albumTrack.artistId)
        assertEquals(listOf(ArtistRef("YUI", "UC_yui")), albumTrack.artists)
        assertEquals("Guest vocalist", guestTrack.artist)
        assertNull(guestTrack.artistId)
        assertEquals(emptyList(), guestTrack.artists)
    }

    @Test
    fun `localized legacy headers keep the artist separate from the release label`() {
        val page = legacyPage("""{"text":"シングル"},{"text":" · "},$yui,{"text":" · "},{"text":"2012"}""")

        val song = InnertubeParser.collectSongsDeep(page).single()
        assertEquals("YUI", song.artist)
        assertEquals("UC_yui", song.artistId)
    }

    @Test
    fun `a localized legacy header can name an artist without a link`() {
        val page = legacyPage("""{"text":"シングル · 中島美嘉 · 2012"}""")

        val song = InnertubeParser.collectSongsDeep(page).single()
        assertEquals("中島美嘉", song.artist)
        assertNull(song.artistId)
    }

    @Test
    fun `the release label alone supplies no artist`() {
        val page = legacyPage("""{"text":"シングル · 2012 · 1 曲"}""")

        assertEquals("Unknown artist", InnertubeParser.collectSongsDeep(page).single().artist)
    }

    @Test
    fun `a localized release year supplies no artist`() {
        val page = legacyPage("""{"text":"アルバム • 2012年"}""")

        assertEquals("Unknown artist", InnertubeParser.collectSongsDeep(page).single().artist)
    }

    @Test
    fun `English legacy headers still supply credits without a release playlist ID`() {
        val page = legacyPage("""{"text":"Single · YUI · 2012"}""", playlistId = "")

        assertEquals("YUI", InnertubeParser.collectSongsDeep(page).single().artist)
    }

    @Test
    fun `only release track rows inherit the artist from an album-backed playlist header`() {
        val album = playlistPage(playlistId = "OLAK5uy_album", type = "アルバム")
        val albumShelf = assertNotNull(InnertubeParser.parsePlaylistShelf(album))
        assertEquals("YUI", albumShelf.songs.single().artist)
        assertEquals("Unknown artist", albumShelf.suggested.single().artist)

        val playlist = playlistPage(playlistId = "PL_user", type = "再生リスト")
        val playlistShelf = assertNotNull(InnertubeParser.parsePlaylistShelf(playlist))
        assertEquals("Unknown artist", playlistShelf.songs.single().artist)
    }

    private fun legacyPage(runs: String, playlistId: String = "OLAK5uy_album") =
        Json.parseToJsonElement(
            """
            {
              "header": {"musicDetailHeaderRenderer": {"subtitle": {"runs": [$runs]}}},
              "microformat": {"microformatDataRenderer": {
                "urlCanonical":"https://music.youtube.com/playlist?list=$playlistId"
              }},
              "contents": [${track("you")}]
            }
            """.trimIndent(),
        )

    private fun playlistPage(playlistId: String, type: String) = Json.parseToJsonElement(
        """
        {
          "header": {"musicResponsiveHeaderRenderer": {
            "straplineTextOne": {"runs": [$yui]},
            "subtitle": {"runs": [{"text":"$type"}]}
          }},
          "microformat": {"microformatDataRenderer": {
            "urlCanonical":"https://music.youtube.com/playlist?list=$playlistId"
          }},
          "contents": {"twoColumnBrowseResultsRenderer": {"secondaryContents": {
            "musicPlaylistShelfRenderer": {"contents": [${track("you")}]},
            "musicShelfRenderer": {"title": {"runs": [{"text":"Suggestions"}]},
              "contents": [${track("suggested")}]
            }
          }}}
        }
        """.trimIndent(),
    )

    private fun track(id: String, artistRun: String = "") = """
        {"musicResponsiveListItemRenderer": {
          "playlistItemData": {"videoId":"$id"},
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text":{"runs":[{"text":"Track"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text":{"runs":[$artistRun]}}}
          ]
        }}
    """.trimIndent()

    private val yui = """
        {"text":"YUI","navigationEndpoint":{"browseEndpoint":{
          "browseId":"UC_yui","browseEndpointContextSupportedConfigs":{
            "browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}
          }
        }}}
    """.trimIndent()
}
