package com.music.bitchord.data.innertube

import kotlinx.coroutines.runBlocking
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
    fun `a complete removal read preserves two occurrences of one song`() = runBlocking {
        val first = row("aaaaaaaaaaa", "SET1")
        val second = row("aaaaaaaaaaa", "SET2")
        assertEquals(mapOf("SET1" to "aaaaaaaaaaa", "SET2" to "aaaaaaaaaaa"),
            InnertubeParser.completeSinglePagePlaylistEntries(removalPage("$first,$second"), "VLPLone"))
        assertEquals(emptyMap(), InnertubeParser.completeSinglePagePlaylistEntries(removalPage(""), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("$first,$first"), "VLPLone"))
    }

    @Test
    fun `a parent cursor an unreadable row or a foreign playlist cannot prove absence`() = runBlocking {
        val cursor = ",\"continuations\":[{\"nextContinuationData\":{\"continuation\":\"NEXT\"}}]"
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("", cursor), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("{}"), "VLPLone"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(removalPage("", id = "PLother"), "VLPLone"))
    }

    @Test
    fun `a declared larger playlist is incomplete even without a cursor`() = runBlocking {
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
    fun `a counted playlist ending in suggestions is complete but more playlist rows are not`() = runBlocking {
        val cursor = ""","continuations":[{"nextContinuationData":{"continuation":"NEXT"}}]"""
        val header = ""","tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
            "targetId":"VLPLone_header","contents":[{"musicResponsiveHeaderRenderer":{
              "secondSubtitle":{"runs":[{"text":"2 tracks"}]}
            }}]
        }}}}]"""
        val suggestions = Json.parseToJsonElement("""
            {"continuationContents":{"sectionListContinuation":{"contents":[{
              "musicShelfRenderer":{"title":{"runs":[{"text":"Suggestions"}]},"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"bbbbbbbbbbb"}}}
              ],"continuations":[{"reloadContinuationData":{"continuation":"REFRESH"}}]}
            }]}}}
        """)
        val first = row("aaaaaaaaaaa", "SET1")
        val second = row("aaaaaaaaaaa", "SET2")
        val page = removalPage("$first,$second", cursor, header = header)
        val entries = InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone") { token ->
            assertEquals("NEXT", token)
            suggestions
        }
        assertEquals(mapOf("SET1" to "aaaaaaaaaaa", "SET2" to "aaaaaaaaaaa"), entries)
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone") { appendedPage })
        val mixed = Json.parseToJsonElement(suggestions.toString().replace(
            "\"videoId\"", "\"playlistSetVideoId\":\"SET3\",\"videoId\"",
        ))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone") { mixed })
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone"))
        val partial = removalPage(first, cursor, header = header)
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(partial, "VLPLone") { suggestions })
        val uncounted = removalPage(first, cursor)
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(uncounted, "VLPLone") { suggestions })
    }

    @Test
    fun `an owned playlist counts its wrapped header before accepting paged suggestions`() = runBlocking {
        val cursor = ""","continuations":[{"nextContinuationData":{"continuation":"NEXT"}}]"""
        val header = ""","tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
            "contents":[{"musicEditablePlaylistDetailHeaderRenderer":{"header":{"musicResponsiveHeaderRenderer":{
              "secondSubtitle":{"runs":[{"text":"1 track"}]}
            }}}}]
        }}}}]"""
        val suggestions = """
            {"continuationContents":{"sectionListContinuation":{"continuations":[
              {"nextContinuationData":{"continuation":"MORE_SUGGESTIONS"}}
            ],"contents":[{
              "musicShelfRenderer":{"title":{"runs":[{"text":"Suggestions"}]},"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"aaaaaaaaaaa"}}}
              ],"continuations":[{"reloadContinuationData":{"continuation":"REFRESH"}}]}
            }]}}}
        """
        val page = removalPage(row("bbbbbbbbbbb", "SET2"), cursor, header = header)
        val entries = InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone") { token ->
            assertEquals("NEXT", token)
            Json.parseToJsonElement(suggestions)
        }
        assertEquals(mapOf("SET2" to "bbbbbbbbbbb"), entries)
        val partial = removalPage(row("bbbbbbbbbbb", "SET2"), cursor, header = header.replace("1 track", "2 tracks"))
        var countMismatched = false
        val unverified = InnertubeParser.completeSinglePagePlaylistEntries(partial, "VLPLone", onCountMismatch = { countMismatched = true }) {
            error("Incomplete page must not be probed")
        }
        assertNull(unverified)
        assertEquals(true, countMismatched)
        val foreign = removalPage(row("bbbbbbbbbbb", "SET2"), cursor,
            header = header.replace("\"contents\":[{", "\"targetId\":\"VLPLother_header\",\"contents\":[{"))
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(foreign, "VLPLone") { Json.parseToJsonElement(suggestions) })
        assertNull(InnertubeParser.completeSinglePagePlaylistEntries(page, "VLPLone") {
            Json.parseToJsonElement(suggestions.replace("\"videoId\"", "\"playlistSetVideoId\":\"SET3\",\"videoId\""))
        })
    }

    @Test
    fun `an appended continuation page reads as the playlist's next rows`() {
        val page = assertNotNull(InnertubeParser.parsePlaylistShelf(appendedPage))
        assertEquals(listOf("SET1", "SET2"), page.songs.map { it.setVideoId })
        assertEquals("PAGE3", page.continuation)
    }
}
