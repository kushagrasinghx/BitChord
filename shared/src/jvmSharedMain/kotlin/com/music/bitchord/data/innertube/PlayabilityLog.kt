package com.music.bitchord.data.innertube

import com.music.bitchord.data.TrackLog
import okhttp3.Interceptor
import okio.Buffer

/**
 * What YouTube said when it turned a client away, in YouTube's own words.
 *
 * InnerTubeX keeps a refused player response's reason to itself: its
 * diagnostics carry `playability:UNPLAYABLE` and its exception says "This
 * track is unavailable." for every cause. Those causes need different fixes
 * ("Sign in to confirm you're not a bot", "The page needs to be reloaded",
 * "Video unavailable"), so this reads the reason off the response on its way
 * past and logs it against the track, for every client InnerTubeX asks.
 *
 * Only the head of the response is read, through a peek that leaves the body
 * whole for InnerTubeX: `playabilityStatus` sits right after the response
 * context, well inside [PEEK_BYTES].
 */
internal object PlayabilityLog {

    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.url.encodedPath.endsWith("/player") && response.isSuccessful) {
            runCatching {
                val sent = request.body?.takeIf { !it.isOneShot() && it.contentLength() in 0..MAX_REQUEST_BYTES }
                    ?.let { body -> Buffer().also(body::writeTo).readUtf8() }
                    .orEmpty()
                describe(sent, response.peekBody(PEEK_BYTES).string())?.let { (videoId, line) ->
                    if (videoId != null) TrackLog.w(TAG, line, about = videoId) else TrackLog.w(TAG, line)
                }
            }
        }
        response
    }

    /**
     * The line to log for one player call, and the video it was for; null when
     * YouTube answered OK, or the answer could not be read.
     */
    internal fun describe(requestJson: String, responseHead: String): Pair<String?, String>? {
        val status = STATUS.find(responseHead) ?: return null
        val (state, reason) = status.destructured
        if (state == "OK") return null
        val client = CLIENT_NAME.find(requestJson)?.groupValues?.get(1) ?: "?"
        val videoId = VIDEO_ID.find(requestJson)?.groupValues?.get(1)
        val why = reason.takeIf { it.isNotEmpty() }?.let { " — ${unescape(it)}" }.orEmpty()
        return videoId to "player $client: $state$why"
    }

    /** JSON's escapes, as far as a one-line reason uses them. */
    private fun unescape(text: String): String =
        UNICODE_ESCAPE.replace(text) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\\"", "\"")
            .replace("\\n", " ")
            .replace("\\\\", "\\")

    private const val TAG = "Playability"
    private const val PEEK_BYTES = 64L * 1024
    private const val MAX_REQUEST_BYTES = 64L * 1024

    private val STATUS =
        Regex(""""playabilityStatus"\s*:\s*\{\s*"status"\s*:\s*"([A-Z_]+)"(?:\s*,\s*"reason"\s*:\s*"((?:[^"\\]|\\.)*)")?""")
    private val CLIENT_NAME = Regex(""""clientName"\s*:\s*"([A-Z0-9_]+)"""")
    private val VIDEO_ID = Regex(""""videoId"\s*:\s*"([A-Za-z0-9_-]{11})"""")
    private val UNICODE_ESCAPE = Regex("""\\u([0-9a-fA-F]{4})""")
}
