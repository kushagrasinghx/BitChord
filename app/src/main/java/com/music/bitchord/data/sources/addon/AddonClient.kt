package com.music.bitchord.data.sources.addon

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.module.SharedCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * One addon server, and every question this app knows how to ask it.
 *
 * Three endpoints, all GETs returning JSON, none of them executing anything on
 * this side. Compare [ModuleManager][com.music.bitchord.data.sources.module.ModuleManager],
 * which has to fetch an index, download a JavaScript file per entry and stand
 * up a QuickJS interpreter to ask the same two questions — the whole of that
 * apparatus is what this protocol replaces with a URL.
 *
 * One instance is held per configured source, so the manifest and the answers
 * shaped by it survive across tracks. Everything is shared through
 * [SharedCalls] on a scope that outlives any one caller, for the reason set out
 * there at length: the callers above this are *designed* to give up, and a
 * request abandoned after it has already reached somebody's server is work
 * their server did for nobody.
 *
 * [pickedQuality] is the `quality` value the listener chose for this addon, or
 * null for the addon's first listed option. See [settingsFor] for when it applies.
 */
class AddonClient(rawBaseUrl: String, private val pickedQuality: String? = null) {

    /** Where this addon lives, with `/manifest.json` and trailing slashes off. */
    val baseUrl: String = normalizeBase(rawBaseUrl)

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val manifests = SharedCalls<AddonManifest>(MANIFEST_TTL_MS, calls, ::logReuse)
    private val searches = SharedCalls<AddonSearchResponse>(SEARCH_TTL_MS, calls, ::logReuse)
    private val streams = SharedCalls<AddonStream>(STREAM_TTL_MS, calls, ::logReuse)

    private fun logReuse(line: String) = TrackLog.d(TAG, line)

    /**
     * When this addon may be spoken to again, after it said it was being asked
     * too often.
     *
     * Per-instance and not per-request: a 429 is a statement about the server,
     * not about the one call that happened to draw it, so a search landing on
     * one holds back the stream lookup queued behind it too. Without that, a
     * fan-out simply re-trips the limiter with every sibling request and the
     * addon never gets the quiet it asked for.
     */
    @Volatile
    private var quietUntilMs = 0L

    /**
     * Whether this addon only answers the genuine app, so every request has to
     * carry [AddonAuth]'s token and proof.
     *
     * Learned rather than configured: the manifest declares `bitchordAuth`, or
     * a request comes back `401` with `WWW-Authenticate: BitChord`. Until then
     * nothing is sent, so an addon that never asked never sees a credential.
     */
    @Volatile
    private var authRequired = false

    // ── Manifest ──────────────────────────────────────────────────────────

    /**
     * What the addon says it is, or a failure explaining why it can't be used.
     *
     * The validation here is the gate the sources screen tests against, and it
     * is deliberately strict about exactly two things: an addon with no `id` is
     * not something that can be stored or told apart from another, and one that
     * does not declare both `search` and `stream` cannot take a track from a
     * query to audio. Failing at this point means the screen can say so while
     * the user is still looking at the URL they pasted, rather than the addon
     * being accepted and then silently returning nothing on every track.
     */
    suspend fun manifest(): Result<AddonManifest> = manifests.get(
        key = baseUrl,
        describe = { "▶ addon manifest(${redact(baseUrl)})" },
    ) {
        fetch<AddonManifest>(manifestUrl(baseUrl)).mapCatching { manifest ->
            if (manifest.id.isBlank()) {
                throw AddonException("That URL answered, but not with an addon manifest")
            }
            if (!manifest.isPlayable) {
                val declared = manifest.resources.joinToString(", ")
                throw AddonException("This addon declares $declared — BitChord needs search")
            }
            if (manifest.requiresBitChordAuth) authRequired = true
            manifest
        }.recoverCatching { failure ->
            // A manifest 404 is not "no such track", it is "no addon here" —
            // the one place the miss/fault distinction below has to be undone.
            if (failure is AddonNotFound) throw AddonException("No manifest at that URL")
            throw failure
        }
    }

