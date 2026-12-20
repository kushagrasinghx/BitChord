package com.music.bitchord.data.listenbrainz

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * ListenBrainz account API: playlists, listens, metadata lookup and feedback.
 *
 * Uses the shared transport client so the request stack matches the rest of
 * the app, and never attaches the ListenBrainz credential anywhere except the
 * API host it was configured for. Cover Art Archive images are loaded by the
 * image loader, not through this client.
 *
 * ListenBrainz sends `X-RateLimit-Limit`, `X-RateLimit-Remaining` and
 * `X-RateLimit-Reset-In` (seconds). A 429 waits for the advertised reset and
 * retries a bounded number of times; the wait is injectable so tests do not
 * sleep.
 */
class ListenBrainzPlaylistClient(
    private val client: OkHttpClient = Http.transportClient,
    apiBase: String = DEFAULT_API_BASE,
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val retryDelay: suspend (Long) -> Unit = { delay(it * 1000) },
) {

    private val base = apiBase.trimEnd('/').toHttpUrl()

    /** The token's user, or a failure when the token is invalid. */
    suspend fun validateToken(token: String): Result<String?> =
        get(apiUrl("1", "validate-token"), token) { ListenBrainzJspf.parseValidatedUsername(it) }

    suspend fun playlists(
        user: String,
        token: String?,
        kind: LbPlaylistKind,
        offset: Int = 0,
        count: Int = DEFAULT_PAGE_SIZE,
    ): Result<LbPlaylistPage> {
        val path = when (kind) {
            LbPlaylistKind.USER -> arrayOf("1", "user", user, "playlists")
            LbPlaylistKind.CREATED_FOR -> arrayOf("1", "user", user, "playlists", "createdfor")
            LbPlaylistKind.COLLABORATOR -> arrayOf("1", "user", user, "playlists", "collaborator")
        }
        val query = mapOf("offset" to offset.toString(), "count" to count.toString())
        return get(apiUrl(*path, query = query), token) {
            ListenBrainzJspf.parsePlaylistsPage(it, kind)
        }
    }

    /** The user's loved recordings (`score=1` feedback). */
    suspend fun lovedRecordings(
        user: String,
        token: String?,
        offset: Int = 0,
        count: Int = DEFAULT_PAGE_SIZE,
    ): Result<LbFeedbackPage> = get(
        apiUrl(
            "1", "feedback", "user", user, "get-feedback",
            query = mapOf(
                "score" to "1",
                "metadata" to "true",
                "offset" to offset.toString(),
                "count" to count.toString(),
            ),
        ),
        token,
    ) { ListenBrainzFeedback.parse(it) }

    /** A full playlist; `fetch_metadata=true` is required for titles/artists. */
    suspend fun playlist(mbid: String, token: String?): Result<LbPlaylistDetail> =
        get(apiUrl("1", "playlist", mbid, query = mapOf("fetch_metadata" to "true")), token) {
            ListenBrainzJspf.parsePlaylist(it)
        }

    /** One page of the user's listen history, newest first. */
    suspend fun listens(
        user: String,
        token: String?,
        count: Int = 1000,
        maxTs: Long? = null,
    ): Result<LbListensPage> {
        val query = buildMap {
            put("count", count.toString())
            maxTs?.let { put("max_ts", it.toString()) }
        }
        return get(apiUrl("1", "user", user, "listens", query = query), token) {
            ListenBrainzListens.parse(it)
        }
    }

    /** Resolve an artist/title to a MusicBrainz recording id through ListenBrainz's mapper. */
    suspend fun recordingMbid(
        artist: String,
        title: String,
        album: String?,
        token: String,
    ): Result<String?> {
        val query = buildMap {
            put("artist_name", artist)
            put("recording_name", title)
            album?.takeIf { it.isNotBlank() }?.let { put("release_name", it) }
        }
        return get(apiUrl("1", "metadata", "lookup", query = query), token) {
            ListenBrainzListens.parseRecordingMbid(it) ?: ""
        }.map { it.takeIf { value -> value.isNotBlank() } }
    }

    /** Set recording feedback: `score` 1 loves, -1 hates, 0 clears. */
    suspend fun submitFeedback(token: String, recordingMbid: String, score: Int): Result<Unit> =
        postJson(
            apiUrl("1", "feedback", "recording-feedback"),
            token,
            """{"recording_mbid":"$recordingMbid","score":$score}""",
        )

    private fun apiUrl(vararg path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val builder = base.newBuilder()
        path.forEach { builder.addPathSegment(it) }
        query.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    private suspend fun postJson(
        url: HttpUrl,
        token: String,
        body: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Authorization", "Token $token")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            val response = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                return@withContext Result.failure(e)
            }
            response.use { resp ->
                when {
                    resp.code == 429 && attempt < MAX_RETRIES -> {
                        val wait = (resp.header("X-RateLimit-Reset-In") ?: resp.header("Retry-After"))
                            ?.toLongOrNull()
                            ?.coerceIn(0, MAX_RETRY_WAIT_SEC)
                            ?: 1L
                        attempt++
                        retryDelay(wait)
                    }
                    !resp.isSuccessful -> {
                        return@withContext Result.failure(
                            LbHttpException(resp.code, "ListenBrainz answered HTTP ${resp.code}"),
                        )
                    }
                    else -> return@withContext Result.success(Unit)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        Result.failure(IllegalStateException("unreachable"))
    }

    private suspend fun <T> get(
        url: HttpUrl,
        token: String?,
        parse: (String) -> T?,
    ): Result<T> = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .apply { if (!token.isNullOrBlank()) header("Authorization", "Token $token") }
                .build()
            val response = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                return@withContext Result.failure(e)
            }
            response.use { resp ->
                when {
                    resp.code == 429 && attempt < MAX_RETRIES -> {
                        val wait = (resp.header("X-RateLimit-Reset-In") ?: resp.header("Retry-After"))
                            ?.toLongOrNull()
                            ?.coerceIn(0, MAX_RETRY_WAIT_SEC)
                            ?: 1L
                        attempt++
                        retryDelay(wait)
                    }
                    !resp.isSuccessful -> {
                        return@withContext Result.failure(
                            LbHttpException(resp.code, "ListenBrainz answered HTTP ${resp.code}"),
                        )
                    }
                    else -> {
                        val parsed = runCatching { parse(resp.body?.string().orEmpty()) }.getOrNull()
                            ?: return@withContext Result.failure(
                                LbParseException("ListenBrainz returned an unreadable response"),
                            )
                        return@withContext Result.success(parsed)
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        Result.failure(IllegalStateException("unreachable"))
    }

    companion object {
        const val DEFAULT_API_BASE = "https://api.listenbrainz.org"
        const val DEFAULT_USER_AGENT = "BitChord (https://github.com/kushagrasinghx/BitChord)"
        const val DEFAULT_PAGE_SIZE = 25
        private const val MAX_RETRIES = 2
        private const val MAX_RETRY_WAIT_SEC = 60L
    }
}

class LbHttpException(val code: Int, message: String) : IOException(message)

class LbParseException(message: String) : IOException(message)
