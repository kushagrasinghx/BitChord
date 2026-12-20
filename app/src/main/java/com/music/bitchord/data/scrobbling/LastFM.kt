package com.music.bitchord.data.scrobbling

import com.music.bitchord.data.Http
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

object LastFM {
    const val DEFAULT_API_ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
    const val LIBREFM_API_ENDPOINT = "https://libre.fm/2.0/"

    @Serializable
    data class Session(val name: String, val key: String, val subscriber: Int)

    @Serializable
    data class Authentication(val session: Session)

    @Serializable
    data class TokenResponse(val token: String)

    @Serializable
    data class LastFmError(val error: Int, val message: String)

    data class RuntimeConfig(
        val endpoint: String,
        val apiKey: String,
        val secret: String,
        val sessionKey: String?,
    )

    @Volatile
    private var runtimeConfig =
        RuntimeConfig(
            endpoint = DEFAULT_API_ENDPOINT,
            apiKey = "",
            secret = "",
            sessionKey = null,
        )

    var sessionKey: String?
        get() = runtimeConfig.sessionKey
        set(value) {
            runtimeConfig = runtimeConfig.copy(sessionKey = value)
        }

    private val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
        }

    private val client by lazy {
        HttpClient(OkHttp) {
            // Scrobbles take the same route as playback and metadata.
            engine { preconfigured = Http.transportClient }
            install(ContentNegotiation) {
                json(json)
            }
            expectSuccess = false
        }
    }

    private fun Map<String, String>.apiSig(secret: String): String {
        val sorted = toSortedMap()
        val toHash = sorted.entries.joinToString("") { it.key + it.value } + secret
        val digest = MessageDigest.getInstance("MD5").digest(toHash.toByteArray())
        return digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private fun HttpRequestBuilder.lastfmParams(
        method: String,
        apiKey: String,
        secret: String,
        sessionKey: String? = null,
        extra: Map<String, String> = emptyMap(),
        format: String = "json",
    ) {
        headers.append(HttpHeaders.UserAgent, "BitChord (https://github.com/kushagrasinghx/BitChord)")
        val paramsForSig =
            mutableMapOf(
                "method" to method,
                "api_key" to apiKey,
            ).apply {
                sessionKey?.let { put("sk", it) }
                putAll(extra)
            }
        val apiSig = paramsForSig.apiSig(secret)

        setBody(
            FormDataContent(
                Parameters.build {
                    paramsForSig.forEach { (key, value) -> append(key, value) }
                    append("api_sig", apiSig)
                    append("format", format)
                },
            ),
        )
    }

    suspend fun getToken() =
        runCatching {
            postAndDecode<TokenResponse>(
                method = "auth.getToken",
            )
        }

    suspend fun getSession(token: String) =
        runCatching {
            postAndDecode<Authentication>(
                method = "auth.getSession",
                extra = mapOf("token" to token),
            )
        }

    fun getAuthUrl(token: String): String {
        val config = runtimeConfig
        return if (config.endpoint == LIBREFM_API_ENDPOINT) {
            "https://libre.fm/api/auth?api_key=${config.apiKey}&token=$token"
        } else {
            "https://www.last.fm/api/auth/?api_key=${config.apiKey}&token=$token"
        }
    }

    /**
     * Waits for the person to approve [token] on the page [getAuthUrl] opened,
     * and returns the session that approval grants.
     *
     * This is Last.fm's web sign-in, and the only one left that every API key
     * may use: since December 2026 `auth.getMobileSession` (username and
     * password) needs a Pro subscription on the key's owner, while
     * `auth.getToken` and `auth.getSession` stay free. Last.fm has no way to
     * tell an app that the page was approved — the callback URL belongs to the
     * key, not to this build — so it is asked every [pollMs] until it says yes.
     * Until then `auth.getSession` answers [ERROR_TOKEN_UNAUTHORIZED].
     */
    suspend fun awaitSession(
        token: String,
        pollMs: Long = 2_500L,
        timeoutMs: Long = 10 * 60_000L,
        ask: suspend (token: String) -> Result<Authentication> = { getSession(it) },
    ): Result<Authentication> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val result = ask(token)
            if (!isAwaitingApproval(result)) return result
            if (System.currentTimeMillis() + pollMs > deadline) {
                return Result.failure(LastFmException(ERROR_TOKEN_EXPIRED, "Sign-in timed out"))
            }
            kotlinx.coroutines.delay(pollMs)
        }
    }

    /**
     * Whether a `getSession` answer means "not approved yet" rather than an
     * outcome. A dropped connection counts as not yet too: the person is
     * switching between apps, which is exactly when a phone's network blips.
     */
    internal fun isAwaitingApproval(result: Result<*>): Boolean {
        val failure = result.exceptionOrNull() ?: return false
        val code = (failure as? LastFmException)?.code ?: return true
        return code == ERROR_TOKEN_UNAUTHORIZED || code == 8 || code == 11 || code == 16 || code in 500..599
    }

    /** `auth.getSession` before the person has approved the token. */
    const val ERROR_TOKEN_UNAUTHORIZED = 14

    /** A token is good for an hour; after that it has to start over. */
    const val ERROR_TOKEN_EXPIRED = 15

    class LastFmException(
        val code: Int,
        override val message: String,
    ) : Exception(message)

    suspend fun updateNowPlaying(
        artist: String,
        track: String,
        album: String? = null,
        trackNumber: Int? = null,
        duration: Int? = null,
    ) = runCatching {
        postAndRead(
            method = "track.updateNowPlaying",
            sessionKey = requireSessionKey(),
            extra =
                buildMap {
                    put("artist", artist)
                    put("track", track)
                    album?.let { put("album", it) }
                    trackNumber?.let { put("trackNumber", it.toString()) }
                    duration?.let { put("duration", it.toString()) }
                },
        )
    }

    suspend fun scrobble(
        artist: String,
        track: String,
        timestamp: Long,
        album: String? = null,
        trackNumber: Int? = null,
        duration: Int? = null,
    ) = runCatching {
        postAndRead(
            method = "track.scrobble",
            sessionKey = requireSessionKey(),
            extra =
                buildMap {
                    put("artist[0]", artist)
                    put("track[0]", track)
                    put("timestamp[0]", timestamp.toString())
                    album?.let { put("album[0]", it) }
                    trackNumber?.let { put("trackNumber[0]", it.toString()) }
                    duration?.let { put("duration[0]", it.toString()) }
                },
        )
    }

    fun initialize(
        apiKey: String,
        secret: String,
    ) {
        require(apiKey.isNotBlank() && secret.isNotBlank()) {
            "Last.fm API credentials are not configured for this build"
        }
        configure(
            endpoint = runtimeConfig.endpoint,
            apiKey = apiKey,
            secret = secret,
            sessionKey = runtimeConfig.sessionKey,
        )
    }

    fun configure(
        endpoint: String,
        apiKey: String,
        secret: String,
        sessionKey: String? = runtimeConfig.sessionKey,
    ) {
        runtimeConfig =
            RuntimeConfig(
                endpoint = normalizeEndpoint(endpoint),
                apiKey = apiKey,
                secret = secret,
                sessionKey = sessionKey,
            )
    }

    fun currentConfig(): RuntimeConfig = runtimeConfig

    fun isInitialized(): Boolean = runtimeConfig.apiKey.isNotEmpty() && runtimeConfig.secret.isNotEmpty()

    fun normalizeEndpoint(endpoint: String): String {
        val uri = URI(endpoint.trim())
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "http" || scheme == "https")
        require(!uri.host.isNullOrBlank())
        require(uri.query == null && uri.fragment == null)

        val path =
            uri.path
                ?.takeIf { it.isNotBlank() && it != "/" }
                ?.trimEnd('/')
                ?: "/2.0"

        return URI(
            scheme,
            uri.userInfo,
            uri.host,
            uri.port,
            "$path/",
            null,
            null,
        ).toString()
    }

    private fun requireSessionKey(): String = runtimeConfig.sessionKey ?: throw LastFmException(9, "Session key missing")

    private suspend inline fun <reified T> postAndDecode(
        method: String,
        sessionKey: String? = null,
        extra: Map<String, String> = emptyMap(),
    ): T =
        json.decodeFromString(
            postAndRead(
                method = method,
                sessionKey = sessionKey,
                extra = extra,
            ),
        )

    private suspend fun postAndRead(
        method: String,
        sessionKey: String? = null,
        extra: Map<String, String> = emptyMap(),
    ): String {
        val config = runtimeConfig
        val response =
            client.post(config.endpoint) {
                lastfmParams(
                    method = method,
                    apiKey = config.apiKey,
                    secret = config.secret,
                    sessionKey = sessionKey,
                    extra = extra,
                )
            }

        val responseText = response.bodyAsText()
        // Last.fm's own code first: a refusal arrives as HTTP 403 *and* a JSON
        // body naming why — an unapproved token, a bad session, a key that
        // needs Pro — and the HTTP status alone can't tell those apart.
        if (responseText.contains("\"error\"")) {
            val error = runCatching { json.decodeFromString<LastFmError>(responseText) }.getOrNull()
            if (error != null) throw LastFmException(error.error, error.message)
        }
        if (!response.status.isSuccess()) {
            throw LastFmException(response.status.value, response.status.description)
        }
        return responseText
    }

    /** One loved track from `user.getLovedTracks`. */
    data class LovedTrack(
        val artist: String,
        val title: String,
        val album: String?,
        val mbid: String?,
        val imageUrl: String?,
        val lovedAt: Long?,
        val durationSec: Int? = null,
    )

    data class RecentTracksPage(
        val tracks: List<LovedTrack>,
        val totalPages: Int,
        val total: Int,
    )

    /**
     * The user's loved tracks, one page. Read methods need the API key and user
     * name only — no shared secret or session — so a fork without the secret
     * can still sync a public profile.
     */
    suspend fun lovedTracks(
        apiKey: String,
        user: String,
        page: Int = 1,
        limit: Int = 200,
        endpoint: String = runtimeConfig.endpoint,
    ): List<LovedTrack> {
        if (apiKey.isBlank() || user.isBlank()) return emptyList()
        val body = publicRead(
            endpoint = endpoint,
            apiKey = apiKey,
            method = "user.getLovedTracks",
            extra = mapOf("user" to user, "limit" to limit.toString(), "page" to page.toString()),
        )
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return emptyList()
        val tracks = (root["lovedtracks"] as? JsonObject)?.get("track") as? JsonArray ?: return emptyList()
        return tracks.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = obj.stringField("name") ?: return@mapNotNull null
            val artist = (obj["artist"] as? JsonObject)?.stringField("name") ?: return@mapNotNull null
            val album = (obj["album"] as? JsonObject)?.stringField("#text")
            val mbid = obj.stringField("mbid")?.takeIf { it.isNotBlank() }
            val lovedAt = (obj["date"] as? JsonObject)?.stringField("uts")?.toLongOrNull()
            val image = (obj["image"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject) }
                ?.sortedBy { it.stringField("size") == "mega" }
                ?.lastOrNull { it.stringField("#text").orEmpty().isNotBlank() }
                ?.stringField("#text")
            LovedTrack(artist = artist, title = title, album = album, mbid = mbid, imageUrl = image, lovedAt = lovedAt)
        }
    }

    /** One page of `user.getRecentTracks`; now-playing rows (no date) are skipped. */
    suspend fun recentTracksPage(
        apiKey: String,
        user: String,
        page: Int = 1,
        limit: Int = 200,
        endpoint: String = runtimeConfig.endpoint,
    ): RecentTracksPage {
        if (apiKey.isBlank() || user.isBlank()) return RecentTracksPage(emptyList(), 0, 0)
        val body = publicRead(
            endpoint = endpoint,
            apiKey = apiKey,
            method = "user.getRecentTracks",
            extra = mapOf("user" to user, "limit" to limit.toString(), "page" to page.toString()),
        )
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject
            ?: return RecentTracksPage(emptyList(), 0, 0)
        val recent = root["recenttracks"] as? JsonObject ?: return RecentTracksPage(emptyList(), 0, 0)
        val attr = recent["@attr"] as? JsonObject
        val totalPages = attr?.stringField("totalPages")?.toIntOrNull() ?: 0
        val total = attr?.stringField("total")?.toIntOrNull() ?: 0
        val tracks = recent["track"] as? JsonArray ?: return RecentTracksPage(emptyList(), totalPages, total)
        val parsed = tracks.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val uts = (obj["date"] as? JsonObject)?.stringField("uts")?.toLongOrNull() ?: return@mapNotNull null
            val title = obj.stringField("name") ?: return@mapNotNull null
            val artist = (obj["artist"] as? JsonObject)?.stringField("#text")
                ?: (obj["artist"] as? JsonPrimitive)?.contentOrNull
                ?: return@mapNotNull null
            val album = (obj["album"] as? JsonObject)?.stringField("#text")
            val mbid = obj.stringField("mbid")?.takeIf { it.isNotBlank() }
            val duration = obj.stringField("duration")?.toIntOrNull()
            val image = (obj["image"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.lastOrNull { it.stringField("#text").orEmpty().isNotBlank() }
                ?.stringField("#text")
            LovedTrack(
                artist = artist,
                title = title,
                album = album,
                mbid = mbid,
                imageUrl = image,
                lovedAt = uts,
                durationSec = duration?.takeIf { it > 0 }?.div(1000),
            )
        }
        return RecentTracksPage(parsed, totalPages, total)
    }

    /** Kept for callers that only need the rows. */
    suspend fun recentTracks(
        apiKey: String,
        user: String,
        page: Int = 1,
        limit: Int = 200,
        endpoint: String = runtimeConfig.endpoint,
    ): List<LovedTrack> = recentTracksPage(apiKey, user, page, limit, endpoint).tracks

    /** Mark a track as loved on the signed-in account. */
    suspend fun loveTrack(artist: String, track: String): Result<Unit> = runCatching {
        postAndRead(
            method = "track.love",
            sessionKey = requireSessionKey(),
            extra = mapOf("artist" to artist, "track" to track),
        )
        Unit
    }

    private suspend fun publicRead(
        endpoint: String,
        apiKey: String,
        method: String,
        extra: Map<String, String>,
    ): String {
        val response = client.post(endpoint) {
            headers.append(HttpHeaders.UserAgent, "BitChord (https://github.com/kushagrasinghx/BitChord)")
            setBody(
                FormDataContent(
                    Parameters.build {
                        append("method", method)
                        append("api_key", apiKey)
                        extra.forEach { (key, value) -> append(key, value) }
                        append("format", "json")
                    },
                ),
            )
        }
        val responseText = response.bodyAsText()
        if (responseText.contains("\"error\"")) {
            val error = runCatching { json.decodeFromString<LastFmError>(responseText) }.getOrNull()
            if (error != null) throw LastFmException(error.error, error.message)
        }
        if (!response.status.isSuccess()) {
            throw LastFmException(response.status.value, response.status.description)
        }
        return responseText
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    const val DEFAULT_SCROBBLE_DELAY_PERCENT = 0.5f
    const val DEFAULT_SCROBBLE_MIN_SONG_DURATION = 30
    const val DEFAULT_SCROBBLE_DELAY_SECONDS = 180
}
