package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.Http
import com.music.bitchord.data.sources.tidal.TidalDashStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * An offline copy of an MPEG-DASH audio manifest, saved as an HLS package.
 *
 * ### Why DASH exists here at all
 *
 * Because the shape of a module's stream is the backend's choice and not ours.
 * The Tidal module served `.m3u8` until September 2026 and `.mpd` afterwards —
 * same track, same requested tier, no version change on our side. Playback
 * survived that by being told the mime type
 * ([PlaybackService][com.music.bitchord.playback.PlaybackService]'s
 * `withResolvedStreamType`); downloads did not, because
 * [Downloads.routeFor][Downloads] recognised only `.m3u8` as a manifest and
 * treated everything else as a file. A `.mpd` therefore went down the ordinary
 * fetch-and-save path and wrote **2,738 bytes of XML into a file called
 * `Artist - Track.flac`** — a download that reported success, carried no
 * lyrics and no cover, and could never play. [MediaTagger.embed] wraps its
 * taggers in `runCatching`, so even tagging that file failed quietly.
 *
 * ### Why it is written out as HLS
 *
 * The samples are identical. Both manifests describe the same fMP4 segments —
 * an initialisation segment and a run of numbered media segments — and Media3
 * reads those through the same extractor either way. So the only real
 * difference is the index sitting in front of them, and rewriting the index is
 * far less work than teaching the rest of the app a second package format:
 * [DownloadStore.delete] finds a package by looking for a file named
 * `playlist.m3u8`, [Downloads.remember] finds the saved cover by the same
 * test, and playback picks the HLS source off the `.m3u8` extension. Emitting
 * a playlist those three already understand means none of them change, and an
 * offline DASH download is byte-for-byte as playable as an offline HLS one.
 *
 * The sibling of [OfflineHls], deliberately not merged with it. That one
 * rewrites a playlist it was given and is the code path every existing offline
 * download was saved by; this one builds a playlist from a different index
 * format. Sharing a body between them would put the proven path at risk to
 * save about twenty lines.
 *
 * ### What is not supported
 *
 * Encrypted manifests (`ContentProtection`), and multi-period ones. Both are
 * rejected outright rather than half-saved, on the same reasoning as
 * [OfflineHls]: a package that is missing part of its audio is worse than a
 * download that says it could not be made, because only the second is
 * recoverable by the person it happens to.
 */
internal object OfflineDash {

    /** Whether [url] is a manifest this can save, judged the way the app judges every other one — on the extension. */
    fun handles(url: String): Boolean =
        url.substringBefore('?').endsWith(".mpd", ignoreCase = true)

    suspend fun save(
        context: Context,
        id: String,
        url: String,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit,
        lyrics: LyricsTag.Embeddable?,
        artwork: MediaTagger.Artwork?,
    ): Uri = withContext(Dispatchers.IO) {
        // The same directory the HLS packages live in, and the same layout, so
        // that everything which reads one reads both. The name is historical
        // and is left alone on purpose: it is a path already stored in the
        // download records of every device that has one.
        val root = File(File(context.filesDir, "offline-hls"), offlinePackageDirName(id))
        root.deleteRecursively()
        if (!root.mkdirs()) error("Could not create offline package")
        try {
            fun request(target: String) = Request.Builder().url(target).apply {
                headers.forEach { (name, value) -> header(name, value) }
            }.build()
            val localManifest = TidalDashStore.manifestText(url)
            val manifest = localManifest ?: Http.client.newCall(request(url)).execute().use { response ->
                if (!response.isSuccessful) error("DASH manifest failed (HTTP ${response.code})")
                response.body?.string() ?: error("Empty DASH manifest")
            }
            val plan = parse(manifest)
            val base = if (localManifest == null) {
                url.toHttpUrlOrNull() ?: error("Invalid DASH URL")
            } else {
                null
            }

            // The initialisation segment is segment-00000 so the numbering
            // matches what OfflineHls produces for the same stream — the
            // `#EXT-X-MAP` fragment is index 0 there too.
            val remotes = listOf(plan.initialization) + plan.media
            remotes.forEachIndexed { index, remote ->
                coroutineContext.ensureActive()
                val target = if (localManifest != null) {
                    remote.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                        ?: error("Relative DASH segment in Tidal manifest")
                } else {
                    base?.resolve(remote)?.toString() ?: error("Invalid DASH segment")
                }
                Http.client.newCall(request(target)).execute().use { response ->
                    if (!response.isSuccessful) error("DASH segment failed (HTTP ${response.code})")
                    val body = response.body?.byteStream() ?: error("Empty DASH segment")
                    body.use { input -> File(root, localName(index)).outputStream().use(input::copyTo) }
                }
                onProgress((index + 1).toLong(), remotes.size.toLong())
                DownloadStore.requireTransferSpace(context, null)
            }

            File(root, "playlist.m3u8").writeText(playlist(plan))
            lyrics?.let { File(root, "lyrics.lrc").writeText(it.enhanced ?: it.plain.orEmpty()) }
            artwork?.let { File(root, "cover.${if (it.mime.contains("png")) "png" else "jpg"}").writeBytes(it.bytes) }
            Uri.fromFile(File(root, "playlist.m3u8"))
        } catch (e: Throwable) {
            root.deleteRecursively()
            throw e
        }
    }

