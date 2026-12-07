package com.music.bitchord.data.sources.addon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64

/**
 * An addon address shared without showing the host.
 *
 * The shareable form is base64url (no padding) of `{"url":"<base url>"}`,
 * e.g. `eyJ1cmwiOiJodHRwczovL2FkZG9uLmV4YW1wbGUuY29tIn0`.
 * The app accepts that blob anywhere it accepts an addon URL and decodes it
 * back to the base URL before doing anything else.
 *
 * Plain URLs and plain `{"url":"..."}` JSON keep working: [resolve] returns
 * them (decoded, for JSON) so every entry point only has to call one function.
 *
 * This is obfuscation, not encryption: anyone recognising base64 can decode
 * it. It hides the host from a casual glance while it travels (chat,
 * screenshot, QR) — never from the network, since serving still connects to
 * that host.
 */
object AddonUrlCodec {

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    /** Encodes [baseUrl] to the shareable blob. Inverse of [decode]. */
    fun encode(baseUrl: String): String {
        val payload = buildJsonObject { put("url", baseUrl.trim()) }
        val raw = json.encodeToString(JsonObject.serializer(), payload)
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    /**
     * The base URL inside [raw], or null when [raw] is not an encoded share.
     *
     * Accepts base64url and standard base64, with or without padding or
     * whitespace, with or without the `bitchord-addon://` prefix, plus plain
     * `{"url":"..."}` JSON pasted directly. Anything that is already a plain
     * URL returns null — it needs no decoding. Only `http(s)` results are
     * returned; anything else is treated as not-a-share.
     */
    fun decode(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) return urlFromJson(trimmed)
        var working = trimmed
        if (working.startsWith("bitchord", ignoreCase = true) && working.contains("://")) {
            // A share link may arrive as scheme#blob or scheme?c=blob.
            working = working.substringAfter("://").substringAfterLast('#')
            if (working.contains('?')) working = working.substringAfter('=')
        }
        working = working.filterNot { it.isWhitespace() }
        if (working.isEmpty() || working.contains("://")) return null
        if (working.length < 8 || working.any { it !in BASE64_CHARS }) return null
        val padded = working + "=".repeat((4 - working.length % 4) % 4)
        val decoded = runCatching {
            Base64.getUrlDecoder().decode(padded)
        }.recoverCatching {
            Base64.getDecoder().decode(padded)
        }.getOrNull()?.toString(Charsets.UTF_8)?.trim().orEmpty()
        if (decoded.isEmpty()) return null
        if (decoded.startsWith("{")) return urlFromJson(decoded)
        return decoded.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    /** [decode] when [raw] is a share, else [raw] untouched. */
    fun resolve(raw: String): String {
        if (raw.isBlank()) return raw
        return decode(raw) ?: raw
    }

    private fun urlFromJson(text: String): String? {
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return null
        val value = listOf("url", "baseUrl").firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        } ?: return null
        return value.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private const val BASE64_CHARS =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=_-"
}
