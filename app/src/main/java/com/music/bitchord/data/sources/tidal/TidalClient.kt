package com.music.bitchord.data.sources.tidal

import com.music.bitchord.auth.TidalAuth
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.StreamFormat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.Base64
import java.util.Collections
import java.util.Locale

class TidalSessionException(message: String) : Exception(message)
class TidalUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class TidalTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int?,
    val artworkUrl: String?,
    val isExplicit: Boolean?,
    val audioQuality: String?,
    val audioModes: List<String>,
    val isHiRes: Boolean,
    val isDolbyAtmos: Boolean,
)

data class TidalResolved(
    val xml: String? = null,
    val url: String? = null,
    val format: StreamFormat,
    val audioQuality: String?,
    val audioMode: String?,
)

/**
 * Direct Tidal catalogue and playback client.
 *
 * Search uses Tidal's v1 JSON API. Playback asks the standard
 * `playbackinfopostpaywall` endpoint for a quality ladder and falls back to
 * OpenAPI `trackManifests` for Dolby Atmos and Hi-Res FLAC when the standard
 * endpoint did not return the requested rendition. Manifests stay in memory as
 * prepared DASH XML; progressive answers are direct signed URLs.
 */
object TidalClient {

    private const val TAG = "BitChord"
    private const val API_BASE = "https://api.tidal.com"
    private const val OPENAPI_BASE = "https://openapi.tidal.com"
    private const val SEARCH_LIMIT = 20
    private const val ARTWORK_SIZE = "640x640"
    private const val IMAGE_BASE = "https://resources.tidal.com/images/"
    private const val NO_ATMOS_LIMIT = 512
    private val COVER_ID = Regex(
        "^[0-9a-fA-F]{8}[-_][0-9a-fA-F]{4}[-_][0-9a-fA-F]{4}[-_][0-9a-fA-F]{4}[-_][0-9a-fA-F]{12}$",
    )

    private val lock = Any()
    private var cachedSession: TidalAuthApi.Session? = null
    private var cachedToken: String? = null
    private val noAtmosTracks: MutableSet<String> = Collections.synchronizedSet(HashSet())

    internal data class HttpAnswer(val code: Int, val body: String)

    internal fun reset() {
        synchronized(lock) {
            cachedSession = null
            cachedToken = null
        }
        noAtmosTracks.clear()
    }

    private fun session(force: Boolean = false): TidalAuthApi.Session {
        val token = TidalAuth.refreshToken ?: throw TidalSessionException("Tidal is not signed in")
        if (!force) {
            synchronized(lock) {
                cachedSession?.let { if (cachedToken == token) return it }
            }
        }
        val opened = try {
            TidalAuthApi.openSession(token)
        } catch (e: IOException) {
            throw TidalUnavailableException("Could not reach Tidal", e)
        }
        if (opened == null) {
            synchronized(lock) {
                cachedSession = null
                cachedToken = null
            }
            throw TidalSessionException("Tidal sign-in expired. Sign in again.")
        }
        synchronized(lock) {
            cachedSession = opened
            cachedToken = token
        }
        return opened
    }

    @Throws(TidalSessionException::class, TidalUnavailableException::class)
    fun verifySession(): TidalAuthApi.Session {
        val session = session(force = true)
        TidalAuth.updateAccount(session.countryCode, session.userId)
        return session
    }

    private fun get(url: String, headers: Map<String, String>): HttpAnswer {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        headers.forEach { (name, value) -> builder.header(name, value) }
        return try {
            Http.transportClient.newCall(builder.build()).execute().use { response ->
                HttpAnswer(response.code, response.body?.string().orEmpty())
            }
        } catch (e: IOException) {
            throw TidalUnavailableException("Could not reach Tidal", e)
        }
    }

    private fun auth(token: String) = mapOf("Authorization" to "Bearer $token")

    // ---- Search -------------------------------------------------------------

