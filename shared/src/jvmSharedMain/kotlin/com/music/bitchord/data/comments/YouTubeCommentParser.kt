package com.music.bitchord.data.comments

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * One YouTube comment, already flattened out of the watch-next payload.
 *
 * [published] is the relative time YouTube itself sends ("11 hours ago"),
 * [likeCount] is the short count it sends ("1.4K", "320"), and [replyLabel]
 * is the replies control's own text ("123 replies") when there is one.
 * [repliesToken] is the continuation that loads those replies. Read-only:
 * nothing here can post.
 */
data class YtComment(
    val id: String,
    val author: String,
    val avatarUrl: String?,
    val text: String,
    val likeCount: String,
    val published: String,
    val replyLabel: String?,
    val repliesToken: String?,
)

/** Top / Newest, as the comments header's sort menu names them. */
data class CommentSort(
    val label: String,
    val token: String,
    val selected: Boolean,
)

/**
 * What the watch-next response says about comments before any comment row
 * has been loaded: the count, the sort choices, and the continuation that
 * actually returns the first page.
 */
data class CommentEntry(
    val countLabel: String?,
    val sorts: List<CommentSort>,
    val continuation: String?,
)

/** One page of comments plus the token for the page after it, if any. */
data class CommentPage(
    val comments: List<YtComment>,
    val continuation: String?,
)

/**
 * Reads YouTube's web `next` comment payloads.
 *
 * The watch page does not inline the comments. Its engagement panel named
 * `engagement-panel-comments-section` carries a continuation, and that
 * continuation (still `youtubei/v1/next`) answers with comment rows that are
 * only keys. The text, author, avatar, like count and time live in
 * `frameworkUpdates.entityBatchUpdate` as `commentEntityPayload`s, joined on
 * `commentKey`. Replies are another continuation hung off
 * `commentRepliesRenderer`, and come back as bare `commentViewModel`s rather
 * than threads. A further page is an `appendContinuationItemsAction`; the
 * first page is a `reloadContinuationItemsCommand`.
 */
object YouTubeCommentParser {
    private const val COMMENTS_PANEL = "engagement-panel-comments-section"

