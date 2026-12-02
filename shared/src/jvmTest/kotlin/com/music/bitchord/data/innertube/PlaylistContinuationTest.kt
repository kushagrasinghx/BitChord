package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A playlist's second page as YouTube Music sends it now: rows appended by an
 * `onResponseReceivedActions` action rather than under `continuationContents`.
 * Shape trimmed from a live response for a 200-song playlist (#947).
 */
class PlaylistContinuationTest {

    private fun row(videoId: String, setVideoId: String) = """
        { "musicResponsiveListItemRenderer": {
          "playlistItemData": { "videoId": "$videoId", "playlistSetVideoId": "$setVideoId" },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Song $videoId" } ] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Artist" } ] } } }
          ]
        } }"""

    private val appendedPage = Json.parseToJsonElement(
        """
        { "onResponseReceivedActions": [ { "appendContinuationItemsAction": { "continuationItems": [
          ${row("aaaaaaaaaaa", "SET1")},
          ${row("bbbbbbbbbbb", "SET2")},
          { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "PAGE3" } } } }
        ] } } ] }
        """,
    )

    private fun removalPage(rows: String, parentCursor: String = "", id: String = "PLone", header: String = "") = Json.parseToJsonElement("""
        {"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{"sectionListRenderer":{
          "targetId":"VL$id","contents":[{"musicPlaylistShelfRenderer":{"playlistId":"$id","contents":[$rows]}}]$parentCursor
        }}$header}}}
    """)

    @Test
    fun `a complete removal read preserves two occurrences of one song`() {
        val first = row("aaaaaaaaaaa", "SET1")
        val second = row("aaaaaaaaaaa", "SET2")
        assertEquals(mapOf("SET1" to "aaaaaaaaaaa", "SET2" to "aaaaaaaaaaa"),
            InnertubeParser.completeSinglePagePlaylistEntries(removalPage("$first,$second"), "VLPLone"))
        assertEquals(emptyMap(), InnertubeParser.completeSinglePagePlaylistEntries(removalPage(""), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("$first,$first"), "VLPLone"))
    }

    @Test
    fun `a parent cursor an unreadable row or a foreign playlist cannot prove absence`() {
        val cursor = ",\"continuations\":[{\"nextContinuationData\":{\"continuation\":\"NEXT\"}}]"
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("", cursor), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("{}"), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("", id = "PLother"), "VLPLone"))
    }

    @Test
    fun `a declared larger playlist is incomplete even without a cursor`() {
        val header = """ ,"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
            "targetId":"VLPLone_header","contents":[{"musicResponsiveHeaderRenderer":{
              "secondSubtitle":{"runs":[{"text":"2 tracks"}]}
            }}]
        }}}}] """
        val page = removalPage(row("aaaaaaaaaaa", "SET1"), header = header)
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone"))
        val complete = removalPage(row("aaaaaaaaaaa", "SET1"), header = header.replace("2 tracks", "1 track"))
        assertEquals(mapOf("SET1" to "aaaaaaaaaaa"), InnertubeParser.completeSinglePagePlaylistEntries(complete, "VLPLone"))
    }

    @Test
    fun `an appended continuation page reads as the playlist's next rows`() {
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(appendedPage))
        assertEquals(listOf("SET1", "SET2"), page.songs.map { it.setVideoId })
        assertEquals("PAGE3", page.continuation)
    }
}
