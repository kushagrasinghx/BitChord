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

    private fun row(videoId: String, setVideoId: String? = null) = """
        { "musicResponsiveListItemRenderer": {
          "playlistItemData": { "videoId": "$videoId"${setVideoId?.let { ", \"playlistSetVideoId\": \"$it\"" }.orEmpty()} },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Song $videoId" } ] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Artist" } ] } } }
          ]
        } }"""

    @Test
    fun `distinct positions of a repeated video survive a playlist page`() {
        val entries = listOf(row("aaaaaaaaaaa", "A"), row("aaaaaaaaaaa", "B"), row("aaaaaaaaaaa", "A"))
        val response = Json.parseToJsonElement(
            """{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[${entries.joinToString(",")}]}}}""",
        )
        val songs = assertNotNull(InnertubeParser.parsePlaylistShelf(response)).songs
        assertEquals(listOf("A", "B"), songs.map { it.setVideoId })
    }

    private val appendedPage = Json.parseToJsonElement(
        """
        { "onResponseReceivedActions": [ { "appendContinuationItemsAction": { "continuationItems": [
          ${row("aaaaaaaaaaa", "SET1")},
          ${row("bbbbbbbbbbb", "SET2")},
          ${row("suggestion1")},
          { "musicShelfRenderer": { "title": { "runs": [{ "text": "Sugerencias" }] },
            "contents": [ ${row("suggestion2")},
              { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "SUGGESTIONS" } } } }
            ] } },
          { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "PAGE3" } } } }
        ] } } ] }
        """,
    )

    @Test
    fun `an appended continuation page reads as the playlist's next rows`() {
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(appendedPage))
        assertEquals(listOf("SET1", "SET2"), page.songs.map { it.setVideoId })
        assertEquals("PAGE3", page.continuation)
    }

    @Test
    fun `a final playlist append never follows the suggestions shelf`() {
        val response = Json.parseToJsonElement(
            """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                ${row("aaaaaaaaaaa", "A")},
                {"musicShelfRenderer":{"continuations":[{"nextContinuationData":{"continuation":"SUGGESTIONS"}}]}}
            ]}}]}""",
        )
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(response, playlistContinuation = true))
        assertEquals(listOf("A"), page.songs.map { it.setVideoId })
        assertNull(page.continuation)
    }

    @Test
    fun `a localized suggestions continuation adds no playlist tracks`() {
        val response = Json.parseToJsonElement(
            """
            { "continuationContents": { "sectionListContinuation": {
              "contents": [ { "musicShelfRenderer": {
                "title": { "runs": [ { "text": "Sugerencias" } ] },
                "contents": [ ${row("suggestion1")}, ${row("suggestion2")} ],
                "continuations": [ { "nextContinuationData": { "continuation": "SUGGESTIONS" } } ]
              } } ]
            } } }
            """,
        )
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(response, playlistContinuation = true))
        assertEquals(emptyList(), page.songs)
        assertEquals(listOf("suggestion1", "suggestion2"), page.suggested.map { it.videoId })
        assertNull(page.continuation)
    }

    @Test
    fun `a three-track playlist does not use a neighboring shelf continuation`() {
        val response = Json.parseToJsonElement(
            """
            { "contents": { "twoColumnBrowseResultsRenderer": { "secondaryContents": {
              "sectionListRenderer": { "contents": [
                { "musicPlaylistShelfRenderer": { "contents": [
                  ${row("aaaaaaaaaaa", "SET1")}, ${row("bbbbbbbbbbb", "SET2")}, ${row("ccccccccccc", "SET3")}
                ] } },
                { "musicShelfRenderer": {
                  "title": { "runs": [{ "text": "Sugerencias" }] },
                  "contents": [ ${(1..7).joinToString(",") { row("suggestion$it") }} ],
                  "continuations": [ { "nextContinuationData": { "continuation": "SUGGESTIONS" } } ]
                } }
              ] }
            } } } }
            """,
        )
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(response))
        assertEquals(3, page.songs.size)
        assertNull(page.continuation)
        assertEquals("SUGGESTIONS", InnertubeParser.continuationToken(response))
    }
}