    private fun localName(index: Int) = "segment-${index.toString().padStart(5, '0')}.m4s"

    /** One audio rendition's segments, resolved from the template into plain URLs. */
    internal data class Plan(
        val initialization: String,
        val media: List<String>,
        val seconds: List<Double>,
        /** Representation metadata, when the manifest states it. */
        val id: String? = null,
        val codecs: String? = null,
        val bandwidth: Long = 0L,
    )

    /** The first codec word of a DASH `codecs` attribute, lowercased. */
    internal fun codecName(codecs: String?): String? =
        codecs?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)

    /**
     * Every audio representation's segment list, in manifest order.
     *
     * The player chooses a representation itself; keeping each plan separate
     * lets the buffer follow whichever one is actually opened rather than
     * guessing with [best] and possibly prefetching another quality.
     */
    internal fun plans(manifest: String): List<Plan> {
        if (Regex("<ContentProtection", RegexOption.IGNORE_CASE).containsMatchIn(manifest)) {
            error("Encrypted DASH cannot be saved")
        }
        if (Regex("<Period[\\s>]").findAll(manifest).count() > 1) {
            error("Multi-period DASH cannot be saved")
        }
        // Tidal lists every rendition of the track in one manifest — HE-AAC,
        // then AAC-LC, then FLAC. Each representation carries its own template,
        // including its own final SegmentTimeline entry.
        val templateRegex = Regex("<SegmentTemplate([^>]*)>", RegexOption.IGNORE_CASE)
        // One representation this reader cannot follow (a `$Time$` template,
        // a missing duration) must not take the others with it: a download
        // only ever needs the best one, and it used to succeed whenever that
        // one was readable.
        var firstFailure: Throwable? = null
        val parsed = renditions(manifest).mapNotNull { rendition ->
            val template = templateRegex.find(rendition.body)?.groupValues?.get(1)
                ?: return@mapNotNull null
            runCatching { buildPlan(manifest, rendition.body, template, rendition) }
                .onFailure { if (firstFailure == null) firstFailure = it }
                .getOrNull()
        }
        if (parsed.isNotEmpty()) return parsed
        firstFailure?.let { throw it }

        // A minimal manifest with no Representation at all may put the template
        // directly under AdaptationSet/Period; keep supporting that fallback.
        val template = templateRegex.find(manifest)?.groupValues?.get(1)
            ?: error("DASH manifest has no segment template")
        return listOf(buildPlan(manifest, manifest, template, rendition = null))
    }

    /**
     * The segment list a manifest describes.
     *
     * Read with regexes rather than an XML parser, and narrowly: this is not a
     * general DASH implementation and should not read like one. It handles the
     * single-period, single-audio-representation, `SegmentTemplate` manifests
     * the source modules actually serve, and refuses everything else instead of
     * guessing. Media3 remains the real DASH implementation — this only has to
     * be right about the manifests that reach a download.
     */
    internal fun parse(manifest: String): Plan {
        // Tidal lists every rendition of the track in one manifest — HE-AAC,
        // then AAC-LC, then FLAC — and reading the first SegmentTemplate in the
        // file took HE-AAC every time: 97kbps saved under a FLAC badge. The
        // player never showed it because Media3 picks the best one itself.
        return plans(manifest).maxWithOrNull(
            compareBy<Plan>({ plan -> plan.codecs.isLossless() }, { it.bandwidth }),
        ) ?: error("DASH manifest has no segments")
    }

    private fun buildPlan(
        manifest: String,
        scope: String,
        template: String,
        rendition: Rendition?,
    ): Plan {
        fun attr(name: String) =
            Regex("""\b$name\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).find(template)?.groupValues?.get(1)

        val initialization = attr("initialization")?.let(::unescape)
            ?: error("DASH manifest has no initialization segment")
        val mediaTemplate = attr("media")?.let(::unescape)
            ?: error("DASH manifest has no media template")
        // Only `$Number$` is supported. `$Time$` would need the timeline's
        // running offsets rather than its durations, and no module serves it.
        if (!mediaTemplate.contains("\$Number\$")) error("Unsupported DASH media template")
        val timescale = attr("timescale")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
        val startNumber = attr("startNumber")?.toIntOrNull() ?: 1

        // A SegmentTimeline states each segment's real length, including the
        // short final one, which is what makes the EXTINF values below exact
        // rather than a division that leaves the last segment overstated.
        val ticks = mutableListOf<Long>()
        // From the chosen rendition's own template: each one ends on a
        // different final segment length.
        Regex("<SegmentTimeline>(.*?)</SegmentTimeline>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(scope)?.groupValues?.get(1)
            ?.let { timeline ->
                Regex("<S\\b([^>]*)/?>", RegexOption.IGNORE_CASE).findAll(timeline).forEach { entry ->
                    val body = entry.groupValues[1]
                    fun of(name: String) =
                        Regex("""\b$name\s*=\s*"([^"]*)"""").find(body)?.groupValues?.get(1)
                    val d = of("d")?.toLongOrNull() ?: return@forEach
                    // `r` is how many times the entry *repeats*, so r="56" is
                    // 57 segments. Reading it as a count drops one segment and
                    // truncates every download by a few seconds.
                    repeat((of("r")?.toIntOrNull() ?: 0) + 1) { ticks += d }
                }
            }
        if (ticks.isEmpty()) {
            // No timeline: fall back to a fixed duration repeated across the
            // presentation, which is the other legal way to write this.
            val d = attr("duration")?.toLongOrNull()?.takeIf { it > 0 }
                ?: error("DASH manifest has neither a timeline nor a segment duration")
            val total = Regex("""mediaPresentationDuration\s*=\s*"([^"]*)"""").find(manifest)
                ?.groupValues?.get(1)?.let(::isoSeconds)
                ?: error("DASH manifest states no duration")
            repeat(max(1, ceil(total / (d / timescale)).toInt())) { ticks += d }
        }

        val media = ticks.indices.map { at ->
            mediaTemplate.replace("\$Number\$", (startNumber + at).toString())
        }
        if (media.isEmpty()) error("DASH manifest has no segments")
        return Plan(
            initialization = initialization,
            media = media,
            seconds = ticks.map { it / timescale },
            id = rendition?.id,
            codecs = rendition?.codecs ?: attr("codecs"),
            bandwidth = rendition?.bandwidth ?: 0L,
        )
    }

    /** Resolves a parsed plan's URLs against the manifest's final URL. */
    internal fun resolvePlan(plan: Plan, manifestUrl: String): Plan {
        val base = manifestUrl.toHttpUrlOrNull() ?: return plan
        val initialization = base.resolve(plan.initialization)?.toString() ?: plan.initialization
        val media = plan.media.map { url -> base.resolve(url)?.toString() ?: url }
        return plan.copy(initialization = initialization, media = media)
    }

    private class Rendition(
        val id: String?,
        val bandwidth: Long,
        val codecs: String?,
        val body: String,
    )

    private fun renditions(manifest: String): List<Rendition> = Regex(
        """<Representation\b([^>]*?)(?:/>|>(.*?)</Representation>)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    ).findAll(manifest).map { match ->
        val attrs = match.groupValues[1]
        fun attr(name: String) =
            Regex("""\b$name\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1)
        Rendition(
            id = attr("id"),
            bandwidth = attr("bandwidth")?.toLongOrNull() ?: 0L,
            codecs = attr("codecs"),
            body = match.groupValues[2],
        )
    }.toList()

    private fun String?.isLossless() = codecName(this)?.let { codec ->
        codec.startsWith("flac") || codec.startsWith("alac")
    } == true

    /** The playlist Media3 will read back, pointing at the files just written. */
    internal fun playlist(plan: Plan): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-TARGETDURATION:${ceil(plan.seconds.maxOrNull() ?: 0.0).toInt()}")
        appendLine("""#EXT-X-MAP:URI="${localName(0)}"""")
        plan.seconds.forEachIndexed { at, seconds ->
            appendLine("#EXTINF:${"%.3f".format(Locale.ROOT, seconds)},")
            appendLine(localName(at + 1))
        }
        appendLine("#EXT-X-ENDLIST")
    }

    /** The five entities an MPD's URLs can arrive escaped with — `&amp;` being the one that always does. */
    private fun unescape(value: String) = value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    /** `PT3M50.461S` → `230.461`. Hours, minutes and seconds, which is all a track ever needs. */
    private fun isoSeconds(value: String): Double? {
        val match = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""")
            .find(value) ?: return null
        val (h, m, s) = match.destructured
        val seconds = (h.toDoubleOrNull() ?: 0.0) * 3600 +
            (m.toDoubleOrNull() ?: 0.0) * 60 +
            (s.toDoubleOrNull() ?: 0.0)
        return seconds.takeIf { it > 0 }
    }
}
