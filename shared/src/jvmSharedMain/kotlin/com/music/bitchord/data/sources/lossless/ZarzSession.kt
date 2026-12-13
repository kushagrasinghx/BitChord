@file:OptIn(kotlin.time.ExperimentalTime::class, kotlin.uuid.ExperimentalUuidApi::class, kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.music.bitchord.data.sources.lossless

import com.music.bitchord.data.TrackLog
import com.music.bitchord.platform.HttpRequest
import com.music.bitchord.platform.HttpResponse
import com.music.bitchord.platform.NetHttp
import com.music.bitchord.platform.ioDispatcher
import io.ktor.http.URLBuilder
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Where session records are kept. Each platform points these at its own
 * (preferably encrypted) store at startup; until then nothing persists.
 */
object LosslessStore {
    var read: (key: String) -> String? = { null }
    var write: (key: String, value: String?) -> Unit = { _, _ -> }

    /**
     * Saves a DASH manifest the provider handed over as text and returns a URL the player can
     * open it from, or null where the player can't play DASH (iOS) — the stream is passed over.
     */
    var manifestFile: (name: String, mpd: String) -> String? = { _, _ -> null }
}

/** The broker wants its one-time browser check (a captcha) before it will answer. */
class VerificationRequired(val url: String = "") : Exception("Verification required")

class ZarzException(message: String) : Exception(message)

/**
 * A signed session with the `api.zarz.moe` broker the SpotiFLAC / Mornye Tidal and Qobuz
 * extensions stream through (LGPL-3.0, github.com/mornyeapp/Mornye — `signed_session/`).
 *
 * The handshake: `/bootstrap` either hands back a session or a challenge URL; the challenge is a
 * captcha page that redirects to [CALLBACK] carrying a `grant`, which `/session/exchange` trades
 * for a session id and secret. Every call after that is HMAC-signed with a key that rolls every
 * [WINDOW_SECONDS]. The broker scopes a session to [appVersion], so each provider holds its own.
 */
class ZarzSession(val appVersion: String, private val userAgent: () -> String) {

    @Serializable
    private data class Record(
        @SerialName("install_id") val installId: String = randomHex(16),
        @SerialName("session_id") val sessionId: String = "",
        @SerialName("session_secret") val sessionSecret: String = "",
        @SerialName("expires_at") val expiresAt: String = "",
        // Whether this install ever held a session. A cleared record
        // keeps its install_id, which is all bootstrap needs, so a lost
        // session can still be silently re-granted; a never-verified
        // record must not bootstrap-attempt on every watcher tick.
        @SerialName("had_session") val hadSession: Boolean = false,
        @SerialName("issued_at_ms") val issuedAtMs: Long = 0L,
    ) {
        fun expiry(): Instant? = parseExpiry(expiresAt)
        fun usable(now: Instant) = sessionId.isNotBlank() && sessionSecret.isNotBlank() && (expiry()?.let { now < it } ?: true)
        fun cleared() = copy(sessionId = "", sessionSecret = "", expiresAt = "", issuedAtMs = 0L)
    }

    private val key = "zarz_session_" + appVersion.substringBefore('@')
    private val mutex = Mutex()

    /** When a renewal last failed, so a dead network is not retried on every call. */
    @Volatile private var lastRefreshFailureMs = 0L
    /** When a renewal last succeeded; see the throttle in [refreshResult]. */
    @Volatile private var lastRefreshSuccessMs = 0L
    @Volatile private var consecutiveRefusals = 0
    @Volatile private var breakerOpenUntilMs = 0L
    private val _refused = MutableStateFlow(false)
    /** Broker is refusing this session and renewal cannot get through: re-verify needed. */
    val refused: StateFlow<Boolean> get() = _refused
    private var record: Record = LosslessStore.read(key)
        ?.let { runCatching { json.decodeFromString(Record.serializer(), it) }.getOrNull() }
        ?: Record()
    private val _verified = MutableStateFlow(record.usable(Clock.System.now()))

    /** Whether a usable session is held, for the sources screens. */
    val verified: StateFlow<Boolean> get() = _verified

    private val _expiresAt = MutableStateFlow(record.expiry()?.takeIf { _verified.value }?.toEpochMilliseconds())
    /**
     * When the session held ends, as the broker stated it (epoch ms), or null when none is held or it states no end.
     * Moves later when the session is renewed, which happens by itself during its last hour of use.
     */
    val expiresAtMs: StateFlow<Long?> get() = _expiresAt

    private val _expired = MutableStateFlow(false)
    /** The last session ran out or was revoked (not [forget]); cleared once verified again or switched by hand. */
    val expired: StateFlow<Boolean> get() = _expired

    @Volatile private var lastLostNoticeMs = 0L
    private val _lost = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /**
     * Fires when a session the listener held is lost: past its end, or refused by the broker. Each platform turns
     * the source off and says so once. Not replayed (an old loss must not be reported twice); a listener that
     * starts after one, such as a session found expired at launch, reads [expired] — see
     * [com.music.bitchord.data.sources.LosslessSource.lossesOf].
     */
    val lost: SharedFlow<Unit> get() = _lost

    /**
     * Reports a session that has passed its end as lost without waiting for the next request: a capped quality never
     * makes one, and the sources screen would go on saying "Verified" for a session that no longer works.
     */
    fun check() {
        // Minutes past the stated end may still renew (see refreshResult);
        // only a long-dead session is reported lost here.
        // Never lose/toast from a clock check alone: a stated end (or a
        // missing one) is not proof the broker will refuse renewal.
        // renewOrCheck renews silently first; only its refusal loses.
        if (!record.usable(Clock.System.now())) _verified.value = false
    }

    /**
     * Renews a session in its last hour (no captcha), then [check]s it. Called by the expiry watcher, so a session
     * is extended even when nothing streams through it; requests alone would leave an idle one to run out.
     */
    suspend fun renewOrCheck() {
        // Only a broker refusal loses the session. A transient renewal
        // failure (network down at the wake) used to fall into check(),
        // which dropped a still-renewable session and toasted "expired"
        // minutes after verifying; keep it and let the next wake retry.
        // A refusal first tries a silent re-bootstrap: the broker often
        // grants a fresh session outright (no captcha) for a known install,
        // and that is what carries a short grant past a day unseen.
        if (refreshResult(onlyIfDue = true) == RefreshResult.Refused &&
            !trySilentRebootstrap()
        ) {
            _refused.value = true
            mutex.withLock { lose(record) }
        }
    }

    /**
     * Asks the broker for a fresh session without showing anything. True
     * only when it granted one outright; a captcha challenge is not followed
     * here — that stays the listener's explicit verify tap.
     */
    private var lastCaptchaRebootstrapMs = 0L

    suspend fun trySilentRebootstrap(): Boolean {
        // Bounded: a captcha answer is not retried from the watcher
        // every tick forever (that kept hitting /bootstrap and plausibly
        // kept the install flagged). One attempt an hour; a manual
        // verify resets it via save().
        val nowMs = Clock.System.now().toEpochMilliseconds()
        if (nowMs - lastCaptchaRebootstrapMs < 10L * 60 * 1000) return false
        // A cleared record (session lost, install_id retained) can still
        // be re-granted outright; only a never-verified install is held
        // back, so the watcher does not bootstrap a source nobody turned on.
        if (record.sessionId.isBlank() && !record.hadSession && !_expired.value) {
            TrackLog.d(TAG, "$appVersion: silent re-bootstrap skipped, never verified")
            return false
        }
        // Every outcome is logged: failure used to be silent, so a Copy
        // log could not tell captcha-demanded from network error from
        // the blank-session guard — exactly the Qobuz 428 report.
        val url = try {
            verificationUrl()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "$appVersion: silent re-bootstrap failed: ${e.message}")
            return false
        }
        if (url.isNotEmpty()) {
            lastCaptchaRebootstrapMs = Clock.System.now().toEpochMilliseconds()
            TrackLog.w(TAG, "$appVersion: silent re-bootstrap needs the browser check (captcha); verify needed in Settings > Sources, not retrying silently for 10m")
            return false
        }
        TrackLog.d(TAG, "$appVersion: silent re-bootstrap granted, verified until ${record.expiresAt}")
        consecutiveRefusals = 0
        breakerOpenUntilMs = 0L
        return true
    }

    /**
     * Renews now, whatever time is left (an expiry reminder was tapped): the new end (epoch ms), or null when there
     * was no session to renew or the broker refused, which leaves verifying again by hand.
     */
    suspend fun renewNow(): Long? {
        val result = refreshResult(onlyIfDue = false, respectBackoff = false)
        val renewed = result == RefreshResult.Renewed ||
            (result == RefreshResult.Refused && trySilentRebootstrap())
        return if (renewed) (_expiresAt.value ?: Clock.System.now().toEpochMilliseconds() + UNKNOWN_GRANT_MS) else null
    }

    /** Drops [stale] (if still the one held) and reports it lost. */
    private fun lose(stale: Record) {
        if (record != stale || stale.sessionId.isBlank()) return
        save(stale.cleared().copy(hadSession = true))
        _expired.value = true
        val nowMs = Clock.System.now().toEpochMilliseconds()
        // One notice per episode: silent cycles must not toast
        // "verification expired" every few minutes.
        if (nowMs - lastLostNoticeMs >= LOST_NOTICE_MIN_MS) {
            lastLostNoticeMs = nowMs
            _lost.tryEmit(Unit)
        }
    }

    /** Re-reads the store; platforms call this once [LosslessStore] is wired, in case it was read before. */
    fun reload() {
        record = LosslessStore.read(key)
            ?.let { runCatching { json.decodeFromString(Record.serializer(), it) }.getOrNull() }
            ?: record
        _verified.value = record.usable(Clock.System.now())
        _expiresAt.value = record.expiry()?.takeIf { _verified.value }?.toEpochMilliseconds()
        // Do NOT lose() here: a session found past its end at launch may
        // still renew silently, and losing it first cleared the record,
        // made renewal impossible and toasted "session expired" at 0s.
        // The expiry watcher's renewOrCheck decides, after asking.
    }

    private fun save(next: Record, manualVerify: Boolean = false) {
        record = if (next.usable(Clock.System.now())) next.copy(hadSession = true) else next
        LosslessStore.write(key, json.encodeToString(Record.serializer(), record))
        _verified.value = record.usable(Clock.System.now())
        _expiresAt.value = record.expiry()?.takeIf { _verified.value }?.toEpochMilliseconds()
        if (_verified.value) {
            _expired.value = false; _refused.value = false; consecutiveRefusals = 0; breakerOpenUntilMs = 0L; lastCaptchaRebootstrapMs = 0L
            if (record.issuedAtMs > 0L) lastRefreshSuccessMs = record.issuedAtMs
            if (manualVerify) lastLostNoticeMs = 0L
        }
    }

    /** Broker stated no end: assume a short grant and renew well before it. */
    private fun syntheticExpiry(): String {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val oldLife = record.expiry()?.let { it.toEpochMilliseconds() - record.issuedAtMs }?.takeIf { it in 60_000L..24L*60*60*1000 }
        return Instant.fromEpochMilliseconds(nowMs + (oldLife ?: UNKNOWN_GRANT_MS)).toString()
    }

    /** Drops the session by hand (the switch): no [lost] report, and no longer [expired]. */
    fun forget() {
        _expired.value = false
        lastLostNoticeMs = 0L
        save(record.cleared().copy(hadSession = false))
    }

    /**
     * The captcha page to show, or "" when the broker granted a session outright. Bootstrap is
     * unsigned; the `state` it carries is echoed back on the callback and is not checked here — the
     * grant is only ever read from a page this app opened itself.
     */
    /**
     * [callback] is where the page sends its grant: the default is caught inside an in-app WebView;
     * desktop passes a loopback URL so the check can run in the real browser, which the captcha
     * accepts where an embedded old WebKit does not.
     */
    suspend fun verificationUrl(callback: String = CALLBACK): String = mutex.withLock {
        val response = send(
            "GET",
            "$BASE/bootstrap?app_version=${appVersion.encodeURLParameter()}&install_id=${record.installId}",
            null,
            emptyMap(),
        )
        if (response.code !in 200..299) throw ZarzException("Verification service returned HTTP ${response.code}")
        val body = parse(response)
        val session = body.str("session_id")
        if (session.isNotBlank() && body.str("session_secret").isNotBlank()) {
            save(record.copy(sessionId = session, sessionSecret = body.str("session_secret"), expiresAt = expiryFrom(body, Clock.System.now().toEpochMilliseconds()).ifBlank { syntheticExpiry() }, issuedAtMs = Clock.System.now().toEpochMilliseconds()))
            return ""
        }
        val url = body.str("auth_url").ifBlank { body.str("challenge_url") }.ifBlank {
            body.str("challenge_id").takeIf { it.isNotBlank() }?.let {
                "$BASE/challenge?id=${it.encodeURLParameter()}&cb=${"$CALLBACK?cb_version=v2grant".encodeURLParameter()}"
            }
        } ?: throw ZarzException("Verification service returned neither a session nor a challenge")
        if (callback == CALLBACK) return url
        // As Mornye-Python's desktop flow: the challenge page with `cb` replaced outright.
        val builder = URLBuilder(body.str("challenge_url").ifBlank { url })
        builder.parameters["cb"] = callback
        builder.buildString()
    }

    /** Trades the grant from the captcha callback for a session. */
    suspend fun completeGrant(grant: String) = mutex.withLock {
        val body = buildJsonObject {
            put("grant", grant)
            put("install_id", record.installId)
            put("app_version", appVersion)
            put("platform", PLATFORM)
        }.toString()
        val response = send("POST", "$BASE/session/exchange", body, mapOf("Content-Type" to "application/json"))
        if (response.code !in 200..299) throw ZarzException("Verification was not accepted (HTTP ${response.code})")
        val fields = parse(response)
        if (fields.str("session_id").isBlank() || fields.str("session_secret").isBlank()) {
            throw ZarzException("Verification response held no session")
        }
        save(record.copy(sessionId = fields.str("session_id"), sessionSecret = fields.str("session_secret"), expiresAt = expiryFrom(fields, Clock.System.now().toEpochMilliseconds()).ifBlank { syntheticExpiry() }, issuedAtMs = Clock.System.now().toEpochMilliseconds()), manualVerify = true)
        TrackLog.d(TAG, "$appVersion: verified until ${record.expiresAt} (expires_in=${fields.str("expires_in")})")
    }

    /**
     * A signed POST to [path] under [BASE]. Throws [VerificationRequired] when the broker
     * refuses the held session even after a silent renewal (see [call]).
     */
    suspend fun post(path: String, body: JsonObject, headers: Map<String, String> = emptyMap()): JsonObject =
        call("POST", path, body.toString(), headers)

    /** A signed GET; [path] may carry a query, which (as in Mornye) is not part of the signature. */
    suspend fun get(path: String): JsonObject = call("GET", path, null, emptyMap())

    private suspend fun call(method: String, path: String, text: String?, headers: Map<String, String>): JsonObject {
        if (Clock.System.now().toEpochMilliseconds() < breakerOpenUntilMs) {
            TrackLog.w(TAG, "$appVersion: circuit open, refusing $path without a call (code=BREAKER_OPEN)")
            throw VerificationRequired()
        }
        refresh(onlyIfDue = true)
        var providerRetries = 0
        var refusalRetried = false
        var rebootstrapTried = false
        while (true) {
            val current = record
            if (!current.usable(Clock.System.now())) {
                // Just-expired is not lost: a short grant (~5 min) plus one
                // transient renewal failure used to drop the session here
                // and toast "verification over". Force one renewal first;
                // only a broker refusal (or a long-dead record) loses it.
                val expiry = current.expiry()
                val justExpired = expiry != null &&
                    Clock.System.now().toEpochMilliseconds() - expiry.toEpochMilliseconds() in 0..JUST_EXPIRED_MS
                if (justExpired && current.sessionId.isNotBlank()) {
                    when (refreshResult(onlyIfDue = false, respectBackoff = false, expected = current)) {
                        RefreshResult.Renewed -> continue
                        RefreshResult.Transient -> throw VerificationRequired()
                        RefreshResult.Refused -> if (trySilentRebootstrap()) continue
                    }
                }
                mutex.withLock { lose(current) }
                throw VerificationRequired()
            }
            val signed = signedHeaders(
                current, method, "/v2" + path.substringBefore('?'), text.orEmpty(),
                Clock.System.now().toEpochMilliseconds(), randomHex(12),
            )
            val json = if (text != null) mapOf("Content-Type" to "application/json") else emptyMap()
            val response = send(method, BASE + path, text, signed + json + headers)
            val error = runCatching { parse(response) }.getOrNull()
            val code = error?.str("code")?.uppercase().orEmpty()
            val origin = error?.str("origin")?.lowercase().orEmpty()
            when {
                response.code in 200..299 -> { consecutiveRefusals = 0; _refused.value = false; return parse(response) }
                response.code in setOf(502, 503, 504) && providerRetries < 2 -> {
                    // Any gateway/provider 5xx, not only the one exact
                    // code/origin pair: Starboy's /tickets 503s carried a
                    // different (or no) code and threw at once, every time.
                    // Back off longer each round; never refresh the session
                    // for a 503 — it is not a session problem.
                    providerRetries++
                    TrackLog.w(
                        TAG,
                        "$appVersion: HTTP ${response.code} for $path" +
                            " code=$code origin=$origin, retry $providerRetries",
                    )
                    delay(PROVIDER_RETRY_MS * providerRetries * providerRetries)
                }
                (response.code == 401 && code == "SESSION_INVALID") ||
                    response.code == 428 ||
                    response.code == 403 -> {
                    // A refusal is not yet a lost session: the broker also
                    // refuses when the network path changed under a held
                    // session (airplane mode + Wi-Fi, a new address), and
                    // dropping the session then demanded the captcha again
                    // and again. Renew silently once and retry; only a
                    // session the broker still refuses after a successful
                    // renewal is genuinely gone. If the renewal itself
                    // cannot get through, the session is kept until it
                    // truly expires and this call alone falls back.
                    //
                    // 403 is a refusal too: Tidal's /tickets answers it
                    // ("Forbidden") for a session the broker no longer
                    // honours, and treating it as a plain error meant no
                    // renewal was ever attempted — every ticket failed the
                    // same way while the sources screen said Verified.
                    // A 403 that survives a renewal is not proof the
                    // session is gone (it can be the capability or the
                    // provider being refused), so that call alone falls
                    // back and the session is kept, with the broker's own
                    // code logged so the next log names it.
                    TrackLog.w(
                        TAG,
                        "$appVersion: broker refused $path with HTTP ${response.code}" +
                            " code=$code origin=$origin",
                    )
                    if (!refusalRetried) {
                        refusalRetried = true
                        // Another call may already have renewed while this
                        // one was in flight, signed with the old secret.
                        // Retrying on the new record is enough; renewing
                        // again would rotate the secret under every other
                        // in-flight call and refuse them in turn — the
                        // cascade that renewed Qobuz twice in five seconds
                        // and then reported it expired.
                        if (record != current) continue
                        when (refreshResult(onlyIfDue = false, respectBackoff = false, expected = current)) {
                            RefreshResult.Renewed -> continue
                            RefreshResult.Refused -> {
                                // Renewal itself refused (401/403/428): session is
                                // dead server-side. Keeping it made every track
                                // hammer /tickets and show Upgrading forever with
                                // no re-verify prompt. Lose it: source switches
                                // off and the listener is told to verify again.
                                if (trySilentRebootstrap()) continue
                                _refused.value = true
                                mutex.withLock { lose(current) }
                                throw VerificationRequired()
                            }
                            RefreshResult.Transient -> {
                                // A 403 is kept-session by design; counting it
                                // toward the breaker turned two provider
                                // refusals into five minutes of
                                // VerificationRequired — indistinguishable
                                // from the session expiring.
                                if (response.code != 403) consecutiveRefusals++
                                if (consecutiveRefusals >= 3) {
                                    breakerOpenUntilMs = Clock.System.now().toEpochMilliseconds() + BREAKER_MS
                                    _refused.value = true
                                    TrackLog.w(TAG, "$appVersion: circuit open ${BREAKER_MS}ms after $consecutiveRefusals refusals")
                                }
                                if (response.code == 403) {
                                    throw ZarzException("HTTP 403 for $path: renewal could not get through")
                                }
                                throw VerificationRequired()
                            }
                        }
                    }
                    if (response.code != 403) consecutiveRefusals++
                    if (consecutiveRefusals >= 3) {
                        breakerOpenUntilMs = Clock.System.now().toEpochMilliseconds() + BREAKER_MS
                        _refused.value = true
                    }
                    if (response.code == 403) {
                        throw ZarzException(
                            "HTTP 403 for $path" +
                                (error?.str("error")?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()) +
                                " (code=$code origin=$origin, session kept)",
                        )
                    }
                    // Refused again after a successful renewal: this used
                    // to lose the session with no re-bootstrap attempt at
                    // all, the one lose path that never asked the broker
                    // for a fresh session. Ask once before giving up.
                    if (!rebootstrapTried) {
                        rebootstrapTried = true
                        if (trySilentRebootstrap()) continue
                    }
                    // Renewed, still refused, re-bootstrap needs the
                    // captcha: one clear verify state for the Sources
                    // screen, session lost once (one notice), and this
                    // provider stops being asked until verified again —
                    // it must not spam or slow the other provider.
                    _refused.value = true
                    TrackLog.w(TAG, "$appVersion: verify needed in Settings > Sources (captcha); not retrying silently")
                    mutex.withLock { lose(current) }
                    throw VerificationRequired()
                }
                else -> throw ZarzException(
                    "HTTP ${response.code} for $path" + (error?.str("error")?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()) +
                        " (code=$code origin=$origin)",
                )
            }
        }
    }

    /**
     * Mornye refreshes within the last hour of a session's life; a failure leaves the old one in use
     * and is not retried for [REFRESH_RETRY_MS] (unless [respectBackoff] is off, for a tapped
     * reminder), so a dead network neither hammers the broker nor stalls every search and stream
     * behind a renewal timeout. The watcher and later calls retry once the backoff passes.
     */
    private enum class RefreshResult { Renewed, Refused, Transient }
    private suspend fun refresh(onlyIfDue: Boolean, respectBackoff: Boolean = onlyIfDue, expected: Record? = null): Boolean =
        refreshResult(onlyIfDue, respectBackoff, expected) == RefreshResult.Renewed
    private suspend fun refreshResult(
        onlyIfDue: Boolean,
        respectBackoff: Boolean = onlyIfDue,
        expected: Record? = null,
    ): RefreshResult = mutex.withLock {
        // The record moved since the caller was refused: somebody else's
        // renewal already did this job, and renewing again would rotate
        // the secret under their retry.
        if (expected != null && record != expected) return@withLock RefreshResult.Renewed
        val now = Clock.System.now()
        if (respectBackoff && now.toEpochMilliseconds() - lastRefreshFailureMs < REFRESH_RETRY_MS) {
            TrackLog.d(TAG, "$appVersion: renewal backed off, not attempted")
            return@withLock RefreshResult.Transient
        }
        val expiry = record.expiry()
        // A session minutes past its stated end may still renew — the broker
        // is the authority, and refusing locally turned a short-lived grant
        // into a certain captcha. Only a long-dead or secret-less record is
        // refused without asking.
        val justExpired = expiry != null && now.toEpochMilliseconds() - expiry.toEpochMilliseconds() in 0..JUST_EXPIRED_MS
        if (!record.usable(now) && !justExpired) return@withLock RefreshResult.Refused
        // Renew in the last hour (Laya window; T-60/T-30 alarms + watcher
        // cover a closed app), so a session verified once
        // is extended during ordinary use and survives a day-plus without
        // the listener ever seeing "verification over". The throttle below
        // scales with time left so this does not rotate the secret often.
        val remainingMs0 = expiry?.let { it.toEpochMilliseconds() - now.toEpochMilliseconds() }
        val lifeMs = if (expiry != null && record.issuedAtMs > 0L) expiry.toEpochMilliseconds() - record.issuedAtMs else null
        // Renew before expiry, scaled to grant life: last hour for a
        // long grant, ~1/3 of life left for a ~5-minute grant (not at
        // the buzzer, where one slow broker call lost the session).
        val dueWindowMs = when {
            lifeMs != null && lifeMs > 0L -> minOf(60L*60*1000, maxOf(90_000L, lifeMs / 3))
            remainingMs0 != null -> minOf(60L*60*1000, maxOf(90_000L, remainingMs0 / 2))
            else -> UNKNOWN_GRANT_MS / 3
        }
        if (onlyIfDue && remainingMs0 != null && remainingMs0 > dueWindowMs) return@withLock RefreshResult.Transient
        // Short-lived sessions sit inside their "last hour" for their whole
        // life, so onlyIfDue fired on EVERY call: each renewal rotated the
        // secret under the parallel calls signed with the old one, they were
        // refused, and the refusal cascade reported the session expired
        // minutes after verifying. One proactive renewal a minute is plenty
        // unless the end is genuinely imminent.
        val remainingMs = remainingMs0
        val minIntervalMs = maxOf(30_000L, dueWindowMs / 2)
        if (onlyIfDue &&
            lastRefreshSuccessMs > 0L &&
            now.toEpochMilliseconds() - lastRefreshSuccessMs < minIntervalMs &&
            true
        ) return@withLock RefreshResult.Transient
        val text = buildJsonObject { put("install_id", record.installId) }.toString()
        val renewed = runCatching {
            val signed = signedHeaders(record, "POST", "/v2/session/refresh", text, now.toEpochMilliseconds(), randomHex(12))
            val response = send("POST", "$BASE/session/refresh", text, signed + ("Content-Type" to "application/json"))
            if (response.code in 200..299) {
                val fields = parse(response)
                save(
                    record.copy(
                        sessionId = fields.str("session_id").ifBlank { record.sessionId },
                        sessionSecret = fields.str("session_secret").ifBlank { record.sessionSecret },
                        // Laya: blank fields fall back to the old record.
                        // The broker states expires_at; expires_in is a
                        // catalogue field and arrives empty here. Keeping
                        // the old end makes it the next renewal deadline
                        // (watcher + T-60/T-30 alarms renew there) instead
                        // of an unknown end nothing can schedule against.
                        // No stated end on a successful refresh must
                        // NOT keep the old (near/past) end: that made a
                        // renewed session read expired ~5 min later.
                        expiresAt = expiryFrom(fields, now.toEpochMilliseconds())
                            .ifBlank { syntheticExpiry() },
                        issuedAtMs = now.toEpochMilliseconds(),
                    ),
                )
                TrackLog.d(TAG, "$appVersion: session renewed until ${record.expiresAt} (expires_in=${fields.str("expires_in")} expires_at=${fields.str("expires_at")})")
                RefreshResult.Renewed
            } else {
                TrackLog.w(TAG, "$appVersion: session refresh returned HTTP ${response.code}")
                if (response.code in listOf(401, 403, 428)) RefreshResult.Refused else RefreshResult.Transient
            }
        }.onFailure {
            // A cancelled refresh is not a failed one: the race that asked
            // for it was given up on, and recording a failure here backed
            // renewal off for two minutes, so the next refusal could not
            // renew and was reported as an expired session.
            if (it is CancellationException) throw it
            TrackLog.w(TAG, "$appVersion: session refresh failed: ${it.message}")
        }.getOrDefault(RefreshResult.Transient)
        if (renewed == RefreshResult.Renewed) {
            lastRefreshFailureMs = 0L
            lastRefreshSuccessMs = Clock.System.now().toEpochMilliseconds()
        } else if (renewed == RefreshResult.Transient) {
            // A 428 refusal is not a transient failure: counting it in
            // backoff made later tracks skip renewal entirely and throw
            // verify-required every few minutes (Krishna, 1.11.22).
            lastRefreshFailureMs = Clock.System.now().toEpochMilliseconds()
        }
        renewed
    }

    private suspend fun send(method: String, url: String, body: String?, headers: Map<String, String>): HttpResponse =
        withContext(ioDispatcher) {
            NetHttp.execute(
                HttpRequest(
                    url = url,
                    method = method,
                    headers = mapOf("Accept" to "application/json", "User-Agent" to userAgent()) + headers,
                    body = body?.encodeToByteArray(),
                    contentType = if (body != null) "application/json" else null,
                    callTimeoutMs = CALL_TIMEOUT_MS,
                ),
            )
        }

    private fun parse(response: HttpResponse): JsonObject = json.parseToJsonElement(response.text()).jsonObject

    private fun JsonObject.str(name: String): String = this[name]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()

    private fun signedHeaders(record: Record, method: String, path: String, body: String, nowMs: Long, nonce: String): Map<String, String> =
        signedHeaders(record.sessionId, record.sessionSecret, appVersion, method, path, body, nowMs, nonce)

    companion object {
        const val BASE = "https://api.zarz.moe/v2"
        /** Where the captcha page sends its grant. Never opened by the OS: the WebView catches it. */
        const val CALLBACK = "mornye://session-grant"
        private const val SCHEME = "ZARZ-HMAC-V1"
        private const val PREFIX = "X-Zarz-"
        private const val PLATFORM = "extension"
        private const val WINDOW_SECONDS = 300L
        private const val CALL_TIMEOUT_MS = 10_000L
        private const val PROVIDER_RETRY_MS = 700L
        private const val REFRESH_RETRY_MS = 30_000L
        private const val REFRESH_MIN_INTERVAL_MS = 60_000L
        private const val REFRESH_IMMINENT_MS = 90_000L
        private const val JUST_EXPIRED_MS = 10 * 60_000L
        private const val BREAKER_MS = 60_000L
        private const val UNKNOWN_GRANT_MS = 55L * 60 * 1000
        private const val LOST_NOTICE_MIN_MS = 60L * 60 * 1000
        private const val TAG = "Wavr"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * The broker's stated end, in whatever shape it arrived. A plain
         * [Instant.parse] silently answered null for an epoch number or a
         * space-separated timestamp, and null reads as "no end known":
         * proactive renewal then never fired (onlyIfDue skips a null expiry)
         * and the session died server-side on its own schedule — Qobuz
         * "expiring" minutes after verifying, with no renewal ever attempted.
         */
        fun parseExpiry(raw: String): Instant? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            text.toLongOrNull()?.let { n ->
                return when {
                    n > 10_000_000_000L -> Instant.fromEpochMilliseconds(n)
                    n > 1_000_000_000L -> Instant.fromEpochMilliseconds(n * 1000L)
                    else -> null
                }
            }
            runCatching { Instant.parse(text) }.getOrNull()?.let { return it }
            val iso = text.replace(' ', 'T')
            val withZone = if (iso.endsWith("Z") || iso.contains('+') || iso.count { it == '-' } > 2) iso else iso + "Z"
            return runCatching { Instant.parse(withZone) }.getOrNull()
        }

        /** `expires_at` when stated, else `expires_in` seconds from now, else blank. */
        fun expiryFrom(fields: JsonObject, nowMs: Long): String {
            val stated = fields["expires_at"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
            val statedMs = parseExpiry(stated)?.toEpochMilliseconds()
            // expires_in arrives empty, as a string, or as a double
            // depending on the grant; toLongOrNull alone read the last
            // two as "no end stated" and renewal timing went blind.
            val seconds = fields["expires_in"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.trim()?.toDoubleOrNull()?.toLong()?.takeIf { it > 0L }
            // Broker fields disagree in the wild; the later plausible
            // end wins so a stale short expires_at cannot kill a long
            // grant locally (renewal still runs well before either).
            val ends = listOfNotNull(statedMs, seconds?.let { nowMs + it * 1000L })
                .filter { it > nowMs - 60_000L }
            return ends.maxOrNull()?.let { Instant.fromEpochMilliseconds(it).toString() } ?: ""
        }

        /** The `grant` on a captcha callback, or null when [url] is not one. */
        fun grantFrom(url: String, callback: String = CALLBACK): String? {
            if (!url.startsWith(callback)) return null
            return url.substringAfter('?', "").split('&')
                .firstOrNull { it.startsWith("grant=") }
                ?.removePrefix("grant=")
                ?.decodeURLQueryComponent()
                ?.takeIf { it.isNotBlank() }
        }

        /** Hex SHA-256, as the broker hashes ticket resources and bodies. */
        fun sha256Hex(text: String): String = text.encodeUtf8().sha256().hex()

        /** Ported from Mornye's `protocol::signed_headers`; pure so it can be checked against fixed inputs. */
        fun signedHeaders(
            sessionId: String,
            sessionSecret: String,
            appVersion: String,
            method: String,
            path: String,
            body: String,
            nowMs: Long,
            nonce: String,
        ): Map<String, String> {
            val iso = Instant.fromEpochMilliseconds(nowMs).toString()
            val timestamp = iso.substringBefore('.').removeSuffix("Z") + "." + (nowMs % 1000).toString().padStart(3, '0') + "Z"
            val hash = sha256Hex(body)
            val window = (nowMs / 1000) / WINDOW_SECONDS
            val rolling = hmac(sessionSecret, "$window:$sessionId")
            val signing = listOf(SCHEME, method, path, "", hash, timestamp, nonce, sessionId, appVersion, PLATFORM).joinToString("\n")
            return mapOf(
                "Session" to sessionId,
                "Timestamp" to timestamp,
                "Nonce" to nonce,
                "Body-SHA256" to hash,
                "Signature" to hmac(rolling, signing),
                "App-Version" to appVersion,
                "Platform" to PLATFORM,
            ).mapKeys { PREFIX + it.key }
        }

        private fun hmac(key: String, message: String): String =
            message.encodeUtf8().hmacSha256(key.encodeUtf8()).base64Url().trimEnd('=')

        private fun randomHex(bytes: Int): String =
            (Uuid.random().toHexString() + Uuid.random().toHexString()).take(bytes * 2)
    }
}
