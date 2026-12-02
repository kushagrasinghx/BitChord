package com.music.bitchord.data.lyrics

import kotlinx.serialization.Serializable
import java.util.UUID

/** How the provider is spoken to: the LRCLIB API, or BitChord's own manifest. */
@Serializable
enum class CustomLyricsKind { LRCLIB, MANIFEST }

/**
 * A listener-supplied lyrics provider: any endpoint speaking the LRCLIB API
 * (`GET /get` keyed on artist, title and duration, plus `GET /search` when
 * that misses) — a self-hosted instance, a mirror, anything compatible —
 * or a server described by BitChord's own manifest ([CustomLyricsKind.MANIFEST]).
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
    /** Defaults to LRCLIB, so providers saved before kinds existed keep working. */
    val kind: CustomLyricsKind = CustomLyricsKind.LRCLIB,
    /** Where the manifest file lives; only set for [CustomLyricsKind.MANIFEST]. */
    val manifestUrl: String? = null,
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

        /**
         * Builds a manifest-backed provider: fetches the manifest file,
         * validates it, and resolves its query endpoint. The listener's
         * label wins; a blank one falls back to the manifest's own name.
         */
        suspend fun fromManifest(rawUrl: String, label: String): CustomLyricsProvider {
            val manifestUrl = normalizeBaseUrl(rawUrl)
            val doc = LyricsManifest.fetchDocument(manifestUrl)
            val queryBase = LyricsManifest.resolveQueryBase(manifestUrl, doc.query)
            // The manifest may point anywhere, including nowhere useful.
            normalizeBaseUrl(queryBase)
            return CustomLyricsProvider(
                label = validatedLabel(label.ifBlank { doc.name }),
                baseUrl = queryBase,
                kind = CustomLyricsKind.MANIFEST,
                manifestUrl = manifestUrl,
            )
        }
    }
}

class CustomLyricsProviderError(message: String) : Exception(message)
