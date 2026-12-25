package com.music.bitchord.data.sources.tidal

import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap

/**
 * Holds the small set of Tidal DASH manifests resolved in this process.
 *
 * Tidal returns manifests as base64 XML rather than as a URL, so the XML is
 * kept here under a content hash and handed to Media3 through the `tidal-dash`
 * URI scheme. No socket or local HTTP server is opened: the bytes stay in
 * memory and are read by [com.music.bitchord.playback.TidalManifestDataSource].
 *
 * Content-addressed and bounded. A manifest is a few kilobytes of XML, and 128
 * entries are far more than the queue or a download lookup can hold at once.
 */
object TidalDashStore {

    const val SCHEME = "tidal-dash"
    private const val HOST = "manifest"
    private const val MAX_MANIFESTS = 128

    private val entries = Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, ByteArray>?): Boolean =
                size > MAX_MANIFESTS
        },
    )

    /** Stores [xml] and returns a URL Media3 can open through the routing data source. */
    fun put(xml: String): String {
        val bytes = xml.toByteArray(Charsets.UTF_8)
        val key = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(32)
        entries[key] = bytes
        return "$SCHEME://$HOST/$key.mpd"
    }

    /** The bytes for [url], or null when [url] is not ours or has been evicted. */
    fun manifestBytes(url: String): ByteArray? {
        val key = keyOf(url) ?: return null
        return entries[key]
    }

    fun manifestText(url: String): String? =
        manifestBytes(url)?.toString(Charsets.UTF_8)

    fun isManifestUrl(url: String): Boolean = keyOf(url) != null

    private fun keyOf(url: String): String? {
        if (!url.startsWith("$SCHEME://", ignoreCase = true)) return null
        val path = url.substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/')
        if (!last.endsWith(".mpd", ignoreCase = true)) return null
        val key = last.substring(0, last.length - 4)
        if (key.length !in 16..64) return null
        if (!key.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return key
    }

    internal fun clear() = entries.clear()
}
