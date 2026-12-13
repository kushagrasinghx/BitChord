package com.music.bitchord.data.sources.lossless

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.platform.HttpRequest
import com.music.bitchord.platform.NetHttp
import com.music.bitchord.platform.ioDispatcher
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Monochrome (tracks.monochrome.st) as a third, independent lossless source
 * beside Tidal and Qobuz.
 *
 * The endpoint shape — `GET /search/tracks?q=…` answering rows with
 * title/artistNames/duration(ms)/playable, and `GET /track/{id}` serving the
 * FLAC itself — is the one Echo Music's Monochrome source uses (GPL-3.0;
 * behaviour studied, code written fresh for Wavr). Two deliberate differences
 * from that implementation:
 *  - It never takes the first playable row blind. Search returns the full
 *    candidate list as [LosslessTrack]s and Wavr's TrackMatcher scores
 *    title/artist/duration exactly as it does for Tidal/Qobuz, so a same-title
 *    different recording is rejected instead of played.
 *  - The stream probe checks the `fLaC` magic, not just HTTP success, so an
 *    HTML error page or a lossy substitute is a miss, not a "lossless" stream.
 *
 * No account and no broker session: this source is independent of the
 * Zarz verification Tidal/Qobuz need. Its stream host does ask for one
 * quick Turnstile check per playback session (usually invisible; a rare
 * tap may be needed) — see [challengeToken]. Off by default; the listener
 * opts in on the Sources screen (phone) or in Settings → Lossless
 * Sources (desktop).
 */
object MonochromeProvider {

    const val ID = "monochrome"
    const val LABEL = "Monochrome"

    private const val TAG = "Wavr"
    private const val SERVER = "https://tracks.monochrome.st"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val json = Json { ignoreUnknownKeys = true }

    val HEADERS = mapOf("User-Agent" to USER_AGENT)

    /**
     * Platform Turnstile minter: loads monochrome.st/challenge in a
     * WebView and returns the cf-turnstile-response value. The stream
     * host only serves FLAC to a playback session minted from that
     * check (search is ungated, /track/{id} without ?s= is HTTP 401
     * whatever Origin/Referer ride along — the 1.11.31 header fix
     * could never work). Null where no WebView exists (desktop for
     * now): Monochrome then stays a search-only miss there.
     */
    var challengeToken: (suspend () -> String?)? = null

    private const val SESSION_URL = "https://apiv2.monochrome.st/session"
    private val sessionLock = Mutex()
    private var session: String? = null
    private var sessionExpiresSec = 0L
    private var lastMintFailureSec = 0L