    fun parseEntry(response: JsonObject): CommentEntry {
        val panel = commentsPanel(response) ?: return CommentEntry(null, emptyList(), null)
        val header = panel.obj("header")?.obj("engagementPanelTitleHeaderRenderer")
        val sorts = header
            ?.obj("menu")
            ?.obj("sortFilterSubMenuRenderer")
            ?.arr("subMenuItems")
            .orEmpty()
            .mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val label = item.str("title") ?: item.obj("title").runText() ?: return@mapNotNull null
                val token = item.obj("serviceEndpoint")
                    ?.obj("continuationCommand")
                    ?.str("token")
                    ?: return@mapNotNull null
                CommentSort(
                    label = label,
                    token = token,
                    selected = (item["selected"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
        val continuation = panel.obj("content")
            ?.obj("sectionListRenderer")
            ?.arr("contents")
            .orEmpty()
            .firstNotNullOfOrNull { section ->
                (section as? JsonObject)
                    ?.obj("itemSectionRenderer")
                    ?.arr("contents")
                    .orEmpty()
                    .firstNotNullOfOrNull { row ->
                        (row as? JsonObject)?.obj("continuationItemRenderer")?.continuationToken()
                    }
            }
        return CommentEntry(
            countLabel = header?.obj("contextualInfo").runText(),
            sorts = sorts,
            continuation = sorts.firstOrNull { it.selected }?.token ?: continuation,
        )
    }

    fun parsePage(response: JsonObject): CommentPage {
        val entities = entities(response)
        val comments = mutableListOf<YtComment>()
        var continuation: String? = null
        val endpoints = response.arr("onResponseReceivedEndpoints")
            ?: response.arr("onResponseReceivedActions")
            ?: return CommentPage(emptyList(), null)
        for (endpoint in endpoints) {
            val action = (endpoint as? JsonObject)?.let {
                it.obj("reloadContinuationItemsCommand") ?: it.obj("appendContinuationItemsAction")
            } ?: continue
            for (element in action.arr("continuationItems").orEmpty()) {
                val item = element as? JsonObject ?: continue
                val thread = item.obj("commentThreadRenderer")
                if (thread != null) {
                    val key = commentKey(thread) ?: continue
                    val entity = entities[key] ?: continue
                    val (repliesToken, replyLabel) = repliesOf(thread)
                    commentFrom(entity, repliesToken, replyLabel)?.let { comments += it }
                    continue
                }
                if (item.obj("commentViewModel") != null || item.str("commentKey") != null) {
                    val key = commentKey(item) ?: continue
                    val entity = entities[key] ?: continue
                    commentFrom(entity, null, null)?.let { comments += it }
                    continue
                }
                item.obj("continuationItemRenderer")?.continuationToken()?.let { continuation = it }
            }
        }
        return CommentPage(comments, continuation)
    }

    private fun commentsPanel(response: JsonObject): JsonObject? =
        response.arr("engagementPanels").orEmpty().firstNotNullOfOrNull { element ->
            val panel = (element as? JsonObject)?.obj("engagementPanelSectionListRenderer") ?: return@firstNotNullOfOrNull null
            if (panel.str("panelIdentifier") == COMMENTS_PANEL || panel.str("targetId") == COMMENTS_PANEL) panel
            else null
        }

    private fun entities(response: JsonObject): Map<String, JsonObject> {
        val mutations = response.obj("frameworkUpdates")
            ?.obj("entityBatchUpdate")
            ?.arr("mutations")
            ?: return emptyMap()
        val map = LinkedHashMap<String, JsonObject>()
        for (mutation in mutations) {
            val entity = (mutation as? JsonObject)?.obj("payload")?.obj("commentEntityPayload") ?: continue
            val key = entity.str("key") ?: continue
            map[key] = entity
        }
        return map
    }

    private fun commentKey(node: JsonObject): String? {
        node.str("commentKey")?.let { return it }
        val viewModel = node.obj("commentViewModel") ?: return null
        return viewModel.str("commentKey") ?: viewModel.obj("commentViewModel")?.str("commentKey")
    }

    /** The replies continuation and the "123 replies" label, when the thread has either. */
    private fun repliesOf(thread: JsonObject): Pair<String?, String?> {
        val renderer = thread.obj("replies")?.obj("commentRepliesRenderer") ?: return null to null
        val label = renderer.obj("viewReplies")?.obj("buttonRenderer")?.obj("text").runText()
        val token = renderer.arr("contents").orEmpty().firstNotNullOfOrNull { element ->
            (element as? JsonObject)?.obj("continuationItemRenderer")?.continuationToken()
        }
        return token to label
    }

    private fun commentFrom(entity: JsonObject, repliesToken: String?, replyLabel: String?): YtComment? {
        val properties = entity.obj("properties") ?: return null
        val author = entity.obj("author") ?: return null
        val toolbar = entity.obj("toolbar")
        val id = properties.str("commentId") ?: entity.str("key") ?: return null
        val name = author.str("displayName") ?: return null
        val replyCount = toolbar?.str("replyCount")?.takeIf { it != "0" }
        return YtComment(
            id = id,
            author = name,
            avatarUrl = author.str("avatarThumbnailUrl"),
            text = properties.obj("content")?.str("content").orEmpty(),
            likeCount = toolbar?.str("likeCountNotliked")
                ?: toolbar?.str("likeCountLiked")
                ?: "0",
            published = properties.str("publishedTime").orEmpty(),
            replyLabel = replyLabel?.takeIf { it.isNotBlank() } ?: replyCount,
            repliesToken = repliesToken?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * A continuation token lives on the endpoint directly for a page of
     * comments, and under the "Show more replies" button for a reply page.
     */
    private fun JsonObject.continuationToken(): String? =
        obj("continuationEndpoint")?.obj("continuationCommand")?.str("token")
            ?: obj("button")?.obj("buttonRenderer")?.obj("command")?.obj("continuationCommand")?.str("token")
}

private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

private fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject?.runText(): String? {
    val runs = this?.arr("runs") ?: return this?.str("simpleText")
    return runs.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("").takeIf { it.isNotBlank() }
        ?: str("simpleText")
}
