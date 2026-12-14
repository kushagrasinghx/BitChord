package com.music.bitchord.data.sources.monochrome

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Holds and refreshes the active `monochrome.st` backend URLs.
 *
 * Defaults to `https://search-api.monochrome.st` and `https://monochrome.st`.
 * If the API host fails DNS or returns 404/410 (e.g. a domain migration),
 * [refreshFromGitHub] reads `monochrome-music/monochrome`'s `source-picker.js`,
 * `playback-session.js`, and `INSTANCES.md` on GitHub to discover the new
 * HTTPS endpoints without requiring an app rebuild.
 */
object MonochromeEndpoints {

    const val DEFAULT_API_ROOT = "https://apiv2.monochrome.st"
    const val DEFAULT_CHALLENGE_ORIGIN = "https://monochrome.st"
    const val DEFAULT_SESSION_ENDPOINT = "$DEFAULT_API_ROOT/session"
    private const val LEGACY_SEARCH_API_ROOT = "https://search-api.monochrome.st"

    internal const val SOURCE_PICKER_RAW_URL =
        "https://raw.githubusercontent.com/monochrome-music/monochrome/main/js/source-picker.js"
    internal const val PLAYBACK_SESSION_RAW_URL =
        "https://raw.githubusercontent.com/monochrome-music/monochrome/main/js/playback-session.js"
    internal const val INSTANCES_MD_RAW_URL =
        "https://raw.githubusercontent.com/monochrome-music/monochrome/main/INSTANCES.md"

    private const val TAG = "BitChord"
    private const val KEY_API_ROOT = "api_root"
    private const val KEY_CHALLENGE_ORIGIN = "challenge_origin"
    private const val KEY_SESSION_ENDPOINT = "session_endpoint"
    private const val REFRESH_COOLDOWN_MS = 5 * 60_000L

    private val STATIC_HOSTS = setOf(
        "monochrome.st",
        "www.monochrome.st",
        "apiv2.monochrome.st",
        "apiv2n2.monochrome.st",
        "search-api.monochrome.st",
        "tracks.monochrome.st",
        "senl.monochrome.st",
    )

    private var prefs: SharedPreferences? = null
    private val refreshLock = Mutex()

    @Volatile
    private var cachedApiRoot: String = DEFAULT_API_ROOT

    @Volatile
    private var cachedChallengeOrigin: String = DEFAULT_CHALLENGE_ORIGIN

    @Volatile
    private var cachedSessionEndpoint: String = DEFAULT_SESSION_ENDPOINT

    @Volatile
    private var lastRefreshAttemptMs: Long = 0L

    fun init(context: Context) {
        val store = EncryptedPrefs.open(
            context,
            "bitchord_monochrome_endpoints",
            "bitchord_monochrome_endpoints_plain",
        )
        prefs = store
        cachedApiRoot = store.getString(KEY_API_ROOT, null)?.let(::validHttpsBase)
            ?.takeUnless { it == LEGACY_SEARCH_API_ROOT }
            ?: DEFAULT_API_ROOT
        cachedChallengeOrigin = store.getString(KEY_CHALLENGE_ORIGIN, null)?.let(::validHttpsBase) ?: DEFAULT_CHALLENGE_ORIGIN
        cachedSessionEndpoint = store.getString(KEY_SESSION_ENDPOINT, null)?.let(::validHttpsBase)
            ?.takeUnless { it == "$LEGACY_SEARCH_API_ROOT/session" }
            ?: "$cachedApiRoot/session"
    }

    fun apiRoot(): String = cachedApiRoot
    fun challengeOrigin(): String = cachedChallengeOrigin
    fun challengeUrl(): String = "${cachedChallengeOrigin}/challenge"
    fun sessionEndpoint(): String = cachedSessionEndpoint

    fun isKnownMonochromeStHost(url: String): Boolean {
        val host = url.trim().toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        if (host in STATIC_HOSTS) return true
        return host == cachedApiRoot.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ||
            host == cachedChallengeOrigin.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
    }

    internal fun resetForTest() {
        cachedApiRoot = DEFAULT_API_ROOT
        cachedChallengeOrigin = DEFAULT_CHALLENGE_ORIGIN
        cachedSessionEndpoint = DEFAULT_SESSION_ENDPOINT
        lastRefreshAttemptMs = 0L
        prefs?.edit()?.clear()?.apply()
    }

