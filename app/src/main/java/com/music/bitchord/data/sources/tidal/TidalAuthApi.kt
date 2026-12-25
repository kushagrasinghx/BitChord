package com.music.bitchord.data.sources.tidal

import com.music.bitchord.data.Http
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.Request
import java.io.IOException

/**
 * Tidal's public OAuth device flow and session exchange.
 *
 * The two client pairs below are the public application pairs Tidal issues to
 * its player apps: they identify the app, never an account. The account's own
 * refresh token lives in [com.music.bitchord.auth.TidalAuth] and is never
 * logged or included in an error.
 */
object TidalAuthApi {

    private const val AUTH_BASE = "https://auth.tidal.com/v1/oauth2"
    private const val SESSIONS_URL = "https://api.tidal.com/v1/sessions"
    private const val CD_ID = "4N3n6Q1x95LL5K7p"
    private const val CD_SECRET = "oKOXfJW371cX6xaZ0PyhgGNBdNLlBZd4AKKYougMjik="
    private const val HIRES_ID = "fX2JxdmntZWK0ixT"
    private const val HIRES_SECRET = "1Nn9AfDAjxrgJFJbKNWLeAyKGVGmINuXPPLHVXAvxAg="
    private const val SCOPE = "r_usr w_usr w_sub"
    private const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

    data class DeviceLogin(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String?,
        val link: String,
        val intervalSec: Int,
        val expiresInSec: Int,
    )

    sealed interface PollResult {
        data class Ready(val refreshToken: String) : PollResult
        data object Pending : PollResult
        data object SlowDown : PollResult
        data object Expired : PollResult
        data object Denied : PollResult
        data class Failed(val reason: String) : PollResult
    }

    data class Session(
        val cdToken: String,
        val hiresToken: String,
        val countryCode: String,
        val userId: String?,
    ) {
        fun tokenFor(tier: String): String =
            if (tier.equals("HI_RES_LOSSLESS", ignoreCase = true)) hiresToken else cdToken
    }

    private data class Response(val code: Int, val body: String)

    @Throws(IOException::class)
    private fun postForm(url: String, basic: String?, form: FormBody): Response {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(form)
        if (basic != null) builder.header("Authorization", basic)
        return Http.transportClient.newCall(builder.build()).execute().use { response ->
            Response(response.code, response.body?.string().orEmpty())
        }
    }

    @Throws(IOException::class)
    private fun getJson(url: String, bearer: String): Response {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $bearer")
            .header("Accept", "application/json")
            .build()
        return Http.transportClient.newCall(request).execute().use { response ->
            Response(response.code, response.body?.string().orEmpty())
        }
    }

    @Throws(IOException::class)
    fun beginDeviceAuth(): DeviceLogin? {
        val form = FormBody.Builder()
            .add("client_id", CD_ID)
            .add("scope", SCOPE)
            .build()
        val response = postForm("$AUTH_BASE/device_authorization", null, form)
        if (response.code !in 200..299) return null
        val json = parseTidalObject(response.body) ?: return null
        val deviceCode = json.tidalString("deviceCode")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val userCode = json.tidalString("userCode")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val verifyUri = json.tidalString("verificationUri")?.trim().orEmpty()
        val completeRaw = json.tidalString("verificationUriComplete")?.trim().orEmpty()
        val complete = completeRaw.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: completeRaw.takeIf { it.isNotEmpty() }?.let { "https://$it" }
        val link = complete ?: verifyUri.takeIf { it.startsWith("http", true) } ?: "https://link.tidal.com"
        return DeviceLogin(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verifyUri.ifBlank { "link.tidal.com" },
            verificationUriComplete = complete,
            link = link,
            intervalSec = (json.tidalLong("interval") ?: 5L).coerceIn(1L, 60L).toInt(),
            expiresInSec = (json.tidalLong("expiresIn") ?: 300L).coerceIn(30L, 3600L).toInt(),
        )
    }

    fun pollDevice(deviceCode: String): PollResult {
        val form = FormBody.Builder()
            .add("client_id", CD_ID)
            .add("device_code", deviceCode)
            .add("grant_type", DEVICE_GRANT)
            .add("scope", SCOPE)
            .build()
        val response = try {
            postForm("$AUTH_BASE/token", Credentials.basic(CD_ID, CD_SECRET), form)
        } catch (e: IOException) {
            return PollResult.Failed("Could not reach Tidal")
        }
        val json = parseTidalObject(response.body)
        if (response.code in 200..299) {
            val refresh = json?.tidalString("refresh_token")?.trim()?.takeIf { it.isNotEmpty() }
            return if (refresh != null) PollResult.Ready(refresh) else PollResult.Failed("Tidal did not return a session")
        }
        return when (json?.tidalString("error")?.lowercase().orEmpty()) {
            "authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown
            "expired_token" -> PollResult.Expired
            "access_denied" -> PollResult.Denied
            else -> PollResult.Failed("Tidal sign-in failed (HTTP ${response.code})")
        }
    }

    @Throws(IOException::class)
    private fun exchangeRefreshToken(refreshToken: String, clientId: String, clientSecret: String): String? {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .add("scope", SCOPE)
            .build()
        val response = postForm("$AUTH_BASE/token", Credentials.basic(clientId, clientSecret), form)
        if (response.code !in 200..299) return null
        return parseTidalObject(response.body)?.tidalString("access_token")?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Opens a session from [refreshToken]. Returns null when Tidal refuses the
     * token; network failures throw [IOException] so callers can tell a sign-out
     * from a connection problem.
     */
    @Throws(IOException::class)
    fun openSession(refreshToken: String): Session? {
        val token = refreshToken.trim()
        if (token.isEmpty()) return null
        val cd = exchangeRefreshToken(token, CD_ID, CD_SECRET) ?: return null
        val hires = exchangeRefreshToken(token, HIRES_ID, HIRES_SECRET) ?: cd
        val sessions = getJson(SESSIONS_URL, cd)
        if (sessions.code !in 200..299) return null
        val json = parseTidalObject(sessions.body)
        return Session(
            cdToken = cd,
            hiresToken = hires,
            countryCode = json?.tidalString("countryCode")?.trim()?.takeIf { it.isNotEmpty() } ?: "US",
            userId = json?.tidalString("userId")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
