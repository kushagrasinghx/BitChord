package com.music.bitchord.data.scrobbling

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.Instant

/**
 * A Resonance server's scrobble endpoints.
 *
 * Resonance is self-hostable, so there is no fixed base URL: the listener
 * types their own server address, username and per-account API key into
 * settings, and everything here takes all three per call rather than caching
 * them. A credential rotation or a server move must never keep scrobbling to
 * the old place.
 *
 * The wire shape follows the native REST API (`/api/v1/openapi.json`):
 * `POST /api/v1/users/{name}/listens` stores one listen
 * (`{artist, track, album?, duration_ms?, listened_at?}`), and
 * `POST /api/v1/users/{name}/nowplaying` publishes the current track
 * (`{artist, track, album?, expires_in?}`). Both authenticate with the API
 * key as `Authorization: Bearer`. Like [ListenBrainzManager], the submission
 * methods return the HTTP status so the durable queue ([ScrobbleRetry]) can
 * tell a rejected credential from a failure worth retrying.
 */
object ResonanceManager {
    private const val TAG = "ResonanceManager"

    /** No HTTP answer at all: connection refused, timeout, DNS failure. */
    const val HTTP_TRANSPORT_FAILURE = -1

    private const val MIN_LISTEN_TIMESTAMP = 1_033_430_400L
    private const val MAX_SERVER_LENGTH = 500

    /**
     * Normalises a user-typed server address to a bare `scheme://host[:port]`
     * base URL. Blank when there is nothing usable — callers treat that as
     * "not configured" rather than guessing a default, because silently
     * scrobbling to a server the listener never chose would leak their
     * listening history somewhere they never agreed to.
     */
    fun normalizeServer(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        var candidate = trimmed.trimEnd('/')
        if (!candidate.contains("://")) candidate = "https://$candidate"
        val schemeEnd = candidate.indexOf("://")
        val scheme = candidate.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return ""
        val rest = candidate.substring(schemeEnd + 3)
        if (rest.isEmpty() || rest.contains(' ') || rest.contains('/')) return ""
        return "$scheme://$rest".take(MAX_SERVER_LENGTH)
    }

    fun isConfigured(server: String, username: String, apiKey: String): Boolean =
        normalizeServer(server).isNotEmpty() && username.trim().isNotEmpty() && apiKey.isNotEmpty()

    internal fun listensUrl(server: String, username: String): String =
        "${normalizeServer(server)}/api/v1/users/${encode(username.trim())}/listens"

    internal fun nowPlayingUrl(server: String, username: String): String =
        "${normalizeServer(server)}/api/v1/users/${encode(username.trim())}/nowplaying"

    internal fun profileUrl(server: String, username: String): String =
        "${normalizeServer(server)}/api/v1/users/${encode(username.trim())}/profile"

    private fun encode(segment: String): String = URLEncoder.encode(segment, Charsets.UTF_8.name())

    fun listenedAtIso(seconds: Long): String {
        val clamped = if (seconds < MIN_LISTEN_TIMESTAMP) System.currentTimeMillis() / 1000L else seconds
        return Instant.ofEpochSecond(clamped).toString()
    }

    /**
     * How far into a track the scrobble fires: [percent] of [durationMs].
     *
     * Returns -1 when the duration is unknown — the caller keeps the
     * end-of-track scrobble as the backstop instead of guessing. Pure so the
     * arithmetic is unit-testable; [PlaybackService] owns the timer.
     */
    fun thresholdMs(durationMs: Long, percent: Int): Long {
        if (durationMs <= 0) return -1
        return durationMs * percent.coerceIn(1, 100) / 100
    }