    /**
     * Fetches Monochrome's upstream JS config files from GitHub to pick up
     * any domain or API host changes. Returns `true` if any endpoint changed.
     */
    suspend fun refreshFromGitHub(
        force: Boolean = false,
        httpClient: OkHttpClient = Http.transportClient,
        sourcePickerUrl: String = SOURCE_PICKER_RAW_URL,
        playbackSessionUrl: String = PLAYBACK_SESSION_RAW_URL,
        instancesMdUrl: String = INSTANCES_MD_RAW_URL,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        refreshLock.withLock {
            val now = System.currentTimeMillis()
            if (!force && now - lastRefreshAttemptMs < REFRESH_COOLDOWN_MS) {
                return@withLock Result.success(false)
            }
            lastRefreshAttemptMs = now

            runCatching {
                val sourcePickerJs = fetchText(httpClient, sourcePickerUrl)
                val playbackSessionJs = fetchText(httpClient, playbackSessionUrl)
                val instancesMd = runCatching { fetchText(httpClient, instancesMdUrl) }.getOrNull()

                val parsedApiRoot = sourcePickerJs?.let(::extractApiRoot)
                val parsedChallengeOrigin = playbackSessionJs?.let(::extractChallengeOrigin)
                    ?: instancesMd?.let(::extractOfficialInstanceFromMarkdown)
                val parsedSessionEndpoint = playbackSessionJs?.let(::extractSessionEndpoint)

                var changed = false
                if (parsedApiRoot != null && parsedApiRoot != cachedApiRoot) {
                    cachedApiRoot = parsedApiRoot
                    changed = true
                }
                if (parsedChallengeOrigin != null && parsedChallengeOrigin != cachedChallengeOrigin) {
                    cachedChallengeOrigin = parsedChallengeOrigin
                    changed = true
                }
                val nextSession = parsedSessionEndpoint ?: "$cachedApiRoot/session"
                if (nextSession != cachedSessionEndpoint) {
                    cachedSessionEndpoint = nextSession
                    changed = true
                }

                if (changed) {
                    prefs?.edit()
                        ?.putString(KEY_API_ROOT, cachedApiRoot)
                        ?.putString(KEY_CHALLENGE_ORIGIN, cachedChallengeOrigin)
                        ?.putString(KEY_SESSION_ENDPOINT, cachedSessionEndpoint)
                        ?.apply()
                    TrackLog.i(TAG, "monochrome endpoints updated: api=$cachedApiRoot web=$cachedChallengeOrigin")
                }
                changed
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun fetchText(httpClient: OkHttpClient, url: String): String? {
        val request = Request.Builder().url(url).build()
        return httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body.string().takeIf { it.isNotBlank() }
        }
    }

    internal fun extractApiRoot(js: String): String? =
        API_ROOT_REGEX.find(js)?.groupValues?.get(1)?.let(::validHttpsBase)

    internal fun extractChallengeOrigin(js: String): String? =
        CHALLENGE_ORIGIN_REGEX.find(js)?.groupValues?.get(1)?.let(::validHttpsBase)

    internal fun extractSessionEndpoint(js: String): String? =
        SESSION_ENDPOINT_REGEX.find(js)?.groupValues?.get(1)?.let(::validHttpsBase)

    internal fun extractOfficialInstanceFromMarkdown(md: String): String? =
        INSTANCES_MD_LINK_REGEX.find(md)?.groupValues?.get(1)?.let(::validHttpsBase)

    private fun validHttpsBase(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true)) return null
        val port = if (parsed.port != 443) ":${parsed.port}" else ""
        val path = parsed.encodedPath.trimEnd('/')
        return "https://${parsed.host}$port$path"
    }

    private val API_ROOT_REGEX =
        Regex("""API_ROOT\s*=\s*['"](https://[^'"]+)['"]""")
    private val CHALLENGE_ORIGIN_REGEX =
        Regex("""CHALLENGE_ORIGIN\s*=\s*['"](https://[^'"]+)['"]""")
    private val SESSION_ENDPOINT_REGEX =
        Regex("""SESSION_ENDPOINT\s*=\s*['"](https://[^'"]+)['"]""")
    private val INSTANCES_MD_LINK_REGEX =
        Regex("""\[[^\]]+\]:\s*(https://[^\s)]+)""")
}
