package com.music.bitchord.data.discord

import com.music.bitchord.data.model.youTubeThumbnailFallback
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves artwork into a URL Discord can consume in Android Rich Presence.
 *
 * Discord cannot fetch Android `content://` URIs or local `file://` paths. A
 * local track therefore contributes artwork only after an existing caller has
 * registered its publicly hosted copy with [remember]; without one the caller
 * should omit the large image, allowing Discord to show the application icon.
 * This resolver does not upload artwork or invent a hosting service.
 */
internal object DiscordArtwork {
    private val hostedCopies = ConcurrentHashMap<String, String>()

    /** Returns a valid public URL, or null when no safe artwork URL is known. */
    fun forSong(artwork: String?, localKey: String? = null): String? {
        val raw = artwork?.trim().orEmpty()
        if (isPublicHttpUrl(raw)) {
            val compatibleRendition = youTubeThumbnailFallback(raw) ?: raw
            return compatibleRendition.takeIf(::isPublicHttpUrl)
        }

        val key = localKey?.trim()?.takeIf(String::isNotEmpty)
            ?: raw.takeIf(String::isNotEmpty)
            ?: return null
        return hostedCopies[key]?.takeIf(::isPublicHttpUrl)
    }

    /** Registers an already-hosted public copy for a local artwork identifier. */
    fun remember(artKey: String, url: String?) {
        val key = artKey.trim()
        if (key.isEmpty()) return

        val publicUrl = url?.trim()?.takeIf(::isPublicHttpUrl)
        if (publicUrl == null) hostedCopies.remove(key) else hostedCopies[key] = publicUrl
    }

    /** Clears process-local registrations; intended for isolated tests. */
    internal fun clear() = hostedCopies.clear()

    private fun isPublicHttpUrl(value: String): Boolean {
        if (value.isEmpty()) return false
        return runCatching { URI(value) }.getOrNull()?.let { uri ->
            val scheme = uri.scheme
            val host = uri.host?.lowercase()
            scheme != null && (scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)) &&
                !host.isNullOrBlank() && uri.rawUserInfo == null &&
                host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local") &&
                uri.port <= 65535
        } == true
    }
}
