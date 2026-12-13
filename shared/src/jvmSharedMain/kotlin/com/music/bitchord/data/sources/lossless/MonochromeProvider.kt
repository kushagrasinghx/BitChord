package com.music.bitchord.data.sources.lossless

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.platform.HttpRequest
import com.music.bitchord.platform.NetHttp
import com.music.bitchord.platform.ioDispatcher
import io.ktor.http.encodeURLParameter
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
 * No account, no captcha, no broker session: this source is independent of
 * the Zarz verification Tidal/Qobuz need, and turning it on or off touches
 * neither of them. Off by default; the listener opts in on the Sources
 * screen (phone) or in Settings → Lossless Sources (desktop).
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

    /**
     * tracks.monochrome.st only serves FLAC to its own web origin:
     * search answers anyone, but /track/{id} without Origin/Referer
     * is HTTP 401 (magic={"er...}) — search worked, stream never did.
     * The same headers must ride the player fetch, not just the probe.
     */
    val HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to "https://monochrome.st",
        "Referer" to "https://monochrome.st/",
    )

    /** Reachability for the sources screen; one tiny search, no stream probe. */
    suspend fun reachable(): Boolean = runCatching {
        search("test", limit = 1).isNotEmpty()
    }.getOrDefault(false)

    suspend fun search(query: String, limit: Int): List<LosslessTrack> = withContext(ioDispatcher) {
        val url = "$SERVER/search/tracks?q=${query.encodeURLParameter()}&limit=${limit.coerceIn(1, 25)}"
        val response = NetHttp.execute(
            HttpRequest(
                url = url,
                headers = HEADERS + ("Accept" to "application/json"),
                callTimeoutMs = 8_000L,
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
        val url = "$SERVER/track/${trackId.encodeURLParameter()}"
        val probe = runCatching {
            NetHttp.execute(
                HttpRequest(
                    url = url,
                    headers = HEADERS + ("Range" to "bytes=0-41"),
                    callTimeoutMs = 6_000L,
                ),
            )
        }.getOrNull() ?: return@withContext null
        val magic = probe.body.take(4).toByteArray().decodeToString()
        if (!probe.isSuccessful || magic != "fLaC") {
            TrackLog.w(TAG, "Monochrome track $trackId probe: HTTP ${probe.code}, magic=$magic")
            return@withContext null
        }
        LosslessStream(url = url, format = StreamFormat(codec = "flac"), headers = HEADERS)
    }

    private fun JsonObject.str(name: String): String =
        (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
