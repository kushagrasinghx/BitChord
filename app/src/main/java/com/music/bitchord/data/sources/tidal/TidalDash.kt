package com.music.bitchord.data.sources.tidal

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Reads Tidal's MPEG-DASH audio manifests and makes their media URLs absolute.
 *
 * Tidal returns a DASH manifest as base64 XML rather than as a fetchable URL.
 * The manifest normally carries absolute CDN URLs, but some responses use a
 * relative `<BaseURL>` or relative `media` / `initialization` attributes. Those
 * are resolved here before the XML is handed to Media3, because Media3 would
 * otherwise resolve them against the in-memory manifest URL.
 *
 * The reader is intentionally narrow: it inspects audio representations,
 * refuses DRM-protected manifests, and never rewrites anything except the URL
 * values that need resolving.
 */
object TidalDash {

    enum class CodecKind { FLAC, ALAC, EC3, AAC, OTHER, UNKNOWN }

    data class Representation(
        val id: String,
        val codec: String,
        val mimeType: String,
        val bandwidth: Long?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val channels: Int?,
        val codecKind: CodecKind,
    )

    data class Analysis(
        val protected: Boolean,
        val representations: List<Representation>,
    )

    private val SAMPLE_RATE_ATTR = Regex("audioSamplingRate=\"(\\d+)\"")
    private val BIT_DEPTH_ATTR = Regex("(?:audio)?[bB]itDepth=\"(\\d+)\"")
    private val URL_TOKEN = Regex(
        "<((?:[A-Za-z0-9_.-]+:)?BaseURL)>([^<]+)</\\1>" +
            "|(?<![A-Za-z])initialization=\"([^\"]+)\"" +
            "|(?<![A-Za-z])media=\"([^\"]+)\"",
    )
    private val CODEC_FROM_ID = Regex("(?:FLAC(?:_HIRES)?|ALAC)[,,_-](\\d{4,6})[,,_-](\\d{1,2})", RegexOption.IGNORE_CASE)

