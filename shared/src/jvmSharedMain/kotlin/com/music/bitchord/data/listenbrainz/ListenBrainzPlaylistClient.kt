package com.music.bitchord.data.listenbrainz

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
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
    private val minRequestIntervalMs: Long = 1_000L,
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
        minTs: Long? = null,
        maxTs: Long? = null,
    ): Result<LbListensPage> {
        val query = buildMap {
            put("count", count.toString())
            minTs?.let { put("min_ts", it.toString()) }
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


    /** The user's export jobs, newest first. */
    suspend fun exportList(token: String): Result<List<LbExportJob>> =
        get(apiUrl("1", "export", "list"), token) { ListenBrainzExport.parseJobs(it) }

    /** Queue a full-history export (or a bounded range). */
    suspend fun requestExport(
        token: String,
        startTime: Long? = null,
        endTime: Long? = null,
    ): Result<LbExportJob> {
        val body = buildString {
            append('{')
            if (startTime != null) append("\"start_time\":").append(startTime)
            if (startTime != null && endTime != null) append(',')
            if (endTime != null) append("\"end_time\":").append(endTime)
            append('}')
        }
        return postJsonBody(apiUrl("1", "export"), token, body).mapCatching {
            ListenBrainzExport.parseJob(it)
                ?: throw LbParseException("ListenBrainz returned an unreadable export job")
        }
    }

    suspend fun exportStatus(token: String, id: Int): Result<LbExportJob> =
        get(apiUrl("1", "export", id.toString()), token) {
            ListenBrainzExport.parseJob(it)
        }

    /** Stream a completed export archive to [destination]. */
    suspend fun downloadExport(token: String, id: Int, destination: File): Result<Unit> =
        withContext(Dispatchers.IO) {
            awaitRequestSlot()
            val request = Request.Builder()
                .url(apiUrl("1", "export", id.toString(), "download"))
                .header("User-Agent", userAgent)
                .header("Authorization", "Token $token")
                .get()
                .build()
            val response = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                return@withContext Result.failure(e)
            }
            response.use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        LbHttpException(resp.code, "ListenBrainz answered HTTP ${resp.code}"),
                    )
                }
                runCatching {
                    destination.parentFile?.mkdirs()
                    resp.body.byteStream().use { input ->
                        destination.outputStream().use { output -> input.copyTo(output) }
                    }
                }.fold(
                    onSuccess = { Result.success(Unit) },
                    onFailure = { Result.failure(it) },
                )
            }
        }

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
    ): Result<Unit> = postJsonBody(url, token, body).map { Unit }

    private suspend fun postJsonBody(
        url: HttpUrl,
        token: String,
        body: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            awaitRequestSlot()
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
                    resp.code in TRANSIENT_CODES && attempt < MAX_TRANSIENT_RETRIES -> {
                        attempt++
                        retryDelay(minOf(1L shl attempt, MAX_RETRY_WAIT_SEC))
                    }
                    !resp.isSuccessful -> {
                        return@withContext Result.failure(
                            LbHttpException(resp.code, "ListenBrainz answered HTTP ${resp.code}"),
                        )
                    }
                    else -> return@withContext Result.success(resp.body.string())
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
            awaitRequestSlot()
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
                    resp.code in TRANSIENT_CODES && attempt < MAX_TRANSIENT_RETRIES -> {
                        attempt++
                        retryDelay(minOf(1L shl attempt, MAX_RETRY_WAIT_SEC))
                    }
                    !resp.isSuccessful -> {
                        return@withContext Result.failure(
                            LbHttpException(resp.code, "ListenBrainz answered HTTP ${resp.code}"),
                        )
                    }
                    else -> {
                        val parsed = runCatching { parse(resp.body.string()) }.getOrNull()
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


    private suspend fun awaitRequestSlot() {
        if (minRequestIntervalMs <= 0L) return
        throttleMutex.withLock {
            val elapsed = System.currentTimeMillis() - lastRequestAt
            val wait = minRequestIntervalMs - elapsed
            if (wait > 0L) delay(wait)
            lastRequestAt = System.currentTimeMillis()
        }
    }

    companion object {
        const val DEFAULT_API_BASE = "https://api.listenbrainz.org"
        const val DEFAULT_USER_AGENT = "BitChord (https://github.com/kushagrasinghx/BitChord)"
        const val DEFAULT_PAGE_SIZE = 25
        private const val MAX_RETRIES = 2
        private const val MAX_TRANSIENT_RETRIES = 3
        private const val MAX_RETRY_WAIT_SEC = 60L
        private val TRANSIENT_CODES = setOf(500, 502, 503, 504)
        private val throttleMutex = Mutex()
        @Volatile private var lastRequestAt = 0L
    }
}

class LbHttpException(val code: Int, message: String) : IOException(message)

class LbParseException(message: String) : IOException(message)
