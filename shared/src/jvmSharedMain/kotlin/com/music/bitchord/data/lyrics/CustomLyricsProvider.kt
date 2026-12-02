package com.music.bitchord.data.lyrics

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * A listener-supplied lyrics provider: any endpoint speaking the LRCLIB API
 * (`GET /get` keyed on artist, title and duration, plus `GET /search` when
 * that misses) — a self-hosted instance, a mirror, anything compatible.
 * Raced alongside the built-ins on every lookup; a win is attributed to the
 * provider's [label]. Kept out of [LyricsSource] on purpose: that enum is
 * the fixed set the app ships, while these are the listener's own entries,
 * stored in settings and never in code.
 */
@Serializable
data class CustomLyricsProvider(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val baseUrl: String,
    val isEnabled: Boolean = true,
) {
    /** The host for display, falling back to the raw value when unusable. */
    val host: String
        get() = runCatching {
            normalizeBaseUrl(baseUrl).substringAfter("://").substringBefore("/")
        }.getOrDefault(baseUrl.trim())

    companion object {
        /** At most ten custom providers; more is a list nobody scrolls. */
        const val MAX_PROVIDERS = 10

        /**
         * Normalises a user-typed address to a bare `scheme://host[:port]`
         * base URL, throwing [CustomLyricsProviderError] when there is
         * nothing usable. A missing scheme means https.
         */
        fun normalizeBaseUrl(raw: String): String {
            var candidate = raw.trim().trimEnd('/')
            if (candidate.isEmpty()) throw CustomLyricsProviderError("enter a server address")
            if (!candidate.contains("://")) candidate = "https://$candidate"
            val schemeEnd = candidate.indexOf("://")
            val scheme = candidate.substring(0, schemeEnd).lowercase()
            if (scheme != "http" && scheme != "https") {
                throw CustomLyricsProviderError("address must start with http:// or https://")
            }
            val rest = candidate.substring(schemeEnd + 3)
            if (rest.isEmpty() || rest.contains(' ') || rest.contains('/')) {
                throw CustomLyricsProviderError("that address is not usable")
            }
            return "$scheme://$rest"
        }

        fun validatedLabel(raw: String): String {
            val label = raw.trim()
            if (label.isEmpty()) throw CustomLyricsProviderError("name this provider")
            return label.take(40)
        }
    }
}

class CustomLyricsProviderError(message: String) : Exception(message)