    fun sampleRate(xml: String): Int? =
        SAMPLE_RATE_ATTR.find(xml)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 8000..384000 }

    fun bitDepth(xml: String, sampleRate: Int?): Int? {
        BIT_DEPTH_ATTR.find(xml)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 8..32 }?.let { return it }
        val rate = sampleRate ?: return null
        return if (rate > 48000) 24 else 16
    }

    private fun isAbsolute(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true) ||
            value.startsWith("data:", ignoreCase = true)

    internal fun resolveUrl(value: String, base: String?): String {
        val trimmed = value.trim()
        if (isAbsolute(trimmed)) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        val root = base?.trim()?.takeIf { it.isNotEmpty() } ?: return trimmed
        return runCatching { URI(root).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    /**
     * Makes relative `<BaseURL>`, `media` and `initialization` values absolute
     * against [baseUrl] or the manifest's own absolute `<BaseURL>`.
     */
    fun prepare(xml: String, baseUrl: String?): String {
        var effectiveBase = baseUrl
        return URL_TOKEN.replace(xml) { match ->
            val tag = match.groups[1]
            if (tag != null) {
                val raw = match.groupValues[2]
                val resolved = resolveUrl(raw, effectiveBase)
                if (isAbsolute(resolved)) effectiveBase = resolved
                if (resolved == raw) match.value else "<${tag.value}>$resolved</${tag.value}>"
            } else if (match.groups[3] != null) {
                val raw = match.groupValues[3]
                val resolved = resolveUrl(raw, effectiveBase)
                if (resolved == raw) match.value else "initialization=\"$resolved\""
            } else {
                val raw = match.groupValues[4]
                val resolved = resolveUrl(raw, effectiveBase)
                if (resolved == raw) match.value else "media=\"$resolved\""
            }
        }
    }

    fun codecKind(codec: String?, mimeType: String?): CodecKind {
        val c = codec?.trim()?.lowercase().orEmpty()
        val m = mimeType?.trim()?.lowercase().orEmpty()
        return when {
            c.contains("flac") -> CodecKind.FLAC
            c.contains("alac") -> CodecKind.ALAC
            c.contains("ec-3") || c.contains("ec3") || c.contains("eac3") || c.contains("e-ac-3") -> CodecKind.EC3
            c.contains("mp4a") || c.contains("aac") -> CodecKind.AAC
            c.isNotEmpty() -> CodecKind.OTHER
            m.contains("flac") -> CodecKind.FLAC
            m.contains("alac") -> CodecKind.ALAC
            m.contains("ec-3") || m.contains("eac3") || m.contains("ec3") -> CodecKind.EC3
            m.contains("mp4") || m.contains("aac") -> CodecKind.AAC
            else -> CodecKind.UNKNOWN
        }
    }

    fun analyze(xml: String): Analysis? {
        val doc = parseSecurely(xml) ?: return null
        var protected = false
        val reps = ArrayList<Representation>()

        fun walk(node: Node, adaptation: Element?) {
            if (node !is Element) return
            var nextAdaptation = adaptation
            when (nameOf(node)) {
                "ContentProtection" -> protected = true
                "AdaptationSet" -> nextAdaptation = node
                "Representation" -> extractRepresentation(node, adaptation)?.let { reps += it }
            }
            val children = node.childNodes
            for (i in 0 until children.length) walk(children.item(i), nextAdaptation)
        }
        doc.documentElement?.let { walk(it, null) }
        return if (protected) Analysis(protected = true, representations = emptyList())
        else Analysis(protected = false, representations = reps)
    }

    fun best(analysis: Analysis?, preferred: CodecKind? = null): Representation? {
        if (analysis == null || analysis.protected) return null
        val pool = if (preferred == null) {
            analysis.representations
        } else {
            analysis.representations.filter { it.codecKind == preferred }
        }
        if (pool.isEmpty()) return null
        return pool.maxWithOrNull(
            compareBy<Representation> { if (it.codecKind == CodecKind.FLAC || it.codecKind == CodecKind.ALAC) 1 else 0 }
                .thenBy { it.bitDepth ?: 0 }
                .thenBy { it.sampleRate ?: 0 }
                .thenBy { it.bandwidth ?: 0L }
                .thenBy { it.channels ?: 0 },
        )
    }

    private fun parseSecurely(xml: String) = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }.getOrNull()

    private fun nameOf(element: Element): String =
        element.localName ?: element.nodeName.substringAfter(':')

    private fun attr(element: Element?, name: String): String =
        element?.getAttribute(name)?.trim().orEmpty()

    private fun extractRepresentation(rep: Element, adaptation: Element?): Representation? {
        val contentType = attr(adaptation, "contentType")
        val firstMime = attr(rep, "mimeType").ifBlank { attr(adaptation, "mimeType") }
        val audio = when {
            contentType.isNotBlank() -> contentType.equals("audio", ignoreCase = true)
            firstMime.isNotBlank() -> firstMime.startsWith("audio/", ignoreCase = true)
            else -> true
        }
        if (!audio) return null

        val id = attr(rep, "id")
        val codec = attr(rep, "codecs").ifBlank { attr(adaptation, "codecs") }
        val mime = firstMime
        val rate = attr(rep, "audioSamplingRate").ifBlank { attr(adaptation, "audioSamplingRate") }
            .toIntOrNull()?.takeIf { it in 8000..384000 }
        var depth = attr(rep, "audioBitDepth").ifBlank { attr(adaptation, "audioBitDepth") }
            .ifBlank { attr(rep, "bitDepth").ifBlank { attr(adaptation, "bitDepth") } }
            .toIntOrNull()?.takeIf { it in 8..32 }
        var resolvedRate = rate
        if (resolvedRate == null || depth == null) {
            CODEC_FROM_ID.find(id)?.let { match ->
                if (resolvedRate == null) {
                    resolvedRate = match.groupValues[1].toIntOrNull()?.takeIf { it in 8000..384000 }
                }
                if (depth == null) {
                    depth = match.groupValues[2].toIntOrNull()?.takeIf { it in 8..32 }
                }
            }
        }
        val channels = channelValue(rep) ?: channelValue(adaptation)
        return Representation(
            id = id,
            codec = codec,
            mimeType = mime,
            bandwidth = attr(rep, "bandwidth").toLongOrNull()?.takeIf { it > 0 },
            sampleRate = resolvedRate,
            bitDepth = depth,
            channels = channels?.takeIf { it in 1..32 },
            codecKind = codecKind(codec, mime),
        )
    }

    private fun channelValue(element: Element?): Int? {
        if (element == null) return null
        var value: Int? = null
        val children = element.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (nameOf(child) == "AudioChannelConfiguration") {
                val raw = child.getAttribute("value").trim()
                value = raw.toIntOrNull() ?: when (raw.lowercase()) {
                    "a000", "f801", "01" -> 1
                    "a001", "f802", "02" -> 2
                    else -> null
                }
                if (value != null) break
            }
        }
        return value
    }

    /** Decodes an OpenAPI `data:application/dash+xml;base64,<payload>` manifest. */
    fun decodeDataUri(raw: String?): String? {
        val uri = raw?.trim().orEmpty()
        if (!uri.startsWith("data:", ignoreCase = true)) return null
        val comma = uri.indexOf(',')
        if (comma <= 5) return null
        val header = uri.substring(0, comma).lowercase()
        if (!header.contains(";base64")) return null
        val payload = uri.substring(comma + 1)
        if (payload.isEmpty() || payload.length > MAX_DATA_URI_CHARS) return null
        val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(payload) }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_MANIFEST_BYTES) return null
        return String(bytes, Charsets.UTF_8)
    }

    const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
    private const val MAX_DATA_URI_CHARS = 6 * 1024 * 1024
}
