package com.music.bitchord.data.sources.monochrome

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.cleartextPermitted
import com.music.bitchord.data.sources.module.SharedCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Permanent client/config problem — retrying will not fix it. */
class MonochromeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Temporary upstream problem — down, rate-limited, or challenge-gated. */
class MonochromeUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

private val HI_RES_HINT = Regex("""hi[-_ ]?res|24[-_ ]?bit""", RegexOption.IGNORE_CASE)
private val ATMOS_HINT = Regex("""atmos|dolby|eac3[_-]?joc|ec-?3""", RegexOption.IGNORE_CASE)

@Serializable
data class MonochromeTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Int? = null,
    val artworkUrl: String? = null,
    val audioQuality: String = "",
    val audioModes: List<String> = emptyList(),
) {
    val isDolbyAtmos: Boolean
        get() = ATMOS_HINT.containsMatchIn("$audioQuality ${audioModes.joinToString(" ")}")

    val isHiRes: Boolean
        get() = HI_RES_HINT.containsMatchIn(audioQuality)
}

sealed interface MonochromeStream {
    val audioQuality: String
    val audioMode: String?
    val bitDepth: Int?
    val sampleRateHz: Int?
    val codec: String?

    data class Direct(
        val url: String,
        val mimeType: String?,
        override val codec: String?,
        override val audioQuality: String,
        override val audioMode: String?,
        override val bitDepth: Int?,
        override val sampleRateHz: Int?,
        val bitrateKbps: Int? = null,
        val headers: Map<String, String> = emptyMap(),
    ) : MonochromeStream

    data class DashMpd(
        val mpdXml: String,
        override val codec: String?,
        override val audioQuality: String,
        override val audioMode: String?,
        override val bitDepth: Int?,
        override val sampleRateHz: Int?,
    ) : MonochromeStream
}

/**
 * HTTP client for Monochrome / `hifi-api` backends and `instances.json` lists.
 *
 * Accepts either a single `hifi-api` base URL (e.g. `https://api.monochrome.tf`)
 * or a Monochrome `instances.json` document URL, rotating across working
 * instances automatically when an upstream node fails, rate-limits, or returns
 * an HTML anti-bot challenge page instead of JSON.
 */