    /**
     * Whether the search endpoint answers, asked without reference to a
     * manifest.
     *
     * The manifest is a *description* of an addon and the endpoints are the
     * addon. Most of the time the description is there and is accurate, and
     * reading it is cheaper than probing — but an addon that never published
     * one, or published it under a name nothing guessed, is still a perfectly
     * working addon, and refusing it because a document was missing is refusing
     * it for the wrong reason. So this exists as the second opinion: ask
     * `/search` and see whether something addon-shaped comes back.
     *
     * Returns the number of tracks in the answer. Zero is a success — an addon
     * that holds nothing for one query is answering correctly — so callers must
     * read the [Result] rather than the count.
     */
    suspend fun probeSearch(): Result<Int> =
        fetch<AddonSearchResponse>(endpoint(listOf("search"), mapOf("q" to PROBE_QUERY)))
            .map { it.tracks.size }

    // ── Search ────────────────────────────────────────────────────────────

    /**
     * Tracks the addon holds for [query].
     *
     * The protocol has no limit parameter — an addon returns what it returns —
     * so trimming the list is the caller's job. Nothing else here is negotiable
     * either: the spec fixes the path, the parameter name and the shape coming
     * back.
     *
     * [title] and [artist], when known, go along as their own parameters
     * beside `q`. `q` mixes the two into one string, so an addon cannot tell
     * which words name the singer; given them apart it can keep the right
     * recording of a title several artists have sung. An addon that does not
     * read them ignores them, as it does any unknown parameter.
     */
    suspend fun search(
        query: String,
        tier: String,
        title: String = "",
        artist: String = "",
    ): Result<List<AddonTrack>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        val params = settingsFor(tier) +
            listOf("title" to title.trim(), "artist" to artist.trim()).filter { it.second.isNotEmpty() }
        return searches.get(
            // The parameters are in the key because they are in the request:
            // the same query at a different quality is a different question,
            // and an addon whose catalogue differs by tier would otherwise
            // answer the second one with the first one's rows.
            key = keyOf(trimmed, params.toString()),
            describe = { "▶ addon search(${redact(baseUrl)}) q=\"$trimmed\" tier=$tier quality=${params[QUALITY_KEY]}" },
        ) {
            fetch<AddonSearchResponse>(endpoint(listOf("search"), params + ("q" to trimmed)))
        }.map { it.tracks }
    }

    // ── Stream ────────────────────────────────────────────────────────────

    /**
     * A playable URL for one of this addon's own track ids.
     *
     * [trackId] goes in as a path *segment* rather than being interpolated into
     * the string: an addon's ids are whatever its backend uses, and one holding
     * a `/` or a `?` would otherwise rewrite the request into a different
     * endpoint entirely.
     *
     * [stereoOnly] withholds the `?atmos=` hint — see [settingsFor]. It is for
     * a stereo row the listener picked by hand from the Addons search: there
     * `auto` is not an offer but an override, and the addon answers with the
     * Atmos sibling of the very row that was chosen over it.
     */
    suspend fun stream(trackId: String, tier: String, stereoOnly: Boolean = false): Result<AddonStream> {
        val params = settingsFor(tier, stereoOnly)
        return streams.get(
            key = keyOf(trackId, params.toString()),
            describe = { "▶ addon stream(${redact(baseUrl)}) id=$trackId tier=$tier quality=${params[QUALITY_KEY]}" },
        ) {
            fetch<AddonStream>(endpoint(listOf("stream", trackId), params))
        }
    }

    // ── Catalogs (Stremio-compatible browsing) ──────────────────────────────

    /**
     * One page of a catalog: `GET /catalog/{type}/{id}.json`, with Stremio's
     * path-embedded extras (`/catalog/{type}/{id}/skip=20.json`,
     * `/genre=Drama&skip=20.json`). Extras go in the path rather than the
     * query because that is what the reference servers parse.
     *
     * Like search, the declared settings travel along: a catalogue that
     * differs per quality tier answers for the tier asked for.
     */
    suspend fun catalog(
        type: String,
        id: String,
        skip: Int = 0,
        genre: String? = null,
        search: String? = null,
    ): Result<AddonCatalogPage> {
        if (type.isBlank() || id.isBlank()) return Result.success(AddonCatalogPage())
        val builder = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?: return Result.failure(AddonException("That is not a usable address"))
        builder.addPathSegment("catalog")
        builder.addPathSegment(type.trim())
        val extra = buildList {
            genre?.takeIf { it.isNotBlank() }?.let { add("genre=${encodeExtra(it.trim())}") }
            if (skip > 0) add("skip=$skip")
            search?.takeIf { it.isNotBlank() }?.let { add("search=${encodeExtra(it.trim())}") }
        }.joinToString("&")
        if (extra.isEmpty()) {
            builder.addPathSegment("${id.trim()}.json")
        } else {
            builder.addPathSegment(id.trim())
            builder.addEncodedPathSegment("$extra.json")
        }
        settingsFor(AddonClient.TIER_LOSSLESS).forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return fetch<AddonCatalogPage>(builder.build().toString())
    }

    /**
     * The detail answer for one catalog entry: `GET /meta/{type}/{id}.json`,
     * with the track id as a path segment for the same reason as [stream].
     */
    suspend fun meta(type: String, id: String): Result<AddonMeta?> {
        if (type.isBlank() || id.isBlank()) return Result.success(null)
        return fetch<AddonMetaResponse>(endpoint(listOf("meta", type, id), emptyMap()))
            .map { it.meta }
    }

    /**
     * The catalog file itself: a manifest-shaped document served as
     * `catalog.json`, validated to actually declare catalogs. Deliberately
     * uncached — it runs once when the source is added, and Home re-reads
     * it fresh so a changed server shows up without a reinstall.
     */
    suspend fun catalogManifest(): Result<AddonManifest> =
        fetch<AddonManifest>(catalogJsonUrl(baseUrl)).mapCatching { manifest ->
            if (manifest.id.isBlank()) {
                throw AddonException("That URL answered, but not with a catalog file")
            }
            if (manifest.catalogs.isEmpty()) {
                throw AddonException("That file declares no catalogs")
            }
            manifest
        }.recoverCatching { failure ->
            if (failure is AddonNotFound) throw AddonException("No catalog.json at that URL")
            throw failure
        }

    private fun encodeExtra(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    // ── Settings passthrough ──────────────────────────────────────────────

    /**
     * The query parameters that travel with every request.
     *
     * Two layers, and the order between them is the point. The addon's own
     * declared defaults go on first, because that is what the reference host
     * sends when the user has changed nothing, and an addon is entitled to
     * assume it. Then `quality` is set to what this app is actually asking for,
     * overriding a declared default of the same key — a request for lossless
     * that arrived carrying the manifest's `"default": "high"` is a request for
     * lossless that comes back at 320kbps.
     *
     * The value sent for `quality` comes from the addon's own list rather than
     * this app's. The tiers here are `LOSSLESS`/`HIGH`/`LOW`, and an addon
     * declaring a `quality` select of `high|normal|low` understands none of them
     * — sending `LOSSLESS` there is not a strong ask, it is an invalid value that
     * lands on the addon's fallback. Only when the manifest enumerates nothing is
     * the tier name sent as-is, which is what the reference host does
     * unconditionally.
     *
     * Asking for the best it can get, the app sends the listener's pick for this
     * addon, or the first option listed when there is none. Matching on the word
     * `lossless` is not good enough here: an addon may use it for its CD tier and
     * list better ones above it. A pick the addon has since stopped listing is
     * dropped, since it would land on the addon's fallback; with no manifest in
     * hand there is nothing to judge it against, so it goes as chosen.
     *
     * A lower tier is a setting saying what a file may cost — a download kept at
     * High or Standard — and a pick does not get to overrule it, so that goes to
     * [matchTier] instead.
     *
     * The manifest is read best-effort. It is normally already in hand — it was
     * fetched to add the addon in the first place, and is shared and cached —
     * but an addon whose manifest is briefly unreachable while its search
     * endpoint is fine should still be searchable, one tier hint the poorer,
     * rather than failing outright on a document nothing here strictly needs.
     *
     * Last comes `atmos`, which is the one parameter here that is not about
     * quality. See [atmosHint].
     */
    private suspend fun settingsFor(tier: String, stereoOnly: Boolean = false): Map<String, String> {
        val manifest = manifest().getOrNull()
        val declared = manifest?.settings.orEmpty()
        val params = LinkedHashMap<String, String>()
        declared.forEach { setting ->
            val key = setting.key.takeIf { it.isNotBlank() } ?: return@forEach
            setting.defaultValue?.let { params[key] = it }
        }
        if (tier.isNotBlank()) {
            val options = declared.firstOrNull { it.key == QUALITY_KEY }
                ?.options.orEmpty()
                .mapNotNull { it.stringValue }
            val chosen = when {
                tier != TIER_LOSSLESS -> matchTier(tier, options)
                manifest == null -> pickedQuality
                else -> pickedQuality?.takeIf { it in options } ?: options.firstOrNull()
            }
            params[QUALITY_KEY] = chosen ?: tier
        }
        if (stereoOnly) {
            // Asked for the stereo mix by name, so nothing that lets the addon
            // swap in an immersive one: no hint, and a declared `atmos`
            // setting pinned to its "off" value rather than its default.
            val atmosSetting = declared.firstOrNull { it.key == ATMOS_KEY }
            if (atmosSetting == null) {
                params.remove(ATMOS_KEY)
            } else {
                params[ATMOS_KEY] = atmosSetting.options
                    .mapNotNull { it.stringValue }
                    .firstOrNull { ATMOS_OFF.matches(it) }
                    ?: ATMOS_NEVER
            }
        } else {
            atmosHint()?.let { params.putIfAbsent(ATMOS_KEY, it) }
        }
        return params
    }

    /**
     * `auto` when this device and this user both want immersive audio, null
     * otherwise — the standard `?atmos=` hint the spec defines for hosts.
     *
     * Without it an addon holding an Atmos mix has no way to know it may serve
     * one, so it takes its default branch and sends stereo. That is the whole
     * of why BitChord never heard Atmos from an addon: not a detection bug —
     * [AddonStream.isDolbyAtmos] reads every spelling an addon sends — but a
     * question that was never asked.
     *
     * Three things about the shape of this are deliberate:
     *
     *  - **The value is exactly `auto`.** `1`/`true` select the spec's *strict*
     *    mode, where a track with no immersive mix is an error rather than a
     *    stereo answer — which would turn every ordinary track on an
     *    Atmos-capable addon into a miss. `auto` is try-Atmos-then-stereo.
     *  - **It is asked for, not asserted.** Both gates are the same two the
     *    playback side enforces in
     *    [ModuleSource.unplayable][com.music.bitchord.data.sources.ModuleSource.unplayable],
     *    so an addon is only ever offered Atmos when an Atmos answer would
     *    actually be accepted. With either gate shut the parameter is absent
     *    entirely and the addon's own default — stereo — stands.
     *  - **[putIfAbsent], never an override.** An addon that declared its own
     *    `atmos` setting has said what it wants; the manifest's default wins
     *    and this adds nothing. Addons that have never heard of the parameter
     *    ignore it, which is the same basis on which `quality` is already sent
     *    unconditionally.
     *
     * Nothing here names a particular addon. The decoder probe is cached per
     * process and the settings read is a flow's current value, so this costs
     * nothing on the IO thread it already runs on.
     */
    private fun atmosHint(): String? {
        val wanted = DeviceCodecs.atmosWanted
        return if (wanted) ATMOS_AUTO else null
    }

    /**
     * The option in [options] that best answers a request below the top tier,
     * or null when the addon enumerated nothing to choose from.
     *
     * Matched on what an option *says* rather than on its position, so an addon
     * listing its tiers best-first and one listing them worst-first are both
     * read correctly. Failing a word match it falls to the first option listed,
     * which an addon that bothered to order them makes its recommended tier.
     */
    private fun matchTier(tier: String, options: List<String>): String? {
        if (options.isEmpty()) return null
        options.firstOrNull { it.equals(tier, ignoreCase = true) }?.let { return it }
        val wanted = if (tier.equals(TIER_LOW, ignoreCase = true)) LOW_WORDS else HIGH_WORDS
        return options.firstOrNull { option -> wanted.any { it in option.lowercase() } }
            ?: options.first()
    }

    // ── Transport ─────────────────────────────────────────────────────────

    /** `{base}/{segments…}?{params}`, with every part properly encoded. */
    private fun endpoint(segments: List<String>, params: Map<String, String>): String {
        val base = baseUrl.toHttpUrlOrNull()
            ?: throw AddonException("That is not a usable address")
        val builder = base.newBuilder()
        segments.forEach(builder::addPathSegment)
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build().toString()
    }

    private suspend inline fun <reified T> fetch(url: String): Result<T> =
        runCatching { json.decodeFromString<T>(body(url)) }
            .onFailure { failure ->
                if (failure is CancellationException) throw failure
                // A miss is not worth a line. Everything else is: this is the
                // only place that knows why an addon didn't answer.
                if (failure !is AddonNotFound) {
                    TrackLog.w(TAG, "  ✗ addon call failed ${redact(url)}: ${failure.message}")
                }
            }

    /**
     * One GET, with the addon's own back-pressure honoured.
     *
     * A 429 is waited out rather than surfaced, because the alternative is a
     * source that drops out of the walk the moment it gets busy — and every
     * caller above this reads a failure as "this addon does not have the
     * track", which is a different and wrong conclusion. `Retry-After` is
     * believed when sent; otherwise the wait doubles. Both are capped, so a
     * rate-limited addon delays a track rather than stalling it.
     *
     * A 404 is deliberately its own exception. On `/stream/{id}` it is the
     * protocol's way of saying this addon does not hold that recording, which
     * is precisely the miss the caller is equipped to handle and not something
     * to log as a fault.
     *
     * A `401` carrying `WWW-Authenticate: BitChord` is the addon asking for
     * [AddonAuth]. The request is sent again at once with credentials. If an
     * addon reports the token `expired` or `invalid_token`, one fresh token is
     * fetched and the request tried once more. Any other refusal is final and
     * says why. None of these retries count against the 429 budget.
     */
    private suspend fun body(url: String): String = withContext(Dispatchers.IO) {
        var attempt = 0
        var authRetries = 0
        var redirects = 0
        var currentUrl = url
        var authAllowed = true
        var rejectedToken: String? = null
        while (true) {
            (quietUntilMs - System.currentTimeMillis()).takeIf { it > 0 }?.let { delay(it) }

            val auth = if (authRequired && authAllowed) authHeaders(currentUrl, rejectedToken) else emptyMap()
            val request = Request.Builder().url(currentUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .apply { auth.forEach { (name, value) -> header(name, value) } }
                .build()

            var redirect: String? = null
            val wait = client.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    // Followed by hand because OkHttp strips only Authorization;
                    // the addon's token and proof are custom headers and would
                    // otherwise be replayed to whatever host a redirect names.
                    redirect = response.header("Location")
                        ?.let { addonRedirectTarget(currentUrl, it) }
                        ?: throw AddonException("Addon redirect without a usable Location")
                    RETRY_NOW
                } else {
                    val authChallenge = response.takeIf { it.code == 401 }
                        ?.header("WWW-Authenticate")
                        ?.takeIf { it.trimStart().startsWith("BitChord", ignoreCase = true) }
                    when {
                        response.isSuccessful ->
                            return@withContext response.body?.string()?.takeIf { it.isNotBlank() }
                                ?: throw AddonException("Empty response")
                        authChallenge != null -> {
                            if (!authAllowed) {
                                throw AddonException("Addon redirected to another host and asked for credentials")
                            }
                            val code = AUTH_ERROR.find(authChallenge)?.groupValues?.get(1)
                            when {
                                authRetries >= 2 -> throw AddonException(AddonAuth.rejectionMessage(code))
                                auth.isEmpty() -> authRequired = true
                                code == "expired" || code == "invalid_token" -> rejectedToken = auth[AddonAuth.TOKEN_HEADER]
                                else -> throw AddonException(AddonAuth.rejectionMessage(code))
                            }
                            authRetries++
                            RETRY_NOW
                        }
                        response.code == 404 -> throw AddonNotFound()
                        response.code >= 500 -> throw AddonUnavailable("HTTP ${response.code}")
                        response.code != 429 -> throw AddonException("HTTP ${response.code}")
                        attempt >= MAX_RETRIES -> throw AddonUnavailable("This addon is rate limiting BitChord")
                        else -> retryAfterMs(response.header("Retry-After"), attempt)
                    }
                }
            }
            redirect?.let { next ->
                redirects++
                if (redirects > MAX_REDIRECTS) throw AddonException("Addon redirected too many times")
                authAllowed = authAllowed && addonAuthStillAllowed(currentUrl, next)
                currentUrl = next
                continue
            }
            if (wait == RETRY_NOW) continue
            quietUntilMs = System.currentTimeMillis() + wait
            attempt++
        }
        @Suppress("UNREACHABLE_CODE")
        throw AddonException("unreachable")
    }

    /**
     * [AddonAuth]'s headers for [url]'s host. HTTPS only: over plain HTTP anyone
     * on the network could lift the token and a proof and replay them to this
     * addon within the proof's lifetime. The one exception is loopback, which
     * never leaves the machine, so an addon developer can test locally.
     */
    private suspend fun authHeaders(url: String, rejectedToken: String?): Map<String, String> {
        val parsed = url.toHttpUrlOrNull() ?: throw AddonException("Invalid addon URL")
        val loopback = parsed.host == "localhost" || parsed.host == "127.0.0.1" || parsed.host == "::1"
        if (!parsed.isHttps && !loopback) {
            throw AddonException("This addon asks for BitChord verification but isn't using HTTPS")
        }
        return AddonAuth.headersFor(parsed.host, rejectedToken)
    }

    /**
     * Whether this device can get [AddonAuth]'s credentials for this addon,
     * without asking the addon anything. What the sources screen shows when it
     * can't: a well-formed manifest says nothing about whether the auth service
     * will let this phone in (an unlocked bootloader, a revoked keybox).
     */
    suspend fun checkAuth(): Result<Unit> =
        runCatching { authHeaders(baseUrl, rejectedToken = null); Unit }
            .onFailure { if (it is CancellationException) throw it }

    /** How long to wait after a 429, from the header when it sent one. */
    private fun retryAfterMs(header: String?, attempt: Int): Long {
        val stated = header?.trim()?.toDoubleOrNull()?.times(1000)?.toLong()
        return (stated ?: (BACKOFF_BASE_MS shl attempt)).coerceIn(BACKOFF_BASE_MS, BACKOFF_CAP_MS)
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────

    /**
     * Everything held about this addon, dropped.
     *
     * Reached when the source is edited or removed, at which point the manifest
     * and every answer shaped by it describe a server that is no longer the one
     * selected.
     */
    fun clear() {
        manifests.clear()
        searches.clear()
        streams.clear()
        quietUntilMs = 0L
        authRequired = false
    }

    /**
     * Makes the next catalogue and stream lookups real requests without
     * disturbing a request already in flight.
     *
     * Used only for the listener's explicit "Upgrade quality" action. Normal
     * playback keeps those caches, but a manual retry must be able to recover
     * immediately from an addon which answered empty while one of its backends
     * was unavailable or handed out a URL that did not work.
     */
    fun clearCompletedTrackCalls() {
        searches.clearCompleted()
        streams.clearCompleted()
    }

    /** Parts joined length-prefixed, so no byte a part may contain can act as a delimiter. */
    private fun keyOf(vararg parts: String) = parts.joinToString("|") { "${it.length}:$it" }

    companion object {
        private const val TAG = "BitChord"

        /** The tiers [AddonSource][com.music.bitchord.data.sources.AddonSource] asks in. */
        const val TIER_LOSSLESS = "LOSSLESS"
        const val TIER_HIGH = "HIGH"
        const val TIER_LOW = "LOW"

        internal const val QUALITY_KEY = "quality"

        /** The spec's immersive-audio hint: `auto` normally, an "off" only for a stereo row picked by hand. */
        private const val ATMOS_KEY = "atmos"
        private const val ATMOS_AUTO = "auto"
        private const val ATMOS_NEVER = "0"
        private val ATMOS_OFF = Regex("0|false|off|no|none|never|stereo", RegexOption.IGNORE_CASE)

        private val HIGH_WORDS = listOf("high", "320", "normal", "standard")
        private val LOW_WORDS = listOf("low", "96", "128", "min")

        private const val MANIFEST_SUFFIX = "/manifest.json"

        /**
         * A base URL from whatever the user pasted.
         *
         * Both forms the spec names are accepted — `https://host/` and
         * `https://host/manifest.json` — because both are what people copy: an
         * addon's page lists one and the browser's address bar shows the other.
         * A token-bearing URL is left entirely intact apart from that filename,
         * since the token is *in the path* and every later call has to carry it.
         *
         * Any `.json` filename is stripped, not only `manifest.json`. The spec
         * names that one, but the box this comes from now accepts any JSON
         * document and identifies it — see [SourceFormats] — so a manifest
         * someone serves as `addon.json` should give the same base rather than
         * a base with a document on the end of it, which would send `/search`
         * to `…/addon.json/search`.
         */
        fun normalizeBase(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val lastSegment = trimmed.substringAfterLast('/', "")
            return if (lastSegment.endsWith(".json", ignoreCase = true) && trimmed.contains("://")) {
                trimmed.dropLast(lastSegment.length).trimEnd('/')
            } else {
                trimmed
            }
        }

        fun manifestUrl(base: String): String = "$base$MANIFEST_SUFFIX"

        private const val CATALOG_SUFFIX = "/catalog.json"

        /**
         * The catalog file from whatever the user pasted: a base URL, or the
         * file itself. Normalized like an addon base — any `.json` filename
         * is stripped — then the catalog filename is addressed.
         */
        fun catalogJsonUrl(base: String): String = "${normalizeBase(base)}$CATALOG_SUFFIX"

        /**
         * An addon URL with its path hidden, for logging.
         *
         * The path is what is sensitive here, which is the opposite of the
         * module index's redaction and for a concrete reason: this protocol
         * puts a user's private token in the path — `https://host/{token}/…` —
         * so a log line carrying the path carries the credential. The host is
         * kept, because it is what makes a line traceable to an addon at all
         * and it is not the secret.
         */
        fun redact(url: String): String =
            url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}/***" } ?: "***"

        /**
         * How long a manifest is trusted.
         *
         * The spec's own update story is "just update your server" — the host
         * re-fetches the manifest and users never reinstall — so this cannot be
         * cached for the session. Ten minutes picks up a new settings schema or
         * declared resource within one sitting, while costing one fetch across a
         * run of tracks.
         */
        const val MANIFEST_TTL_MS = 10 * 60 * 1000L

        /** Whether a catalogue holds a recording is not a fact that turns over minute to minute. */
        const val SEARCH_TTL_MS = 10 * 60 * 1000L

        /**
         * How long a stream URL is reused — short, because its expiry is not
         * ours to set. The spec has addons state `expiresAt`, and the reference
         * host assumes an hour when they don't; five minutes sits far enough
         * inside either to be certain, while still covering what actually
         * repeats: the two candidates one match tries in turn, and the second
         * look arriving at the same track moments later.
         */
        const val STREAM_TTL_MS = 5 * 60 * 1000L

        private const val MAX_RETRIES = 2
        private const val MAX_REDIRECTS = 3

        /** [body]'s "send again now": an auth handshake, not back-pressure. */
        private const val RETRY_NOW = -1L

        /** The `error="..."` parameter of a `WWW-Authenticate: BitChord` challenge. */
        private val AUTH_ERROR = Regex("""error="([^"]*)"""")
        private const val BACKOFF_BASE_MS = 500L
        private const val BACKOFF_CAP_MS = 8_000L

        private val USER_AGENT = "BitChord/v${com.music.bitchord.BuildConfig.VERSION_NAME}"

        /**
         * What [probeSearch] asks for. Deliberately an ordinary word rather
         * than a nonsense string: an addon is entitled to return nothing for a
         * query nobody could match, and a probe that reliably comes back empty
         * proves less than one that usually comes back full.
         */
        private const val PROBE_QUERY = "music"

        /**
         * The shared transport, with a ceiling on the whole call.
         *
         * Derived from [Http.transportClient] rather than [Http.client]: an
         * addon server must never receive the saved WebDAV credential, even
         * when its hostname happens to match the configured WebDAV server.
         * The transport still shares the connection pool, dispatcher and DNS
         * with the rest of the app. What is added is [OkHttpClient.Builder.callTimeout]:
         * the base client bounds each *read*, which a server dribbling a byte
         * at a time never trips, and an addon doing that would otherwise hold
         * a source-resolution slot indefinitely. The spec asks addons to
         * answer search in under five seconds and streams in under three; the
         * ceiling is wider than that because a TorBox-backed addon cold-caching
         * a long FLAC spends twenty to thirty seconds before it can answer at
         * all — thirty-two was the worst a real Nebula addon took, and 35 s
         * left no room once the call itself is added to the wait. The read
         * timeout is lifted above the ceiling for the same reason: that wait
         * is silence, not a slow trickle, so an inherited read timeout would
         * fire first and the ceiling here would never be reached.
         */
        internal val client: OkHttpClient by lazy {
            Http.transportClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .build()
        }
    }
}