    private suspend fun ensureSession(force: Boolean = false): String? =
        sessionLock.withLock {
            val now = System.currentTimeMillis() / 1000
            if (!force && sessionExpiresSec - 30 * 60 > now) return@withLock session
            if (challengeToken == null) return@withLock null
            if (!force && now - lastMintFailureSec < 5 * 60) return@withLock null
            val token = challengeToken?.invoke()
            if (token == null) {
                lastMintFailureSec = now
                return@withLock null
            }
            val r = try {
                NetHttp.execute(
                    HttpRequest(
                        url = SESSION_URL, method = "POST",
                        headers = HEADERS + ("Accept" to "application/json"),
                        body = "{\"token\":\"$token\"}".encodeToByteArray(),
                        contentType = "application/json", callTimeoutMs = 8_000L,
                    ),
                )
            } catch (e: CancellationException) {
                // A cancelled mint is not a failed mint: stamping the
                // failure backoff here blocked session creation for
                // five minutes after one race deadline.
                throw e
            } catch (e: Exception) {
                null
            }
            if (r?.isSuccessful != true) {
                lastMintFailureSec = now
                TrackLog.w(TAG, "Monochrome session HTTP ${r?.code}")
                return@withLock null
            }
            val root = runCatching { json.parseToJsonElement(r.text()).jsonObject }
                .getOrNull() ?: return@withLock null
            session = (root["session"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
            sessionExpiresSec = if (session == null) 0 else
                (root["expires"] as? JsonPrimitive)?.longOrNull
                    ?.takeIf { it > now } ?: (now + 40 * 60)
            TrackLog.d(TAG, "Monochrome session minted, expires=$sessionExpiresSec")
            session
        }

    /** Reachability for the sources screen; one tiny search, no stream probe. */
    suspend fun reachable(): Boolean = runCatching {
        search("test", limit = 1).isNotEmpty()
    }.getOrDefault(false)

    /** Warm the playback session while a search is still running, so
     *  the stream probe is not paying the Turnstile mint inside the
     *  resolver's race deadline (it was cancelled there: "Monochrome
     *  stream failed: DeferredCoroutine was cancelled"). */
    suspend fun prewarmSession() {
        runCatching { ensureSession() }
    }

    suspend fun search(query: String, limit: Int): List<LosslessTrack> = withContext(ioDispatcher) {
        val url = "$SERVER/search/tracks?q=${query.encodeURLParameter()}&limit=${limit.coerceIn(1, 25)}"
        val response = NetHttp.execute(
            HttpRequest(
                url = url,
                headers = HEADERS + ("Accept" to "application/json"),
                callTimeoutMs = 15_000L,
            ),
        )
        if (!response.isSuccessful) {
            TrackLog.w(TAG, "Monochrome search failed (HTTP ${response.code})")
            return@withContext emptyList()
        }
        val root = runCatching { json.parseToJsonElement(response.text()).jsonObject }
            .getOrNull() ?: return@withContext emptyList()
        val tracks = root["tracks"] as? JsonArray ?: return@withContext emptyList()
        tracks.mapNotNull { element ->
            val track = element as? JsonObject ?: return@mapNotNull null
            if ((track["playable"] as? JsonPrimitive)?.booleanOrNull == false) {
                return@mapNotNull null
            }
            val id = track.str("trackId").ifBlank { track.str("id") }
            val title = track.str("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            val artists = (track["artistNames"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            LosslessTrack(
                id = id,
                title = title,
                artist = artists.joinToString(", "),
                album = null,
                // The catalogue states duration in milliseconds.
                durationSec = (track["duration"] as? JsonPrimitive)?.longOrNull
                    ?.let { (it / 1000L).toInt() }?.takeIf { it > 0 },
                coverUrl = track.str("artwork").ifBlank { null },
                explicit = (track["explicit"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }

    /**
     * The FLAC stream for [trackId], or null when the server will not serve
     * one. A 42-byte range probe (the FLAC header is 4 bytes of magic plus
     * the STREAMINFO block) confirms the bytes really are FLAC before the
     * player is handed the URL; the probe is short-timeout so a dead server
     * costs the resolver a moment, not a stall.
     */
    suspend fun stream(trackId: String): LosslessStream? = withContext(ioDispatcher) {
        // Session rides the URL, so probe and player fetch both carry
        // it. A 401 means the session went stale: drop it, re-check
        // once, retry — never loop.
        if (challengeToken == null) return@withContext null
        repeat(2) { attempt ->
            val s = ensureSession(force = attempt == 1)
            // No session, no probe: an unauthenticated probe is a
            // known 401 and the forced second mint duplicated a full
            // Turnstile wait inside the race deadline.
            if (s == null) return@withContext null
            val url = "$SERVER/track/${trackId.encodeURLParameter()}" +
                (s?.let { "?s=${it.encodeURLParameter()}" } ?: "")
            val probe = try {
                NetHttp.execute(
                    HttpRequest(
                        url = url,
                        headers = HEADERS + ("Range" to "bytes=0-41"),
                        callTimeoutMs = 6_000L,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@withContext null
            if (probe.code == 401 && attempt == 0) {
                sessionExpiresSec = 0
                return@repeat
            }
            val magic = probe.body.take(4).toByteArray().decodeToString()
            if (!probe.isSuccessful || magic != "fLaC") {
                TrackLog.w(
                    TAG,
                    "Monochrome track $trackId probe: HTTP ${probe.code}, " +
                        "body=${probe.text().take(160)}",
                )
                return@withContext null
            }
            return@withContext LosslessStream(
                url = url, format = StreamFormat(codec = "flac"), headers = HEADERS,
            )
        }
        null
    }

    private fun JsonObject.str(name: String): String =
        (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
