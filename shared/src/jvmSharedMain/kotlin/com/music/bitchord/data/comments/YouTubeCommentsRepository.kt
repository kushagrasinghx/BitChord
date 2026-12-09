package com.music.bitchord.data.comments

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.Song

/**
 * YouTube comments for the track that is playing, read through the app's
 * existing web `next` client.
 *
 * A catalogue track's [Song.videoId] is the YouTube video the comments belong
 * to. A local file, or anything that is not an 11-character video id, has no
 * thread to ask for — callers show the empty state instead of calling out.
 */
object YouTubeCommentsRepository {
    private val videoIdPattern = Regex("^[A-Za-z0-9_-]{11}$")

    /** The video whose comments this track can show, or null when it has none. */
    fun videoIdFor(song: Song): String? =
        song.videoId.takeIf { song.localUri == null && videoIdPattern.matches(it) }

    /**
     * Sort choices plus the first page.
     *
     * The selected sort's continuation is the first page. Asking the panel
     * token and then the sort token would load the same rows twice.
     */
    suspend fun open(videoId: String): OpenedComments {
        val entry = YouTubeCommentParser.parseEntry(Innertube.webNext(videoId))
        val token = entry.continuation
        val page = if (token.isNullOrBlank()) CommentPage(emptyList(), null) else page(token)
        return OpenedComments(entry, page)
    }

    /** The next page of comments, or the first page of a sort or a reply thread. */
    suspend fun page(continuation: String): CommentPage =
        YouTubeCommentParser.parsePage(Innertube.webNextContinuation(continuation))
}

data class OpenedComments(
    val entry: CommentEntry,
    val page: CommentPage,
)
