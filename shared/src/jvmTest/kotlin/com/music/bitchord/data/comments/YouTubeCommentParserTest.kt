package com.music.bitchord.data.comments

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeCommentParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun load(name: String) = json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/comments/$name")).readText(),
    ).jsonObject

    @Test
    fun entryReadsSortsCountAndContinuationFromARealWatchNext() {
        val entry = YouTubeCommentParser.parseEntry(load("entry.json"))
        assertEquals("2.4M", entry.countLabel)
        assertEquals(listOf("Top", "Newest"), entry.sorts.map { it.label })
        assertTrue(entry.sorts.first { it.label == "Top" }.selected)
        assertEquals(entry.sorts.first { it.selected }.token, entry.continuation)
        assertTrue(entry.continuation!!.length > 20)
    }

    @Test
    fun pageReadsCommentEntitiesJoinedOnCommentKey() {
        val page = YouTubeCommentParser.parsePage(load("page.json"))
        assertEquals(2, page.comments.size)
        val first = page.comments.first()
        assertEquals("@Ghostx94", first.author)
        assertEquals("Anyone else saw the video of Rick getting rickrolled? 😂", first.text)
        assertEquals("1.4K", first.likeCount)
        assertEquals("11 hours ago", first.published)
        assertEquals("123 replies", first.replyLabel)
        assertNotNull(first.avatarUrl)
        assertNotNull(first.repliesToken)
        assertTrue(assertNotNull(page.continuation).isNotBlank())
    }

    @Test
    fun repliesPageReadsViewModelsAndTheShowMoreButtonToken() {
        val page = YouTubeCommentParser.parsePage(load("replies.json"))
        assertEquals(2, page.comments.size)
        assertEquals("@dandiputra-z2s", page.comments.first().author)
        assertEquals("came here cuz of that lol", page.comments.first().text)
        assertEquals("320", page.comments.first().likeCount)
        assertEquals("11 hours ago", page.comments.first().published)
        assertNull(page.comments.first().repliesToken)
        assertNotNull(page.continuation)
    }

    @Test
    fun missingPanelIsAnEmptyEntry() {
        val entry = YouTubeCommentParser.parseEntry(json.parseToJsonElement("{}").jsonObject)
        assertNull(entry.countLabel)
        assertTrue(entry.sorts.isEmpty())
        assertNull(entry.continuation)
    }

    @Test
    fun aRowWithoutItsEntityIsSkipped() {
        val page = YouTubeCommentParser.parsePage(
            json.parseToJsonElement(
                """
                {"onResponseReceivedEndpoints":[{"appendContinuationItemsAction":{"continuationItems":[
                  {"commentViewModel":{"commentKey":"missing"}},
                  {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT"}}}}
                ]}}]}
                """,
            ).jsonObject,
        )
        assertTrue(page.comments.isEmpty())
        assertEquals("NEXT", page.continuation)
    }
}

/**
 * Hits YouTube once. Opt-in so a checkout without network, and CI, still pass:
 * `BITCHORD_LIVE_COMMENTS=1`.
 */
class YouTubeCommentsLiveTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient.newHttpClient()

    @Test
    fun parsesCommentsForARealVideo() {
        if (System.getenv("BITCHORD_LIVE_COMMENTS") != "1") return
        val videoId = "dQw4w9WgXcQ"
        val entry = YouTubeCommentParser.parseEntry(post(""""videoId":"$videoId""""))
        assertTrue(entry.sorts.size >= 2, "expected Top and Newest, got ${entry.sorts.map { it.label }}")
        val token = checkNotNull(entry.continuation)
        val top = YouTubeCommentParser.parsePage(post(""""continuation":${jsonString(token)}"""))
        assertTrue(top.comments.isNotEmpty(), "top comments were empty")
        val first = top.comments.first()
        assertTrue(first.author.isNotBlank())
        assertTrue(first.text.isNotBlank())
        assertTrue(first.likeCount.isNotBlank())
        assertTrue(first.published.isNotBlank())
        val newest = entry.sorts.firstOrNull { !it.selected } ?: entry.sorts.last()
        val newestPage = YouTubeCommentParser.parsePage(post(""""continuation":${jsonString(newest.token)}"""))
        assertTrue(newestPage.comments.isNotEmpty(), "newest comments were empty")
        val replyToken = top.comments.firstOrNull { it.repliesToken != null }?.repliesToken
        if (replyToken != null) {
            val replies = YouTubeCommentParser.parsePage(post(""""continuation":${jsonString(replyToken)}"""))
            assertTrue(replies.comments.isNotEmpty(), "replies were empty")
        }
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun post(bodyFields: String): kotlinx.serialization.json.JsonObject {
        val body = """{"context":{"client":{"hl":"en","gl":"US","clientName":"WEB","clientVersion":"2.20260708.00.00"}},$bodyFields}"""
        val request = HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/next?prettyPrint=false"))
            .header("Content-Type", "application/json")
            .header("User-Agent", "Mozilla/5.0")
            .header("Origin", "https://www.youtube.com")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "next returned ${response.statusCode()}" }
        return json.parseToJsonElement(response.body()).jsonObject
    }
}
