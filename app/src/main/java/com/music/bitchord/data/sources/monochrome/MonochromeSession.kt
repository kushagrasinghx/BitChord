package com.music.bitchord.data.sources.monochrome

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Holds the temporary playback session (`?s=`) minted after the user completes
 * `monochrome.st`'s interactive Cloudflare Turnstile verification in UI.
 *
 * Stored in [EncryptedPrefs] so a verified session survives app restarts until
 * its server-stated expiry. Mirrors `monochrome-music/monochrome`'s
 * `js/playback-session.js` without ever automating or bypassing Turnstile.
 */
object MonochromeSession {

    const val CHALLENGE_EMBED_ORIGIN = "https://tauri.localhost"

    val CHALLENGE_URL: String get() = MonochromeEndpoints.challengeUrl()
    val DEFAULT_API_ROOT: String get() = MonochromeEndpoints.apiRoot()
    val SESSION_ENDPOINT: String get() = MonochromeEndpoints.sessionEndpoint()

    private const val KEY_SESSION = "session"
    private const val KEY_EXPIRES = "expires"
    private const val RENEW_MARGIN_SECS = 30L * 60L

    private val PROTECTED_HOSTS = setOf(
        "apiv2.monochrome.st",
        "apiv2n2.monochrome.st",
        "search-api.monochrome.st",
        "tracks.monochrome.st",
        "senl.monochrome.st",
    )

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    private var prefs: SharedPreferences? = null

    @Volatile
    private var cachedSession: String? = null

    @Volatile
    private var cachedExpiresAt: Long = 0L

    private val _verified = MutableStateFlow(false)
    val verified = _verified.asStateFlow()

    private val _needsVerification = MutableStateFlow(false)
    val needsVerification = _needsVerification.asStateFlow()

    private val _verifyRequested = MutableStateFlow(false)
    val verifyRequested = _verifyRequested.asStateFlow()

    fun requestVerification() {
        _verifyRequested.value = true
    }

    fun clearVerificationRequest() {
        _verifyRequested.value = false
    }

    fun init(context: Context) {
        val store = EncryptedPrefs.open(
            context,
            "bitchord_monochrome_session",
            "bitchord_monochrome_session_plain",
        )
        prefs = store
        cachedSession = store.getString(KEY_SESSION, null)?.takeIf { it.isNotBlank() }
        cachedExpiresAt = store.getLong(KEY_EXPIRES, 0L)
        refreshFlags()
    }

    fun currentSession(nowSec: Long = System.currentTimeMillis() / 1000L): String? {
        val token = cachedSession?.takeIf { it.isNotBlank() } ?: return null
        if (cachedExpiresAt > 0L && cachedExpiresAt - RENEW_MARGIN_SECS <= nowSec) {
            return null
        }
        return token
    }

    fun expiresAtEpochSec(): Long = cachedExpiresAt

    fun isProtectedHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return host in PROTECTED_HOSTS || MonochromeEndpoints.isKnownMonochromeStHost(url)
    }

    fun withSession(url: String): String {
        val token = currentSession() ?: return url
        val parsed = url.toHttpUrlOrNull() ?: return url
        if (!isProtectedHost(url)) return url
        return parsed.newBuilder()
            .setQueryParameter("s", token)
            .build()
            .toString()
    }

    fun save(session: String, expiresAtEpochSec: Long) {
        val clean = session.trim()
        cachedSession = clean.ifBlank { null }
        cachedExpiresAt = expiresAtEpochSec
        prefs?.edit()
            ?.putString(KEY_SESSION, clean)
            ?.putLong(KEY_EXPIRES, expiresAtEpochSec)
            ?.apply()
        _needsVerification.value = false
        refreshFlags()
    }

    fun markNeedsVerification() {
        cachedSession = null
        cachedExpiresAt = 0L
        prefs?.edit()?.remove(KEY_SESSION)?.remove(KEY_EXPIRES)?.apply()
        _verified.value = false
        _needsVerification.value = true
    }

    fun clear() {
        cachedSession = null
        cachedExpiresAt = 0L
        prefs?.edit()?.remove(KEY_SESSION)?.remove(KEY_EXPIRES)?.apply()
        _verified.value = false
        _needsVerification.value = false
    }

    private fun refreshFlags() {
        _verified.value = currentSession() != null
        if (_verified.value) _needsVerification.value = false
    }

    /**
     * Exchanges a user-completed Turnstile token from [CHALLENGE_URL] for a
     * Monochrome playback session (`?s=`).
     */
    suspend fun exchangeTurnstileToken(
        token: String,
        endpoint: String = SESSION_ENDPOINT,
        httpClient: OkHttpClient = Http.transportClient,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val bodyJson = buildJsonObject { put("token", token) }.toString()
            val request = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw MonochromeUnavailable("Session verification failed (HTTP ${response.code})")
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val session = obj["session"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val now = System.currentTimeMillis() / 1000L
                val expires = obj["expires"]?.jsonPrimitive?.longOrNull
                    ?: (now + RENEW_MARGIN_SECS + 600L)
                if (session.isNotEmpty()) {
                    save(session, expires)
                } else {
                    // Backend is not currently enforcing ?s= tokens.
                    _needsVerification.value = false
                }
            }
        }
    }
}