class MonochromeClient(
    rawBaseUrl: String,
    httpClient: OkHttpClient = Http.transportClient,
    private val useTracksApi: Boolean = isMonochromeStBase(rawBaseUrl),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val cooldownThreshold: Int = DEFAULT_COOLDOWN_THRESHOLD,
) {
    val baseUrl: String = normalizeBase(rawBaseUrl)
    val isTracksApi: Boolean get() = useTracksApi
    private val tracksApiUsesDynamicEndpoints: Boolean = isMonochromeStBase(rawBaseUrl)
    private val requestClient: OkHttpClient = httpClient.newBuilder()
        .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val instancesCache = SharedCalls<List<String>>(INSTANCES_TTL_MS, calls, ::logReuse)
    private val searches = SharedCalls<List<MonochromeTrack>>(SEARCH_TTL_MS, calls, ::logReuse)
    private val streams = SharedCalls<MonochromeStream>(STREAM_TTL_MS, calls, ::logReuse)

    @Volatile
    private var lastWorkingInstance: String? = null

    @Volatile
    private var cooldownUntilMs: Long = 0L

    private val consecutiveFailures = AtomicInteger(0)

    fun isCoolingDown(): Boolean = cooldownUntilMs > clockMs()

    private fun resetFailures() {
        consecutiveFailures.set(0)
        cooldownUntilMs = 0L
    }

    private fun recordFailure(error: Throwable) {
        if (!shouldCountFailure(error)) return
        if (consecutiveFailures.incrementAndGet() >= cooldownThreshold) {
            cooldownUntilMs = clockMs() + COOLDOWN_MS
        }
    }

    private fun activeTracksBase(): String =
        if (tracksApiUsesDynamicEndpoints) MonochromeEndpoints.apiRoot() else baseUrl

    private fun logReuse(line: String) = TrackLog.d(TAG, line)

    // ── Health & Instances ────────────────────────────────────────────────

    suspend fun health(): Result<String> = runCatching {
        resetFailures()
        if (useTracksApi) {
            val payload = fetchTracksSearchJsonWithDiscovery(PROBE_QUERY, limit = 1)
            if (!looksLikeTracksApiSearch(payload)) {
                throw MonochromeException("monochrome.st did not answer with search JSON")
            }
            if (MonochromeSession.needsVerification.value) {
                throw MonochromeException("Verification required — tap Verify Monochrome below")
            }
            val host = activeTracksBase().toHttpUrlOrNull()?.host ?: "monochrome.st"
            return@runCatching host
        }
        val instances = resolveInstances()
        val (_, workingUrl) = callAcrossInstances(instances) { instance ->
            val payload = getJson(endpoint(instance, "search", mapOf("s" to PROBE_QUERY)))
            if (!looksLikeSearchPayload(payload)) {
                throw MonochromeException("That server did not answer with hifi-api search JSON")
            }
        }
        val host = workingUrl.toHttpUrlOrNull()?.host ?: workingUrl
        if (instances.size > 1) "$host (${instances.size} instances)" else host
    }

    suspend fun search(query: String): Result<List<MonochromeTrack>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        if (useTracksApi && isCoolingDown()) {
            return Result.failure(MonochromeUnavailable("Monochrome is cooling down after a failure"))
        }
        return searches.get(
            key = keyOf(trimmed),
            describe = { "▶ monochrome search(${redact(activeTracksBase())}) q=\"$trimmed\"" },
        ) {
            runCatching {
                if (useTracksApi) {
                    try {
                        val tracks = fetchTracksSearchTracksWithDiscovery(trimmed, limit = 20)
                        resetFailures()
                        tracks
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        recordFailure(e)
                        throw e
                    }
                } else {
                    val instances = resolveInstances()
                    val (tracks, _) = callAcrossInstances(instances) { instance ->
                        val payload = getJson(endpoint(instance, "search", mapOf("s" to trimmed)))
                        parseSearch(payload)
                    }
                    tracks
                }
            }.onFailure { if (it is CancellationException) throw it }
        }.also { result ->
            result.onFailure { failure ->
                if (failure !is CancellationException) {
                    TrackLog.w(TAG, "monochrome search failed (${redact(activeTracksBase())}): ${failure.message}")
                }
            }
        }
    }

    suspend fun track(trackId: String, quality: String): Result<MonochromeStream> {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return Result.failure(MonochromeException("Missing track id"))
        if (useTracksApi && isCoolingDown()) {
            return Result.failure(MonochromeUnavailable("Monochrome is cooling down after a failure"))
        }
        val requestedQuality = quality.ifBlank { if (useTracksApi) QUALITY_LOSSLESS else QUALITY_HI_RES }
        val sessionTag = if (useTracksApi) MonochromeSession.currentSession().orEmpty().take(8) else ""
        return streams.get(
            key = keyOf(cleanId, requestedQuality, sessionTag),
            describe = { "▶ monochrome track(${redact(activeTracksBase())}) id=$cleanId quality=$requestedQuality" },
        ) {
            runCatching {
                if (useTracksApi) {
                    try {
                        val stream = fetchTracksPlayStreamWithDiscovery(cleanId, requestedQuality)
                        resetFailures()
                        stream
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        recordFailure(e)
                        throw e
                    }
                } else {
                    val instances = resolveInstances()
                    val (stream, _) = callAcrossInstances(instances) { instance ->
                        val payload = getJson(
                            endpoint(instance, "track", mapOf("id" to cleanId, "quality" to requestedQuality)),
                        )
                        parseTrackStream(payload)
                    }
                    stream
                }
            }.onFailure { if (it is CancellationException) throw it }
        }.also { result ->
            result.onFailure { failure ->
                if (failure !is CancellationException) {
                    TrackLog.w(TAG, "monochrome stream failed for $cleanId (${redact(activeTracksBase())}): ${failure.message}")
                }
            }
        }
    }

    private suspend fun fetchTracksSearchTracksWithDiscovery(query: String, limit: Int): List<MonochromeTrack> {
        val currentBase = activeTracksBase()
        return try {
            fetchTracksSearchTracks(currentBase, query, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (tracksApiUsesDynamicEndpoints && shouldRefreshEndpoints(e) &&
                MonochromeEndpoints.refreshFromGitHub(httpClient = requestClient).getOrDefault(false)
            ) {
                fetchTracksSearchTracks(activeTracksBase(), query, limit)
            } else {
                throw e
            }
        }
    }

    /**
     * Queries both `/default/search/tracks` (native numeric catalog IDs) and
     * `/catalog/search/tracks` (broad metadata/topResults) in parallel and merges
     * unique candidates, putting native numeric IDs first.
     */
    private suspend fun fetchTracksSearchTracks(base: String, query: String, limit: Int): List<MonochromeTrack> =
        coroutineScope {
            val params = mapOf("q" to query, "limit" to limit.toString())
            suspend fun fetchEndpoint(segment: String): Result<JsonObject> = try {
                Result.success(getJson(tracksEndpoint(base, listOf(segment, "search", "tracks"), params)))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val catalogCall = async { fetchEndpoint("catalog") }
            val defaultCall = async { fetchEndpoint("default") }

            val firstIsDefault = select {
                defaultCall.onAwait { true }
                catalogCall.onAwait { false }
            }
            val defaultResult: Result<JsonObject>
            val catalogResult: Result<JsonObject>
            if (firstIsDefault) {
                defaultResult = defaultCall.await()
                val hasDefault = defaultResult.getOrNull()?.let(::parseTracksApiSearch).orEmpty().isNotEmpty()
                catalogResult = if (hasDefault) {
                    withTimeoutOrNull(SEARCH_MERGE_GRACE_MS) { catalogCall.await() }
                        ?: Result.failure(MonochromeUnavailable("Catalog search timed out behind fast default result"))
                } else {
                    catalogCall.await()
                }
            } else {
                catalogResult = catalogCall.await()
                val hasCatalog = catalogResult.getOrNull()?.let(::parseTracksApiSearch).orEmpty().isNotEmpty()
                defaultResult = if (hasCatalog) {
                    withTimeoutOrNull(SEARCH_MERGE_GRACE_MS) { defaultCall.await() }
                        ?: Result.failure(MonochromeUnavailable("Default search timed out behind catalog result"))
                } else {
                    defaultCall.await()
                }
            }
            catalogCall.cancel()
            defaultCall.cancel()

            val defaultTracks = defaultResult.getOrNull()?.let(::parseTracksApiSearch).orEmpty()
            val catalogTracks = catalogResult.getOrNull()?.let(::parseTracksApiSearch).orEmpty()
            if (defaultResult.isFailure && catalogResult.isFailure && defaultTracks.isEmpty() && catalogTracks.isEmpty()) {
                throw catalogResult.exceptionOrNull() ?: defaultResult.exceptionOrNull()!!
            }
            mergeSearchTracks(defaultTracks, catalogTracks)
        }

    private suspend fun fetchTracksSearchJsonWithDiscovery(query: String, limit: Int): JsonObject {
        val currentBase = activeTracksBase()
        return try {
            fetchTracksSearchJson(currentBase, query, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (tracksApiUsesDynamicEndpoints && shouldRefreshEndpoints(e) &&
                MonochromeEndpoints.refreshFromGitHub(httpClient = requestClient).getOrDefault(false)
            ) {
                fetchTracksSearchJson(activeTracksBase(), query, limit)
            } else {
                throw e
            }
        }
    }

    private suspend fun fetchTracksSearchJson(base: String, query: String, limit: Int): JsonObject {
        val catalogUrl = tracksEndpoint(base, listOf("catalog", "search", "tracks"), mapOf("q" to query, "limit" to limit.toString()))
        return try {
            getJson(catalogUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val fallbackUrl = tracksEndpoint(base, listOf("default", "search", "tracks"), mapOf("q" to query, "limit" to limit.toString()))
            getJson(fallbackUrl)
        }
    }

    private suspend fun fetchTracksPlayStreamWithDiscovery(trackId: String, requestedQuality: String): MonochromeStream {
        val currentBase = activeTracksBase()
        return try {
            fetchTracksPlayStream(currentBase, trackId, requestedQuality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (tracksApiUsesDynamicEndpoints && shouldRefreshEndpoints(e) &&
                MonochromeEndpoints.refreshFromGitHub(httpClient = requestClient).getOrDefault(false)
            ) {
                fetchTracksPlayStream(activeTracksBase(), trackId, requestedQuality)
            } else {
                throw e
            }
        }
    }

    private suspend fun fetchTracksPlayStream(base: String, trackId: String, requestedQuality: String): MonochromeStream {
        val q = when (requestedQuality.uppercase(Locale.ROOT)) {
            QUALITY_LOW -> "low"
            QUALITY_HIGH -> "high"
            else -> "lossless"
        }
        val listenUrl = tracksEndpoint(base, listOf("listen", trackId), mapOf("q" to q))
            .let { url -> attachSessionIfPresent(url, base) }
        val playUrl = tracksEndpoint(base, listOf("play", trackId), mapOf("q" to q))
            .let { url -> attachSessionIfPresent(url, base) }

        // Real monochrome.st deployments and `x:` IDs route natively through `/listen/{id}` (faster multi-source CDN);
        // keep `/play/{id}` first for mock/custom tracks-API servers on numeric IDs.
        val preferListen = tracksApiUsesDynamicEndpoints || ':' in trackId
        val firstError = try {
            if (preferListen) {
                return probeDirectAudioStream(listenUrl, q)
            } else {
                when (val playResult = fetchJsonOrAudioStream(playUrl, base, q)) {
                    is PlayOrDirect.Json -> return parseTracksPlayResponse(base, playResult.root, q)
                    is PlayOrDirect.Audio -> return playResult.stream
                }
            }
        } catch (e: MonochromeAuthRequiredException) {
            MonochromeSession.markNeedsVerification()
            throw MonochromeException("Monochrome verification required — tap Verify Monochrome in Sources", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }

        return try {
            if (preferListen) {
                when (val playResult = fetchJsonOrAudioStream(playUrl, base, q)) {
                    is PlayOrDirect.Json -> parseTracksPlayResponse(base, playResult.root, q)
                    is PlayOrDirect.Audio -> playResult.stream
                }
            } else {
                probeDirectAudioStream(listenUrl, q)
            }
        } catch (e: MonochromeAuthRequiredException) {
            MonochromeSession.markNeedsVerification()
            throw MonochromeException("Monochrome verification required — tap Verify Monochrome in Sources", e)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            throw firstError
        }
    }

    private fun shouldRefreshEndpoints(error: Throwable): Boolean {
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is UnknownHostException || cur is SSLException) return true
            if (cur is MonochromeException && (cur.message == "HTTP 404" || cur.message == "HTTP 410")) return true
            cur = cur.cause
        }
        return false
    }

    private fun shouldCountFailure(error: Throwable): Boolean {
        // 401 is handled by MonochromeSession.needsVerification; 404 on a single track is a track miss.
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is MonochromeAuthRequiredException) return false
            cur = cur.cause
        }
        if (error is MonochromeException && error.message == "HTTP 404") return false
        return error is MonochromeUnavailable || error is IOException || error is MonochromeException
    }

    private fun attachSessionIfPresent(url: String, base: String): String {
        val session = MonochromeSession.currentSession() ?: return url
        val parsed = url.toHttpUrlOrNull() ?: return url
        // Only attach on monochrome.st hosts or the configured base host (e.g. MockWebServer in tests).
        val baseHost = base.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
        val urlHost = parsed.host.lowercase(Locale.ROOT)
        if (!MonochromeSession.isProtectedHost(url) && urlHost != baseHost) return url
        return parsed.newBuilder().setQueryParameter("s", session).build().toString()
    }

    fun clearCompletedTrackCalls() {
        searches.clearCompleted()
        streams.clearCompleted()
    }

    fun clear() {
        instancesCache.clear()
        searches.clear()
        streams.clear()
        lastWorkingInstance = null
        cooldownUntilMs = 0L
        consecutiveFailures.set(0)
    }

    private suspend fun resolveInstances(): List<String> {
        if (!looksLikeInstanceDocumentUrl(baseUrl)) {
            return listOf(baseUrl)
        }
        return instancesCache.get(
            key = baseUrl,
            describe = { "▶ monochrome instances(${redact(baseUrl)})" },
        ) {
            runCatching {
                val payload = getJson(baseUrl)
                val parsed = parseInstanceUrls(payload)
                    .filter { it.startsWith("https://", ignoreCase = true) || cleartextPermitted(it) }
                if (parsed.isEmpty()) {
                    throw MonochromeException("No usable hifi-api instances listed in ${redact(baseUrl)}")
                }
                parsed
            }.onFailure { if (it is CancellationException) throw it }
        }.getOrThrow()
    }

    private suspend fun <T> callAcrossInstances(
        instances: List<String>,
        block: suspend (String) -> T,
    ): Pair<T, String> {
        val ordered = buildList {
            val preferred = lastWorkingInstance?.takeIf { it in instances }
            if (preferred != null) add(preferred)
            instances.forEach { if (it != preferred) add(it) }
        }
        var lastFailure: Throwable? = null
        for (instance in ordered) {
            try {
                val result = block(instance)
                lastWorkingInstance = instance
                return result to instance
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastFailure = e
                TrackLog.d(TAG, "monochrome instance ${redact(instance)} failed: ${e.message}")
            }
        }
        throw lastFailure ?: MonochromeUnavailable("No Monochrome instance answered")
    }

    private sealed interface PlayOrDirect {
        data class Json(val root: JsonObject) : PlayOrDirect
        data class Audio(val stream: MonochromeStream.Direct) : PlayOrDirect
    }

    private suspend fun fetchJsonOrAudioStream(
        url: String,
        base: String,
        requestedQ: String,
    ): PlayOrDirect {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, audio/*;q=0.9")
            .header("User-Agent", USER_AGENT)
            .build()

        return executeCancellable(requestClient.newCall(request)) { response ->
            if (!response.isSuccessful) {
                throw httpError(response.code)
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
            val body = response.body
            val resolvedAudioUrl = response.request.url.toString()
                .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: attachSessionIfPresent(url, base)
            if (isAudioContentType(contentType)) {
                return@executeCancellable PlayOrDirect.Audio(
                    buildDirectStream(
                        url = resolvedAudioUrl,
                        contentType = contentType,
                        xLossless = response.header("X-Lossless"),
                        xBitrate = response.header("X-Bitrate"),
                        head = ByteArray(0),
                        requestedQ = requestedQ,
                    ),
                )
            }
            val source = body.source()
            source.request(PROBE_BYTES)
            val head = source.buffer.clone().readByteArray(minOf(source.buffer.size, PROBE_BYTES))
            if (isAudioMagic(head)) {
                return@executeCancellable PlayOrDirect.Audio(
                    buildDirectStream(
                        url = resolvedAudioUrl,
                        contentType = contentType,
                        xLossless = response.header("X-Lossless"),
                        xBitrate = response.header("X-Bitrate"),
                        head = head,
                        requestedQ = requestedQ,
                    ),
                )
            }
            val raw = source.readUtf8()
            if (raw.isBlank()) throw MonochromeUnavailable("Empty response")
            val trimmed = raw.trimStart()
            if (!trimmed.startsWith("{")) {
                throw MonochromeUnavailable("Expected JSON but received non-JSON (possibly challenge-gated)")
            }
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }
                .getOrElse { throw MonochromeUnavailable("Unreadable JSON response", it) }
            PlayOrDirect.Json(obj)
        }
    }

    private suspend fun probeDirectAudioStream(url: String, requestedQ: String): MonochromeStream.Direct {
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            if (attempt > 0) delay(250L)
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-${PROBE_BYTES - 1}")
                .header("Accept", "audio/*, */*;q=0.8")
                .header("User-Agent", USER_AGENT)
                .build()

            val result = try {
                executeCancellable(requestClient.newCall(request)) { response ->
                    if (!response.isSuccessful) {
                        val err = httpError(response.code)
                        return@executeCancellable Result.failure<MonochromeStream.Direct>(err)
                    }
                    val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    val source = response.body.source()
                    source.request(PROBE_BYTES)
                    val head = source.buffer.readByteArray(minOf(source.buffer.size, PROBE_BYTES))
                    if ("text/html" in contentType || (!isAudioContentType(contentType) && !isAudioMagic(head))) {
                        return@executeCancellable Result.failure(MonochromeUnavailable("Non-audio response from /listen"))
                    }
                    val resolvedUrl = response.request.url.toString()
                        .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        ?: url
                    Result.success(
                        buildDirectStream(
                            url = resolvedUrl,
                            contentType = contentType,
                            xLossless = response.header("X-Lossless"),
                            xBitrate = response.header("X-Bitrate"),
                            head = head,
                            requestedQ = requestedQ,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
            result.getOrNull()?.let { return it }
            val err = result.exceptionOrNull()!!
            if (err is MonochromeAuthRequiredException ||
                err is java.io.InterruptedIOException ||
                (err is MonochromeException && err.message == "HTTP 404")
            ) {
                throw err
            }
            lastError = err
        }
        throw lastError ?: MonochromeUnavailable("Could not open Monochrome stream")
    }

    private fun httpError(code: Int): Throwable = when {
        code == 401 -> MonochromeAuthRequiredException()
        code == 403 || code == 429 || code >= 500 -> MonochromeUnavailable("HTTP $code")
        else -> MonochromeException("HTTP $code")
    }

    private suspend fun getJson(url: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()

        return executeCancellable(requestClient.newCall(request)) { response ->
            val raw = response.body.string()
            if (!response.isSuccessful) {
                throw httpError(response.code)
            }
            if (raw.isBlank()) throw MonochromeUnavailable("Empty response")
            val trimmed = raw.trimStart()
            if (!trimmed.startsWith("{")) {
                throw MonochromeUnavailable("Expected JSON but received non-JSON (possibly challenge-gated)")
            }
            runCatching { json.parseToJsonElement(raw).jsonObject }
                .getOrElse { throw MonochromeUnavailable("Unreadable JSON response", it) }
        }
    }

    private suspend inline fun <T> executeCancellable(
        call: Call,
        crossinline parse: (Response) -> T,
    ): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use { parse(it) }
                    if (cont.isActive) cont.resume(value)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        })
    }

    companion object {
        private const val TAG = "BitChord"
        private const val USER_AGENT = "BitChord/1.0"
        private const val PROBE_QUERY = "music"
        private const val INSTANCES_TTL_MS = 10 * 60_000L
        private const val SEARCH_TTL_MS = 10 * 60_000L
        private const val STREAM_TTL_MS = 5 * 60_000L
        private const val CALL_TIMEOUT_SEC = 12L
        private const val SEARCH_MERGE_GRACE_MS = 1_200L
        private const val PROBE_BYTES = 512L
        internal const val DEFAULT_COOLDOWN_THRESHOLD = 3
        internal const val COOLDOWN_MS = 60_000L

        const val QUALITY_HI_RES = "HI_RES_LOSSLESS"
        const val QUALITY_LOSSLESS = "LOSSLESS"
        const val QUALITY_HIGH = "HIGH"
        const val QUALITY_LOW = "LOW"

        internal val json = Json {
            isLenient = true
            ignoreUnknownKeys = true
            explicitNulls = false
            coerceInputValues = true
        }

        fun isMonochromeStBase(raw: String): Boolean =
            MonochromeEndpoints.isKnownMonochromeStHost(raw)

        fun normalizeBase(raw: String): String {
            val trimmed = raw.trim()
            val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed.trimEnd('/')
            if (MonochromeEndpoints.isKnownMonochromeStHost(trimmed)) {
                return MonochromeEndpoints.apiRoot()
            }
            val path = parsed.encodedPath.trimEnd('/')
            val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
            val portPart = if (parsed.port != defaultPort(parsed.scheme)) ":${parsed.port}" else ""
            return "${parsed.scheme}://${parsed.host}$portPart$path$query"
        }

        private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

        fun redact(url: String): String =
            url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}/***" } ?: "***"

        internal fun looksLikeInstanceDocumentUrl(url: String): Boolean {
            val path = url.substringBefore('?').lowercase(Locale.ROOT)
            return path.endsWith(".json")
        }

        internal fun endpoint(base: String, segment: String, params: Map<String, String>): String {
            val parsed = base.toHttpUrlOrNull() ?: throw MonochromeException("Invalid Monochrome URL")
            val builder = parsed.newBuilder()
                .addPathSegment(segment)
                // hifi-api routes are commonly mounted with a trailing slash (`/search/`, `/track/`).
                .addPathSegment("")
            params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
            return builder.build().toString()
        }

        internal fun tracksEndpoint(base: String, segments: List<String>, params: Map<String, String>): String {
            val parsed = base.toHttpUrlOrNull() ?: throw MonochromeException("Invalid Monochrome URL")
            val builder = parsed.newBuilder()
            segments.forEach(builder::addPathSegment)
            params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
            return builder.build().toString()
        }

        internal fun looksLikeTracksApiSearch(root: JsonObject): Boolean =
            root["tracks"] is JsonArray || root["topResults"] is JsonArray

        internal fun mergeSearchTracks(
            primary: List<MonochromeTrack>,
            secondary: List<MonochromeTrack>,
        ): List<MonochromeTrack> {
            val combined = LinkedHashMap<String, MonochromeTrack>(primary.size + secondary.size)
            for (t in primary) combined.putIfAbsent(t.id, t)
            for (t in secondary) combined.putIfAbsent(t.id, t)
            val (native, external) = combined.values.partition { ':' !in it.id }
            return native + external
        }

        internal fun parseTracksApiSearch(root: JsonObject): List<MonochromeTrack> {
            val rawTracks = (root["tracks"] as? JsonArray).orEmpty()
            val topTracks = (root["topResults"] as? JsonArray).orEmpty().filter { element ->
                val obj = element as? JsonObject ?: return@filter false
                val type = obj["entityType"]?.jsonPrimitive?.contentOrNull
                type == null || type.equals("track", ignoreCase = true)
            }
            val out = LinkedHashMap<String, MonochromeTrack>(rawTracks.size + topTracks.size)
            for (element in rawTracks + topTracks) {
                val obj = element as? JsonObject ?: continue
                if (obj["playable"]?.jsonPrimitive?.booleanOrNull == false) continue

                val id = (obj["trackId"]?.jsonPrimitive?.contentOrNull
                    ?: obj["id"]?.jsonPrimitive?.contentOrNull)
                    ?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                if (id in out) continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: continue

                val artistNames = (obj["artistNames"] as? JsonArray).orEmpty().mapNotNull {
                    it.jsonPrimitive.contentOrNull?.trim()?.takeIf { n -> n.isNotEmpty() }
                }
                val artistObjs = (obj["artists"] as? JsonArray).orEmpty().mapNotNull { a ->
                    val aObj = a as? JsonObject ?: return@mapNotNull null
                    (aObj["name"]?.jsonPrimitive?.contentOrNull ?: aObj["displayName"]?.jsonPrimitive?.contentOrNull)
                        ?.trim()?.takeIf { it.isNotEmpty() }
                }
                val artist = artistNames.joinToString(", ").ifBlank { artistObjs.joinToString(", ") }

                val album = (obj["albumTitle"]?.jsonPrimitive?.contentOrNull
                    ?: obj["releaseTitle"]?.jsonPrimitive?.contentOrNull
                    ?: (obj["release"] as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull)
                    ?.trim().orEmpty()
                val rawArtwork = obj["artwork"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: obj["cover"]?.jsonPrimitive?.contentOrNull?.trim()
                val artwork = formatCoverUrl(rawArtwork)

                val rawDuration = obj["duration"]?.jsonPrimitive?.intOrNull
                val durationSec = rawDuration?.takeIf { it > 0 }?.let { d ->
                    if (d > 1000) kotlin.math.round(d / 1000.0).toInt() else d
                }

                out[id] = MonochromeTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    album = album,
                    durationSec = durationSec,
                    artworkUrl = artwork,
                    audioQuality = QUALITY_LOSSLESS,
                    audioModes = listOf("STEREO"),
                )
            }
            return out.values.toList()
        }

        private fun isAudioContentType(contentType: String): Boolean =
            contentType.startsWith("audio/") || "application/octet-stream" in contentType

        private fun isAudioMagic(head: ByteArray): Boolean {
            fun at(offset: Int, ascii: String) = head.size >= offset + ascii.length &&
                ascii.indices.all { head[offset + it] == ascii[it].code.toByte() }
            return at(0, "fLaC") || at(0, "OggS") || at(0, "ID3") || at(4, "ftyp") ||
                (at(0, "RIFF") && at(8, "WAVE")) ||
                (head.size >= 2 && head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0)
        }

        private fun buildDirectStream(
            url: String,
            contentType: String,
            xLossless: String?,
            xBitrate: String?,
            head: ByteArray,
            requestedQ: String,
        ): MonochromeStream.Direct {
            val lossless = when {
                xLossless?.equals("true", ignoreCase = true) == true -> true
                xLossless?.equals("false", ignoreCase = true) == true -> false
                "flac" in contentType -> true
                head.size >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() -> true
                else -> requestedQ == "lossless"
            }
            val bitrateKbps = xBitrate?.toIntOrNull()?.takeIf { it > 0 }
            val codec = when {
                "flac" in contentType || (head.size >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte()) -> "flac"
                "mpeg" in contentType || (head.size >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte()) -> "mp3"
                "mp4" in contentType || "aac" in contentType -> "aac"
                "ogg" in contentType -> "ogg"
                lossless -> "flac"
                else -> null
            }
            val resolvedMime = contentType.substringBefore(';').trim()
                .takeIf { it.startsWith("audio/") }
                ?: if (lossless) "audio/flac" else null
            return MonochromeStream.Direct(
                url = url,
                mimeType = resolvedMime,
                codec = codec,
                audioQuality = if (lossless) QUALITY_LOSSLESS else QUALITY_HIGH,
                audioMode = "STEREO",
                bitDepth = null,
                sampleRateHz = null,
                bitrateKbps = if (lossless) null else bitrateKbps,
                headers = mapOf("User-Agent" to USER_AGENT),
            )
        }

        internal fun parseTracksPlayResponse(
            base: String,
            root: JsonObject,
            requestedQ: String,
        ): MonochromeStream.Direct {
            val rawPath = root["url"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw MonochromeUnavailable("monochrome.st returned no stream URL")
            val parsedBase = base.toHttpUrlOrNull() ?: throw MonochromeException("Invalid Monochrome URL")
            val resolved = parsedBase.resolve(rawPath)?.toString()
                ?: throw MonochromeUnavailable("Unreadable stream URL from monochrome.st")
            val finalUrl = attachSessionForBase(resolved, base)

            val rawFormat = root["format"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            val lossless = root["lossless"]?.jsonPrimitive?.booleanOrNull ?: (requestedQ == "lossless")
            val bitrate = root["bitrate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val codec = when (rawFormat) {
                "flac" -> "flac"
                "mp3" -> "mp3"
                "m4a" -> "aac"
                "ogg" -> "ogg"
                else -> if (lossless) "flac" else null
            }
            val mimeType = when (rawFormat) {
                "flac" -> "audio/flac"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                else -> if (lossless) "audio/flac" else null
            }
            return MonochromeStream.Direct(
                url = finalUrl,
                mimeType = mimeType,
                codec = codec,
                audioQuality = if (lossless) QUALITY_LOSSLESS else QUALITY_HIGH,
                audioMode = "STEREO",
                bitDepth = null,
                sampleRateHz = null,
                bitrateKbps = if (lossless) null else bitrate,
                headers = mapOf("User-Agent" to USER_AGENT),
            )
        }

        private fun attachSessionForBase(url: String, base: String): String {
            val session = MonochromeSession.currentSession() ?: return url
            val parsed = url.toHttpUrlOrNull() ?: return url
            val baseHost = base.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
            val urlHost = parsed.host.lowercase(Locale.ROOT)
            if (!MonochromeSession.isProtectedHost(url) && urlHost != baseHost) return url
            return parsed.newBuilder().setQueryParameter("s", session).build().toString()
        }

        /**
         * Extracts `hifi-api` base URLs from a Monochrome `instances.json` object.
         * Supports both `{"apis":[{"url":"..."}]}` and `{"api":[...],"streaming":[...]}`.
         */
        internal fun parseInstanceUrls(root: JsonObject): List<String> {
            val urls = LinkedHashSet<String>()

            fun collectFrom(element: JsonElement?) {
                val arr = element as? JsonArray ?: return
                for (entry in arr) {
                    when (entry) {
                        is JsonPrimitive -> entry.contentOrNull?.let(::addIfHttpUrl)?.let(urls::add)
                        is JsonObject -> entry["url"]?.jsonPrimitive?.contentOrNull?.let(::addIfHttpUrl)?.let(urls::add)
                        else -> Unit
                    }
                }
            }

            collectFrom(root["apis"])
            collectFrom(root["streaming"])
            collectFrom(root["api"])
            return urls.toList()
        }

        private fun addIfHttpUrl(raw: String): String? {
            val normalized = normalizeBase(raw)
            val parsed = normalized.toHttpUrlOrNull() ?: return null
            return if (parsed.scheme == "https" || parsed.scheme == "http") normalized else null
        }

        internal fun looksLikeInstancesJson(root: JsonObject): Boolean {
            val hasApiList = root["apis"] is JsonArray || root["api"] is JsonArray || root["streaming"] is JsonArray
            return hasApiList && parseInstanceUrls(root).isNotEmpty()
        }

        internal fun looksLikeSearchPayload(root: JsonObject): Boolean {
            val data = root["data"] as? JsonObject
            return when {
                data?.get("items") is JsonArray -> true
                (data?.get("tracks") as? JsonObject)?.get("items") is JsonArray -> true
                root["items"] is JsonArray -> true
                else -> false
            }
        }

        internal fun parseSearch(root: JsonObject): List<MonochromeTrack> {
            val data = root["data"] as? JsonObject
            val items = (data?.get("items") as? JsonArray)
                ?: ((data?.get("tracks") as? JsonObject)?.get("items") as? JsonArray)
                ?: (root["items"] as? JsonArray)
                ?: return emptyList()

            return items.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                if (obj["allowStreaming"]?.jsonPrimitive?.booleanOrNull == false) return@mapNotNull null
                if (obj["streamReady"]?.jsonPrimitive?.booleanOrNull == false) return@mapNotNull null

                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null

                val artistsList = (obj["artists"] as? JsonArray).orEmpty().mapNotNull { artistEl ->
                    (artistEl as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
                val singleArtist = (obj["artist"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim()
                val artist = artistsList.joinToString(", ").ifBlank { singleArtist.orEmpty() }

                val albumObj = obj["album"] as? JsonObject
                val albumTitle = albumObj?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val rawCover = albumObj?.get("cover")?.jsonPrimitive?.contentOrNull?.trim()
                    ?: obj["cover"]?.jsonPrimitive?.contentOrNull?.trim()
                val artwork = formatCoverUrl(rawCover)

                val duration = obj["duration"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                val tags = ((obj["mediaMetadata"] as? JsonObject)?.get("tags") as? JsonArray)
                    .orEmpty()
                    .mapNotNull { it.jsonPrimitive.contentOrNull }
                val audioQuality = obj["audioQuality"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: tags.firstOrNull().orEmpty()
                val audioModes = buildList {
                    (obj["audioModes"] as? JsonArray).orEmpty().mapNotNullTo(this) {
                        it.jsonPrimitive.contentOrNull?.trim()?.takeIf { m -> m.isNotEmpty() }
                    }
                    obj["audioMode"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                }.distinct()

                MonochromeTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    album = albumTitle,
                    durationSec = duration,
                    artworkUrl = artwork,
                    audioQuality = audioQuality,
                    audioModes = audioModes,
                )
            }
        }

        internal fun formatCoverUrl(raw: String?): String? {
            val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) {
                return value
            }
            val hex = value.replace("-", "")
            if (hex.length != 32 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return null
            }
            val path = "${hex.substring(0, 8)}/${hex.substring(8, 12)}/${hex.substring(12, 16)}/${hex.substring(16, 20)}/${hex.substring(20, 32)}"
            return "https://resources.tidal.com/images/$path/1280x1280.jpg"
        }

        @Serializable
        private data class TidalBtsManifest(
            @SerialName("mimeType") val mimeType: String? = null,
            @SerialName("codecs") val codecs: String? = null,
            @SerialName("encryptionType") val encryptionType: String? = null,
            @SerialName("urls") val urls: List<String> = emptyList(),
        )

        internal fun parseTrackStream(root: JsonObject): MonochromeStream {
            val data = (root["data"] as? JsonObject) ?: root
            val errorMsg = data["detail"]?.jsonPrimitive?.contentOrNull
                ?: root["detail"]?.jsonPrimitive?.contentOrNull
                ?: data["error"]?.jsonPrimitive?.contentOrNull
                ?: root["error"]?.jsonPrimitive?.contentOrNull

            val audioQuality = data["audioQuality"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val audioMode = data["audioMode"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val bitDepth = data["bitDepth"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val sampleRate = data["sampleRate"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                ?.let { if (it < 1000) it * 1000 else it }

            val directUrl = data["OriginalTrackUrl"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: data["originalTrackUrl"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: data["url"]?.jsonPrimitive?.contentOrNull?.trim()

            val manifestMime = data["manifestMimeType"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            val encodedManifest = data["manifest"]?.jsonPrimitive?.contentOrNull?.trim()

            if (encodedManifest.isNullOrBlank()) {
                if (!directUrl.isNullOrBlank()) {
                    return MonochromeStream.Direct(
                        url = directUrl,
                        mimeType = null,
                        codec = codecFromQuality(audioQuality, audioMode, directUrl),
                        audioQuality = audioQuality,
                        audioMode = audioMode,
                        bitDepth = bitDepth,
                        sampleRateHz = sampleRate,
                    )
                }
                throw MonochromeUnavailable(errorMsg ?: "Monochrome returned no stream manifest")
            }

            val decoded = decodeBase64(encodedManifest)
            return when {
                manifestMime == "application/dash+xml" || decoded.trimStart().startsWith("<") -> {
                    if (Regex("<ContentProtection", RegexOption.IGNORE_CASE).containsMatchIn(decoded)) {
                        throw MonochromeException("Encrypted DASH stream is not playable")
                    }
                    MonochromeStream.DashMpd(
                        mpdXml = decoded,
                        codec = codecFromMpd(decoded, audioQuality, audioMode),
                        audioQuality = audioQuality,
                        audioMode = audioMode,
                        bitDepth = bitDepth,
                        sampleRateHz = sampleRate,
                    )
                }
                manifestMime == "application/vnd.tidal.bts" || decoded.trimStart().startsWith("{") -> {
                    val bts = runCatching { json.decodeFromString<TidalBtsManifest>(decoded) }
                        .getOrElse { throw MonochromeUnavailable("Unreadable BTS manifest", it) }
                    val encryption = bts.encryptionType?.trim().orEmpty()
                    if (encryption.isNotEmpty() && !encryption.equals("NONE", ignoreCase = true)) {
                        throw MonochromeException("Encrypted stream ($encryption) is not playable")
                    }
                    val streamUrl = bts.urls.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                        ?: throw MonochromeUnavailable("BTS manifest contained no playable URL")
                    val codec = normalizeCodec(bts.codecs)
                        ?: normalizeCodec(bts.mimeType?.substringAfterLast('/')?.substringBefore(';'))
                        ?: codecFromQuality(audioQuality, audioMode, streamUrl)
                    MonochromeStream.Direct(
                        url = streamUrl,
                        mimeType = bts.mimeType,
                        codec = codec,
                        audioQuality = audioQuality,
                        audioMode = audioMode,
                        bitDepth = bitDepth,
                        sampleRateHz = sampleRate,
                    )
                }
                else -> throw MonochromeUnavailable("Unsupported manifest mime type: ${manifestMime ?: "unknown"}")
            }
        }

        internal fun decodeBase64(encoded: String): String {
            val compact = encoded.filterNot(Char::isWhitespace)
            val bytes = runCatching { Base64.getDecoder().decode(compact) }
                .recoverCatching { Base64.getUrlDecoder().decode(compact) }
                .getOrElse { throw MonochromeUnavailable("Invalid base64 manifest", it) }
            return String(bytes, Charsets.UTF_8)
        }

        private fun normalizeCodec(raw: String?): String? {
            val c = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                c.startsWith("flac") -> "flac"
                c.startsWith("alac") -> "alac"
                c.startsWith("mp4a") || c == "aac" -> "aac"
                c == "eac3" || c == "ec-3" || c == "eac3-joc" || c == "ec3-joc" -> "eac3-joc"
                else -> c
            }
        }

        private fun codecFromMpd(mpdXml: String, audioQuality: String, audioMode: String?): String {
            val codecs = Regex("""\bcodecs\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
                .findAll(mpdXml)
                .mapNotNull { normalizeCodec(it.groupValues[1]) }
                .toList()
            when {
                "flac" in codecs -> return "flac"
                "alac" in codecs -> return "alac"
                codecs.isNotEmpty() -> return codecs.first()
            }
            return codecFromQuality(audioQuality, audioMode, "") ?: "flac"
        }

        private fun codecFromQuality(audioQuality: String, audioMode: String?, url: String): String? {
            val modeText = "${audioMode.orEmpty()} $audioQuality".uppercase(Locale.ROOT)
            if ("ATMOS" in modeText || "EAC3" in modeText || "EC-3" in modeText) return "eac3-joc"
            if ("LOSSLESS" in modeText || "FLAC" in modeText) return "flac"
            if ("HIGH" in modeText || "LOW" in modeText) return "aac"
            return url.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT)
                .takeIf { it in setOf("flac", "m4a", "mp4", "aac", "mp3", "ogg", "opus") }
        }

        private fun keyOf(vararg parts: String): String =
            parts.joinToString("|") { "${it.length}:$it" }

        /** Quick live probe used by [SourceFormats.identify] on a bare base URL. */
        suspend fun probe(baseUrl: String): Result<String> = MonochromeClient(baseUrl).health()
    }
}

private class MonochromeAuthRequiredException : Exception("HTTP 401")