    fun search(query: String, limit: Int = SEARCH_LIMIT): List<TidalTrack> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()
        var active = session()
        var answer = fetchSearch(cleaned, limit, active)
        if (answer.code == 401) {
            active = session(force = true)
            answer = fetchSearch(cleaned, limit, active)
        }
        if (answer.code == 401) throw TidalSessionException("Tidal sign-in expired. Sign in again.")
        if (answer.code !in 200..299) {
            TrackLog.w(TAG, "Tidal search failed (HTTP ${answer.code})")
            return emptyList()
        }
        return parseSearchResponse(answer.body, limit)
    }

    private fun fetchSearch(query: String, limit: Int, session: TidalAuthApi.Session): HttpAnswer {
        val count = limit.coerceIn(1, 50)
        val url = "$API_BASE/v1/search/tracks?query=${encode(query)}" +
            "&limit=$count&countryCode=${encode(session.countryCode)}"
        return get(url, auth(session.cdToken))
    }

    internal fun parseSearchResponse(body: String, limit: Int = SEARCH_LIMIT): List<TidalTrack> {
        val root = parseTidalObject(body) ?: return emptyList()
        val items = root.tidalArray("items") ?: return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<TidalTrack>()
        for (element in items) {
            val item = element as? JsonObject ?: continue
            val id = item.tidalString("id")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!seen.add(id)) continue
            val title = item.tidalString("title")?.trim().orEmpty()
            if (title.isEmpty()) continue
            val artists = item.tidalArray("artists")
                ?.mapNotNull { (it as? JsonObject)?.tidalString("name")?.takeIf(String::isNotBlank) }
                ?.joinToString(", ")
                .orEmpty()
            val artist = artists.ifBlank {
                item.tidalObject("artist")?.tidalString("name").orEmpty()
            }.ifBlank { "Unknown Artist" }
            val album = item.tidalObject("album")
            val modes = LinkedHashSet<String>()
            item.tidalArray("audioModes")?.forEach { mode ->
                (mode as? JsonPrimitive)?.content?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let(modes::add)
            }
            item.tidalString("audioMode")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let(modes::add)
            val rawQuality = item.tidalString("audioQuality")?.trim()?.takeIf { it.isNotEmpty() }
            val qualityUpper = rawQuality?.uppercase(Locale.ROOT)
            val atmos = "DOLBY_ATMOS" in modes || qualityUpper == "DOLBY_ATMOS" || item.tidalBool("atmos") == true
            if (atmos) modes += "DOLBY_ATMOS"
            val hiRes = qualityUpper?.contains("HI_RES") == true || "HIRES_LOSSLESS" in modes
            val duration = item.tidalDouble("duration")?.takeIf { it > 0 }?.toInt()
            result += TidalTrack(
                id = id,
                title = title,
                artist = artist,
                album = album?.tidalString("title")?.trim()?.takeIf { it.isNotEmpty() },
                durationSec = duration,
                artworkUrl = normalizeArtwork(album?.tidalString("cover")),
                isExplicit = item.tidalBool("explicit"),
                audioQuality = if (atmos) "DOLBY_ATMOS" else rawQuality,
                audioModes = modes.toList(),
                isHiRes = hiRes,
                isDolbyAtmos = atmos,
            )
            if (result.size >= limit) break
        }
        return result
    }

    private fun normalizeArtwork(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("https://", ignoreCase = true) -> value
            value.startsWith("http://", ignoreCase = true) -> "https://" + value.removePrefix("http://")
            COVER_ID.matches(value) -> {
                val path = value.replace('-', '/').replace('_', '/').lowercase(Locale.ROOT)
                "$IMAGE_BASE$path/$ARTWORK_SIZE.jpg"
            }
            else -> null
        }
    }

    // ---- Stream resolution --------------------------------------------------

    internal data class Attempt(
        val resolved: TidalResolved? = null,
        val unauthorized: Boolean = false,
        val status: Int = 0,
    )

    private data class OpenApiOutcome(
        val resolved: TidalResolved? = null,
        val unauthorized: Boolean = false,
        val status: Int = 0,
        val rateLimited: Boolean = false,
        val preview: Boolean = false,
        val reason: String? = null,
    )

    @Throws(TidalSessionException::class, TidalUnavailableException::class)
    fun resolveStream(trackId: String, lossless: Boolean, atmosWanted: Boolean): TidalResolved? {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return null
        var active = session()
        var refreshed = false

        fun refreshOnce(): Boolean {
            if (refreshed) return false
            refreshed = true
            active = session(force = true)
            return true
        }

        fun playback(step: String): Attempt {
            var answer = fetchPlayback(cleanId, step, active)
            if (answer.code == 401 && refreshOnce()) {
                answer = fetchPlayback(cleanId, step, active)
            }
            if (answer.code == 401) throw TidalSessionException("Tidal sign-in expired. Sign in again.")
            if (answer.code !in 200..299) return Attempt(status = answer.code)
            return parsePlayback(answer.body, step, playbackUrl(cleanId, step, active.countryCode))
        }

        fun openApiAll(formats: List<String>): OpenApiOutcome {
            val attempts = if (formats.size > 1) listOf(formats, listOf(formats.last())) else listOf(formats)
            var last = OpenApiOutcome(reason = "unavailable")
            for (usage in listOf("PLAYBACK", "DOWNLOAD")) {
                for (group in attempts) {
                    var outcome = openApiCall(cleanId, group, active, usage)
                    if (outcome.unauthorized && refreshOnce()) {
                        outcome = openApiCall(cleanId, group, active, usage)
                    }
                    if (outcome.unauthorized) throw TidalSessionException("Tidal sign-in expired. Sign in again.")
                    if (outcome.resolved != null) return outcome
                    last = outcome
                    if (outcome.rateLimited) return outcome
                    if (!outcome.preview && outcome.status in 200..299) break
                }
            }
            return last
        }

        if (atmosWanted && cleanId !in noAtmosTracks) {
            val outcome = openApiAll(listOf("EAC3_JOC"))
            if (outcome.resolved != null) return outcome.resolved
            if (!outcome.unauthorized && outcome.status in 200..499 && !outcome.rateLimited) {
                rememberNoAtmos(cleanId)
            }
        }

        val steps = if (lossless) {
            listOf("HI_RES_LOSSLESS", "LOSSLESS", "HIGH")
        } else {
            listOf("HIGH", "LOW")
        }
        var fallback: TidalResolved? = null
        for (step in steps) {
            val attempt = playback(step)
            val found = attempt.resolved ?: continue
            if (found.format.isLossless == true || found.format.isDolbyAtmos) return found
            if (fallback == null || betterLossy(found.format, fallback.format)) fallback = found
        }

        if (lossless && fallback?.format?.isLossless != true) {
            val hires = openApiAll(listOf("FLAC_HIRES", "FLAC"))
            hires.resolved?.takeIf { it.format.isLossless == true }?.let { return it }
        }
        return fallback
    }

    private fun rememberNoAtmos(trackId: String) {
        if (noAtmosTracks.size >= NO_ATMOS_LIMIT) noAtmosTracks.clear()
        noAtmosTracks += trackId
    }

    private fun betterLossy(candidate: StreamFormat, current: StreamFormat): Boolean {
        if (candidate.isDolbyAtmos != current.isDolbyAtmos) return candidate.isDolbyAtmos
        val rate = (candidate.sampleRateHz ?: 0).compareTo(current.sampleRateHz ?: 0)
        if (rate != 0) return rate > 0
        return (candidate.kbps ?: 0) > (current.kbps ?: 0)
    }

    private fun playbackUrl(trackId: String, step: String, country: String): String =
        "$API_BASE/v1/tracks/$trackId/playbackinfopostpaywall" +
            "?audioquality=${encode(step)}&playbackmode=STREAM&assetpresentation=FULL" +
            "&countryCode=${encode(country)}"

    private fun fetchPlayback(trackId: String, step: String, session: TidalAuthApi.Session): HttpAnswer {
        val url = playbackUrl(trackId, step, session.countryCode)
        return get(url, auth(session.tokenFor(step)))
    }

    internal fun parsePlayback(body: String, step: String, requestUrl: String): Attempt {
        val root = parseTidalObject(body) ?: return Attempt(status = 200)
        val encoded = root.tidalString("manifest")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Attempt(status = 200)
        val decodedBytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrNull()
            ?: return Attempt(status = 200)
        if (decodedBytes.isEmpty()) return Attempt(status = 200)
        val decoded = String(decodedBytes, Charsets.UTF_8)
        val mime = root.tidalString("manifestMimeType").orEmpty()
        val granted = root.tidalString("audioQuality")?.trim()?.takeIf { it.isNotEmpty() }
        if (mime.contains("dash", ignoreCase = true) || decoded.trimStart().startsWith("<")) {
            val resolved = dashResolved(
                xml = decoded,
                baseUrl = requestUrl,
                granted = granted ?: step,
                atmosRequested = false,
            ) ?: return Attempt(status = 200)
            return Attempt(resolved = resolved, status = 200)
        }
        val manifest = parseTidalObject(decoded) ?: return Attempt(status = 200)
        val first = manifest.tidalArray("urls")?.firstOrNull()
        val streamUrl = when (first) {
            is JsonObject -> first.tidalString("u") ?: first.tidalString("url")
            is JsonPrimitive -> first.content
            else -> null
        }?.trim()?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: return Attempt(status = 200)
        val codecs = manifest.tidalString("codecs").orEmpty().lowercase(Locale.ROOT)
        val effective = granted ?: step
        val format = when {
            codecs.contains("flac") -> StreamFormat(
                codec = "flac",
                sampleRateHz = 44100,
                bitDepth = 16,
            )
            codecs.contains("alac") -> StreamFormat(codec = "alac", sampleRateHz = 44100, bitDepth = 16)
            else -> StreamFormat(
                codec = "aac",
                kbps = when (effective.uppercase(Locale.ROOT)) {
                    "HIGH" -> 320
                    "LOW" -> 96
                    else -> null
                },
                sampleRateHz = 44100,
            )
        }
        return Attempt(
            resolved = TidalResolved(
                url = streamUrl,
                format = format,
                audioQuality = effective,
                audioMode = root.tidalString("audioMode") ?: "STEREO",
            ),
            status = 200,
        )
    }

    private fun dashResolved(
        xml: String,
        baseUrl: String?,
        granted: String,
        atmosRequested: Boolean,
    ): TidalResolved? {
        val analysis = TidalDash.analyze(xml) ?: return null
        if (analysis.protected) return null
        val rep = if (atmosRequested) {
            TidalDash.best(analysis, TidalDash.CodecKind.EC3)
        } else {
            val pool = TidalDash.Analysis(
                protected = analysis.protected,
                representations = analysis.representations.filter { it.codecKind != TidalDash.CodecKind.EC3 },
            )
            TidalDash.best(pool)
        } ?: return null
        val kind = when (rep.codecKind) {
            TidalDash.CodecKind.UNKNOWN, TidalDash.CodecKind.OTHER -> {
                val upper = granted.uppercase(Locale.ROOT)
                when {
                    rep.mimeType.contains("flac", ignoreCase = true) -> TidalDash.CodecKind.FLAC
                    rep.mimeType.contains("alac", ignoreCase = true) -> TidalDash.CodecKind.ALAC
                    upper == "HIGH" || upper == "LOW" -> TidalDash.CodecKind.AAC
                    upper.contains("LOSSLESS") || upper.contains("HI_RES") || (rep.sampleRate ?: 0) > 48000 ->
                        TidalDash.CodecKind.FLAC
                    else -> null
                }
            }
            else -> rep.codecKind
        } ?: return null
        val prepared = TidalDash.prepare(xml, baseUrl)
        val rateDefault = if (granted.contains("HI_RES", ignoreCase = true)) 96000 else 44100
        val format = when (kind) {
            TidalDash.CodecKind.FLAC -> {
                val rate = rep.sampleRate ?: TidalDash.sampleRate(xml) ?: rateDefault
                val depth = rep.bitDepth ?: TidalDash.bitDepth(xml, rate) ?: if (rate > 48000) 24 else 16
                StreamFormat(codec = "flac", sampleRateHz = rate, bitDepth = depth)
            }
            TidalDash.CodecKind.ALAC -> StreamFormat(
                codec = "alac",
                sampleRateHz = rep.sampleRate,
                bitDepth = rep.bitDepth,
            )
            TidalDash.CodecKind.EC3 -> StreamFormat(
                codec = "eac3-joc",
                kbps = rep.bandwidth?.let { (it / 1000L).toInt() },
                sampleRateHz = rep.sampleRate ?: 48000,
            )
            TidalDash.CodecKind.AAC -> StreamFormat(
                codec = "aac",
                kbps = rep.bandwidth?.let { (it / 1000L).toInt() } ?: when (granted.uppercase(Locale.ROOT)) {
                    "HIGH" -> 320
                    "LOW" -> 96
                    else -> null
                },
                sampleRateHz = rep.sampleRate ?: 44100,
            )
            TidalDash.CodecKind.OTHER, TidalDash.CodecKind.UNKNOWN -> return null
        }
        return TidalResolved(
            xml = prepared,
            format = format,
            audioQuality = if (kind == TidalDash.CodecKind.EC3) "DOLBY_ATMOS" else granted,
            audioMode = if (kind == TidalDash.CodecKind.EC3) "DOLBY_ATMOS" else "STEREO",
        )
    }

    // ---- OpenAPI trackManifests --------------------------------------------

    private fun openApiCall(
        trackId: String,
        formats: List<String>,
        session: TidalAuthApi.Session,
        usage: String,
    ): OpenApiOutcome {
        val query = buildString {
            append("manifestType=MPEG_DASH&uriScheme=DATA&usage=").append(usage).append("&adaptive=false")
            formats.forEach { append("&formats=").append(encode(it)) }
        }
        val url = "$OPENAPI_BASE/v2/trackManifests/${encode(trackId)}?$query"
        val headers = mapOf(
            "Authorization" to "Bearer ${session.hiresToken}",
            "Accept" to "application/vnd.api+json",
        )
        var answer = try {
            get(url, headers)
        } catch (e: TidalUnavailableException) {
            return OpenApiOutcome(reason = "network error")
        }
        var notReadyAttempts = 0
        while (answer.code == 401 && assetNotReady(answer.body) && notReadyAttempts < 1) {
            notReadyAttempts += 1
            answer = try {
                get(url, headers)
            } catch (e: TidalUnavailableException) {
                return OpenApiOutcome(reason = "network error")
            }
        }
        if (answer.code == 401 && assetNotReady(answer.body)) {
            return OpenApiOutcome(status = 404, reason = "asset not ready")
        }
        if (answer.code == 401) return OpenApiOutcome(status = 401, unauthorized = true)
        if (answer.code == 429) return OpenApiOutcome(status = 429, rateLimited = true)
        if (answer.code !in 200..299) return OpenApiOutcome(status = answer.code, reason = "HTTP ${answer.code}")
        val root = parseTidalObject(answer.body) ?: return OpenApiOutcome(status = answer.code, reason = "bad json")
        val attrs = root.tidalObject("data")?.tidalObject("attributes")
            ?: return OpenApiOutcome(status = answer.code, reason = "missing attributes")
        val offered = attrs.tidalArray("formats")
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.uppercase(Locale.ROOT) }
            .orEmpty()
        val preview = attrs.tidalString("trackPresentation")?.equals("PREVIEW", ignoreCase = true) == true
        if (preview) return OpenApiOutcome(status = answer.code, preview = true, reason = "preview")
        val xml = TidalDash.decodeDataUri(attrs.tidalString("uri"))
        if (xml == null) return OpenApiOutcome(status = answer.code, reason = "unreadable manifest")

        val wantsAtmos = formats.any { it.equals("EAC3_JOC", ignoreCase = true) }
        if (wantsAtmos) {
            if (offered.none { it == "EAC3_JOC" }) {
                return OpenApiOutcome(status = answer.code, reason = "Atmos not offered")
            }
            val resolved = dashResolved(xml, null, "DOLBY_ATMOS", atmosRequested = true)
            return OpenApiOutcome(resolved = resolved, status = answer.code)
        }

        val wantsFlac = offered.any { it == "FLAC_HIRES" || it == "FLAC" }
        if (!wantsFlac) return OpenApiOutcome(status = answer.code, reason = "FLAC not offered")
        val granted = if ("FLAC_HIRES" in offered) "HI_RES_LOSSLESS" else "LOSSLESS"
        val resolved = dashResolved(xml, null, granted, atmosRequested = false)
        return OpenApiOutcome(resolved = resolved, status = answer.code)
    }

    private fun assetNotReady(body: String): Boolean {
        val root = parseTidalObject(body) ?: return false
        val sub = root.tidalString("subStatus") ?: root.tidalString("sub_status")
        if (sub == "4005") return true
        val message = root.tidalString("userMessage").orEmpty().lowercase(Locale.ROOT)
        return message.contains("not ready for playback") || message.contains("asset is not ready")
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}
