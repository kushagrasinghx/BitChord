/*
 * Ported from wavr's own desktop branch (AGPL-3.0, same project). Kept small on
 * purpose: the desktop mints the Spotify web-player bearer directly from the
 * listener's sp_dc cookie, with no WebView and no developer client id.
 */
package com.music.wavr.desktop

import com.music.bitchord.data.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/**
 * The Spotify web-player bearer the Connect device needs.
 *
 * A desktop has no WebView to load the player in, so the same token the web
 * player would mint is requested straight from `open.spotify.com/api/token`
 * with the listener's `sp_dc` cookie. The result is cached until shortly
 * before it expires; a failure is remembered for a minute so a dead cookie
 * does not turn every Connect retry into another HTTP round trip.
 */
object DesktopSpotifyAuth {

    @Volatile
    var spdc: String = ""
        private set

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var expiresAtMs: Long = 0L

    @Volatile
    private var lastFailureAtMs: Long = 0L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun install(cookie: String) {
        spdc = cookie.trim()
        cachedToken = null
        expiresAtMs = 0L
        lastFailureAtMs = 0L
    }

    fun accessToken(): String? {
        val cookie = spdc
        if (cookie.isBlank()) return null
        val now = System.currentTimeMillis()
        cachedToken?.let { if (now < expiresAtMs - 30_000) return it }
        if (now - lastFailureAtMs < 60_000) return null
        return runCatching {
            val request = Request.Builder()
                .url("https://open.spotify.com/api/token?reason=transport&productType=web-player")
                .header("Cookie", "sp_dc=$cookie")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
                )
                .header("Accept", "application/json")
                .build()
            val text = Http.client.newCall(request).execute().use { response ->
                val payload = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("Spotify token mint failed (${response.code})")
                }
                payload
            }
            val root = json.parseToJsonElement(text).jsonObject
            val anonymous = root["isAnonymous"]?.jsonPrimitive?.contentOrNull
                ?.toBooleanStrictOrNull() ?: false
            val token = root["accessToken"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && !anonymous }
                ?: throw IllegalStateException("Spotify token mint returned no session token")
            expiresAtMs = root["accessTokenExpirationTimestampMs"]
                ?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ?.takeIf { it > now }
                ?: (now + 3_600_000L)
            cachedToken = token
            token
        }.onFailure {
            lastFailureAtMs = System.currentTimeMillis()
            System.err.println("wavr: desktop Spotify token mint failed: ${it.message}")
        }.getOrNull()
    }
}