/** Resolve a redirect against the URL that produced it; null when unusable. */
internal fun addonRedirectTarget(currentUrl: String, location: String): String? =
    currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString()

/** Credentials may only follow a redirect that stays on the same host. */
internal fun addonAuthStillAllowed(currentUrl: String, nextUrl: String): Boolean {
    val current = currentUrl.toHttpUrlOrNull() ?: return false
    val next = nextUrl.toHttpUrlOrNull() ?: return false
    return current.scheme.equals(next.scheme, ignoreCase = true) &&
        current.host.equals(next.host, ignoreCase = true) &&
        current.port == next.port
}

/**
 * Something about this addon or its URL that trying again will not fix — a
 * document that is not a manifest, an addon that cannot stream, a token that
 * is no longer accepted. Surfaced as
 * [SourceHealth.Rejected][com.music.bitchord.data.sources.SourceHealth.Rejected],
 * with a line fit to show a user.
 */
class AddonException(message: String) : Exception(message)

/**
 * The addon is momentarily not answering — down, overloaded, rate limiting.
 * Worth keeping switched on and worth asking again on the next track, which is
 * the whole distinction
 * [SourceHealth][com.music.bitchord.data.sources.SourceHealth] draws.
 */
class AddonUnavailable(message: String) : Exception(message)

/** The addon answered, and does not have what was asked for. A miss, not a fault. */
class AddonNotFound : Exception("Not held by this addon")