    suspend fun submitPlayingNow(
        server: String,
        username: String,
        apiKey: String,
        song: Song?,
        positionMs: Long,
        durationMsOverride: Long? = null,
        primaryArtistOnly: Boolean = false,
    ): Boolean {
        if (!isConfigured(server, username, apiKey) || song == null) return false
        val artist = if (primaryArtistOnly) song.artist.primaryArtist() else song.artist
        val durationMs = durationMsOverride ?: parseDurationMs(song.durationText)
        // How long the now-playing state should live: the rest of the track,
        // falling back to a minute for tracks with no known duration.
        val remainingSeconds = ((durationMs - positionMs.coerceAtLeast(0L)) / 1000L).coerceIn(1L, 86400L)
        val expiresIn = if (durationMs > 0) remainingSeconds else 60L
        val bodyJson = buildString {
            append("{\"artist\":\"${escapeJson(artist)}\",")
            append("\"track\":\"${escapeJson(song.title)}\",")
            song.albumName?.takeIf { it.isNotBlank() }?.let { append("\"album\":\"${escapeJson(it)}\",") }
            append("\"expires_in\":$expiresIn}")
        }
        return post(apiKey, nowPlayingUrl(server, username), bodyJson, "nowplaying") in 200..299
    }

    /**
     * Submits one finished listen and reports the HTTP status.
     */
    suspend fun submitListen(
        server: String,
        username: String,
        apiKey: String,
        artist: String,
        track: String,
        album: String?,
        durationMs: Long?,
        listenedAtSeconds: Long,
    ): Int {
        if (!isConfigured(server, username, apiKey)) return 401
        val bodyJson = buildString {
            append("{\"artist\":\"${escapeJson(artist)}\",")
            append("\"track\":\"${escapeJson(track)}\",")
            album?.takeIf { it.isNotBlank() }?.let { append("\"album\":\"${escapeJson(it)}\",") }
            val ms = (durationMs ?: 0L).coerceAtLeast(0L)
            if (ms > 0) append("\"duration_ms\":$ms,")
            append("\"listened_at\":\"${listenedAtIso(listenedAtSeconds)}\"}")
        }
        return post(apiKey, listensUrl(server, username), bodyJson, "listen")
    }

    /**
     * Checks a server/username/API-key triple against the profile endpoint.
     * Used to verify credentials before saving them, so a typo surfaces in
     * the dialog rather than as silently absent scrobbles.
     */
    suspend fun checkCredentials(server: String, username: String, apiKey: String): Boolean {
        if (!isConfigured(server, username, apiKey)) return false
        return get(apiKey, profileUrl(server, username)) in 200..299
    }

    private suspend fun post(apiKey: String, url: String, bodyJson: String, label: String): Int =
        withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "resonance $label: $url $bodyJson")
                val body = bodyJson.toRequestBody("application/json".toMediaType())
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .post(body)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Authorization", "Bearer $apiKey")
                        .build()

                Http.transportClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val bodyText = try { resp.body?.string().orEmpty() } catch (_: Exception) { "" }
                        Log.w(TAG, "resonance $label failed: ${resp.code} - $bodyText")
                    } else {
                        Log.d(TAG, "resonance $label submitted")
                    }
                    resp.code
                }
            } catch (ex: Exception) {
                Log.e(TAG, "resonance $label failed", ex)
                HTTP_TRANSPORT_FAILURE
            }
        }

    private suspend fun get(apiKey: String, url: String): Int =
        withContext(Dispatchers.IO) {
            try {
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .get()
                        .addHeader("Authorization", "Bearer $apiKey")
                        .build()

                Http.transportClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "resonance credential check failed: ${resp.code}")
                    }
                    resp.code
                }
            } catch (ex: Exception) {
                Log.e(TAG, "resonance credential check failed", ex)
                HTTP_TRANSPORT_FAILURE
            }
        }

    private fun parseDurationMs(text: String?): Long {
        if (text == null) return 0L
        val parts = text.split(":")
        if (parts.size != 2) return 0L
        val minutes = parts[0].toLongOrNull() ?: return 0L
        val seconds = parts[1].toLongOrNull() ?: return 0L
        return (minutes * 60 + seconds) * 1000
    }

    internal fun escapeJson(s: String): String =
        buildString {
            for (c in s) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
                }
            }
        }
}
