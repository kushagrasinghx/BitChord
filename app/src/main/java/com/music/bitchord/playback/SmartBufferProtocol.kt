package com.music.bitchord.playback

import com.music.bitchord.data.sources.StreamFormat
import java.util.Locale
import kotlin.math.ceil

/**
 * The parts of Smart Track Buffering that are decisions rather than IO.
 *
 * Kept apart from [SmartTrackBuffer] so they can be tested on the plain JVM:
 * what a byte count means, whether a range response can be appended to what is
 * already on disk, what the first bytes of a response actually are, and how
 * large a range/concurrency window should be for a given bitrate. None of this
 * needs Android, a player or a network.
 */
internal object SmartBufferProtocol {

    /** One `Content-Range: bytes start-end/total` header, parsed. */
    data class ContentRange(val start: Long, val end: Long, val total: Long)

    /**
     * What is known about the bitrate of the stream being buffered.
     *
     * [bytesPerSecond] is the expected encoded rate. Zero/null means the
     * provider stated nothing usable and the fetcher keeps its configured
     * defaults. It is a plan, not a verdict: the fetcher still measures real
     * throughput and adapts its window to what actually arrives.
     */
    data class BufferProfile(
        val bytesPerSecond: Double? = null,
        /** Preferred steady-state range size, zero when bitrate is unknown. */
        val chunkBytes: Long = 0L,
        /** Preferred seek-ahead range size, zero when bitrate is unknown. */
        val seekAheadBytes: Long = 0L,
    )

    /**
     * The whole track's size, taken from googlevideo's `clen` parameter.
     *
     * Cheaper and more reliable than a probe: every progressive googlevideo URL
     * already carries it, and it is the one provider that promises bounded
     * ranges. A URL without it is not fetched in ranges at all — see
     * [SmartBufferFetcher].
     */
    fun contentLengthFromQuery(url: String): Long? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        return query.split('&').firstNotNullOfOrNull { pair ->
            val name = pair.substringBefore('=')
            if (name != "clen") return@firstNotNullOfOrNull null
            pair.substringAfter('=', "").toLongOrNull()?.takeIf { it > 0 }
        }
    }

    /**
     * `bytes 0-1023/20000` → start 0, end 1023, total 20000.
     *
     * A response whose start is not the position that was asked for cannot be
     * appended: the bytes before it would be missing and the bytes after it
     * would land at the wrong offsets. The caller restarts the file rather than
     * writing past a hole.
     */
    fun parseContentRange(header: String?): ContentRange? {
        if (header == null) return null
        val value = header.trim()
        if (!value.startsWith("bytes ", ignoreCase = true)) return null
        val rangeAndTotal = value.substringAfter(' ', "").trim()
        val range = rangeAndTotal.substringBefore('/')
        val total = rangeAndTotal.substringAfter('/', "").toLongOrNull() ?: return null
        val start = range.substringBefore('-').toLongOrNull() ?: return null
        val end = range.substringAfter('-', "").toLongOrNull() ?: return null
        // The last byte of a valid range is inside the track. A range that
        // ends at or past the stated total is a malformed or mismatched
        // response, not bytes that can be appended to a copy.
        if (start < 0 || end < start || total <= 0 || end >= total) return null
        return ContentRange(start, end, total)
    }

    /**
     * The total from an unsatisfied-range header such as `bytes *` followed by
     * a slash and the total (`bytes` space asterisk slash `20000`), which a
     * server uses to answer HTTP 416. Returns null when the header does not
     * state a total in that shape, so callers can distinguish an absent header
     * from a malformed one by checking the input separately.
     */
    fun parseContentRangeTotal(header: String?): Long? {
        if (header == null) return null
        val value = header.trim()
        if (!value.startsWith("bytes ", ignoreCase = true)) return null
        val rangeAndTotal = value.substringAfter(' ', "").trim()
        if (!rangeAndTotal.startsWith("*/")) return null
        return rangeAndTotal.substringAfter("*/", "").toLongOrNull()?.takeIf { it >= 0 }
    }

    /**
     * What the buffer should be called, given how much of the track is on disk.
     *
     * A total of zero means the provider never stated one: the buffer can still
     * be partially filled, but it can never be called complete, because there
     * is nothing to compare the byte count against.
     */
    fun stateOf(written: Long, total: Long): SmartTrackBuffer.State = when {
        total > 0 && written >= total -> SmartTrackBuffer.State.FULLY_BUFFERED
        written <= 0 -> SmartTrackBuffer.State.BUFFERING
        else -> SmartTrackBuffer.State.PARTIALLY_BUFFERED
    }

    /** How many bytes the next bounded request should ask for. */
    fun nextChunk(position: Long, total: Long, chunkBytes: Long): Long {
        val remaining = (total - position).coerceAtLeast(0)
        return minOf(chunkBytes, remaining)
    }

    /**
     * A stream-specific buffer plan from whatever metadata is authoritative.
     *
     * Bitrate is taken from what the source declared, what the whole track's
     * byte count and duration imply, the uncompressed sample rate and bit depth
     * for lossless codecs (a safe upper bound), or the URL's own `bitrate`
     * parameter — in that order. Nothing is guessed from a file extension.
     */
    fun profileFor(
        format: StreamFormat?,
        durationSec: Int?,
        totalBytes: Long?,
        url: String,
    ): BufferProfile {
        val stated = format ?: formatFromUrl(url)
        val explicitKbps = stated?.kbps?.takeIf { it > 0 && !stated.kbpsInferred }
        val inferredKbps = stated?.kbps?.takeIf { it > 0 }
        val perSecond = explicitKbps?.let { it * 125.0 }
            ?: if (totalBytes != null && totalBytes > 0 && durationSec != null && durationSec > 0) {
                totalBytes.toDouble() / durationSec
            } else {
                null
            }
            ?: losslessBytesPerSecond(stated)
            ?: inferredKbps?.let { it * 125.0 }
            ?: bitrateFromUrl(url)?.let { it * 125.0 }
        if (perSecond == null || perSecond <= 0.0) return BufferProfile()
        // Aim for enough audio in one range to amortise request overhead while
        // still keeping the in-memory pipeline bounded. At low bitrates the
        // configured default already covers far more than this; at hi-res it
        // grows to a few seconds of audio and cuts request count substantially.
        val chunk = ceil(perSecond * TARGET_CHUNK_SECONDS)
            .toLong()
            .coerceAtMost(MAX_ADAPTIVE_CHUNK_BYTES)
        val seek = ceil(perSecond * TARGET_SEEK_SECONDS)
            .toLong()
            .coerceIn(MIN_ADAPTIVE_SEEK_BYTES, MAX_ADAPTIVE_SEEK_BYTES)
        return BufferProfile(perSecond, chunk, seek)
    }

    /**
     * A [StreamFormat] taken from URL query parameters, for providers without
     * out-of-band metadata.
     *
     * `mime` is a media type rather than an extension, and googlevideo's
     * `bitrate` is bits per second. Only values actually present are filled in.
     *
     * File extensions alone are never used to identify format — that would
     * violate the requirement that extensions are not authoritative. The only
     * exception is when a query string is present (indicating a parameterised
     * URL such as a DASH/HLS media segment with a token): in that case an
     * unambiguous path extension is used as a conservative hint so segment URLs
     * like `…/blob/0.mp3?token=…` are logged with a format instead of
     * `format unknown`. A container extension such as `.mp4`/`.m4s` never names
     * a codec — Tidal serves both AAC and FLAC inside one — so it stays unknown
     * until the manifest or source states the codec. A vanity URL like
     * `https://cdn.example/audio.flac` with no query string still returns null.
     */
    fun formatFromUrl(url: String): StreamFormat? {
        val withoutFragment = url.substringBefore('#')
        val hasQuery = withoutFragment.contains('?')
        val query = if (hasQuery) withoutFragment.substringAfter('?', "") else ""
        if (!hasQuery && withoutFragment.substringAfterLast('.').isEmpty()) return null
        var mime: String? = null
        for (pair in query.split('&')) {
            if (pair.substringBefore('=') != "mime") continue
            mime = pair.substringAfter('=', "").replace("%2F", "/", ignoreCase = true)
            break
        }
        val codec = mime?.substringAfterLast('/')?.substringBefore(';')?.trim()
            ?.lowercase()?.let { subtype ->
                when (subtype) {
                    "x-flac" -> "flac"
                    "mpeg", "mp3" -> "mp3"
                    // `audio/mp4` names a container, not a codec: Tidal and
                    // others carry both AAC and FLAC inside it.
                    "mp4" -> null
                    "aac", "x-aac" -> "aac"
                    "x-wav", "vnd.wave" -> "wav"
                    "x-dsf" -> "dsf"
                    "x-dff" -> "dff"
                    else -> subtype.takeIf { it.isNotEmpty() }
                }
            }
            ?: if (hasQuery) codecFromExtension(withoutFragment) else null
        val kbps = bitrateFromUrl(url)
        if (codec == null && kbps == null) return null
        return StreamFormat(codec = codec, kbps = kbps)
    }

    /**
     * Infers a codec hint from a URL's path extension. Used only when a query
     * string is present but no `mime=` parameter, as with DASH/HLS media
     * segment URLs that carry only a token. The extension is a guess, never
     * authoritative — it exists so segments like `…/blob/0.flac?token=…` are
     * logged with a format instead of `format unknown`.
     *
     * Container-only extensions are deliberately absent: `.mp4`, `.m4a`,
     * `.m4s` and `.m4v` can carry AAC, FLAC, ALAC or video, and `.ts` can carry
     * several audio codecs. The manifest is the authority for those.
     */
    private fun codecFromExtension(url: String): String? {
        // Strip the query string before reading the extension: a segment URL
        // like …/blob/0.flac?token=abc must yield ext "flac", not "flac?token=abc".
        val path = url.substringBefore('?')
        val ext = path.substringAfterLast('.').lowercase(Locale.ROOT)
        return when (ext) {
            "mp3" -> "mp3"
            "flac" -> "flac"
            "webm", "ogg", "opus" -> "opus"
            "wav" -> "wav"
            else -> null
        }
    }

    /**
     * The range size to ask for next, combining the caller's configured size,
     * the stream's profile, the client's range cap and what is left.
     */
    fun chunkBytesFor(
        configuredChunkBytes: Long,
        profile: BufferProfile,
        remaining: Long,
        clientCap: Long,
    ): Long {
        val configured = configuredChunkBytes.coerceAtLeast(1L)
        val desired = maxOf(configured, profile.chunkBytes)
        return minOf(desired, MAX_SEQUENTIAL_CHUNK_BYTES, remaining, clientCap)
            .coerceAtLeast(1L)
    }

    /**
     * How many bytes to pre-fetch for a seek ahead at this stream's bitrate.
     *
     * Bounded in both directions: a lossy stream never asks for a token range
     * that would need many round trips, and hi-res lossless never asks for so
     * much that seek-ahead memory grows without bound.
     */
    fun seekAheadBytesFor(profile: BufferProfile, requested: Long): Long {
        val base = requested
            .takeIf { it in 1..DEFAULT_SEEK_AHEAD_BYTES }
            ?: DEFAULT_SEEK_AHEAD_BYTES
        val desired = if (profile.seekAheadBytes > 0) {
            profile.seekAheadBytes
        } else {
            base
        }
        return desired.coerceIn(MIN_ADAPTIVE_SEEK_BYTES, MAX_ADAPTIVE_SEEK_BYTES)
    }

    /**
     * How many upstream bytes may be played before checking whether the local
     * buffer can take over. At low bitrates a fixed 256 KiB was many seconds of
     * extra network; one second of encoded audio keeps latency small without
     * adding a lock or file-open probe to every read.
     */
    fun handoverCheckBytes(
        profile: BufferProfile,
        default: Long,
    ): Long {
        val perSecond = profile.bytesPerSecond?.takeIf { it > 0.0 }
            ?: return default
        return ceil(perSecond * TARGET_HANDOVER_CHECK_SECONDS)
            .toLong()
            .coerceIn(MIN_HANDOVER_CHECK_BYTES, default)
    }

    /** A bitrate stated in the URL's query string, in kbps. */
    fun bitrateFromUrl(url: String): Int? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val name = pair.substringBefore('=')
            val value = pair.substringAfter('=', "").toLongOrNull()?.takeIf { it > 0 } ?: continue
            when (name) {
                // googlevideo's `bitrate` is bits per second.
                "bitrate" -> return ((value + 500) / 1000).coerceAtLeast(1).toInt()
                "kbps" -> return value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return null
    }

    /**
     * A URL with its query values dropped, for logs.
     *
     * Scheme, host, path and parameter *names* are what tell a Tidal track
     * from an ancillary request or a googlevideo rendition apart; the values
     * are where signatures and tokens live, and Copy Log is pasted into
     * issues. TrackLog redacts what it recognises on top of this.
     */
    fun describeUrl(url: String): String {
        val withoutFragment = url.substringBefore('#')
        // `https://user:password@host/…` — a WebDAV row can carry its login in
        // the URL, and that must not reach Copy Log either.
        val base = withoutFragment.substringBefore('?').replace(USERINFO, "$1")
        val names = withoutFragment.substringAfter('?', "")
            .split('&')
            .mapNotNull { pair -> pair.substringBefore('=').takeIf { it.isNotEmpty() } }
        return if (names.isEmpty()) base else "$base?${names.joinToString("&") { "$it=…" }}"
    }

    private val USERINFO = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@]*@""")

    private fun losslessBytesPerSecond(format: StreamFormat?): Double? {
        if (format == null) return null
        val codec = format.codec?.lowercase()
        val lossless = format.isLossless == true ||
            codec in setOf("wav", "aiff", "dsf", "dff")
        if (!lossless) return null
        val rate = format.sampleRateHz?.takeIf { it > 0 } ?: return null
        val depth = format.bitDepth?.takeIf { it > 0 } ?: when (codec) {
            "dsf", "dff" -> 1
            else -> 16
        }
        // Music is stereo; an upper bound is the right direction for sizing
        // the pipeline, because underestimating a lossless stream starves it.
        return rate.toDouble() * depth * 2.0 / 8.0
    }

    /**
     * How many range requests may be in flight at once, given this pass's
     * throughput and the best one seen so far.
     *
     * A stable connection answers more parallelism with more throughput, so
     * the window grows one at a time and only while the rate keeps up with the
     * best. A rate that has fallen well behind is the signature of a
     * connection that is now shared with something else, or of one that is
     * fluctuating: the window drops back to a single request, which leaves
     * the rest of the bandwidth to playback.
     *
     * Deliberately asymmetric: growth is slow and cautious, the retreat is
     * immediate. The cost of one request too many is a stalled song; the cost
     * of one too few is a buffer a few seconds later.
     */
    fun nextWindow(current: Int, bytesPerMs: Double, best: Double, max: Int): Int {
        if (bytesPerMs <= 0) return current
        if (best <= 0) return 1
        return when {
            bytesPerMs >= best * 0.75 -> (current + 1).coerceAtMost(max)
            bytesPerMs < best * 0.4 -> 1
            else -> current
        }
    }

    /**
     * How many requests may be in flight at once for a stream at [profile]'s
     * bitrate with ranges of [chunkBytes].
     *
     * The ceiling is a memory bound first (ranges are held until committed in
     * order) and a concurrency bound second. Lower-bitrate streams are already
     * far ahead with fewer connections; hi-res streams get the full window.
     */
    fun maxParallelRanges(
        profile: BufferProfile,
        chunkBytes: Long,
        hardMax: Int,
    ): Int {
        if (hardMax <= 1) return 1
        val bitsPerSecond = profile.bytesPerSecond?.let { it * 8.0 } ?: 0.0
        // Below ~512kbps a single connection is already multiple times the
        // stream rate; allow two for round-trip overlap but no more.
        val byBitrate = if (bitsPerSecond in 1.0..512_000.0) 2 else hardMax
        val byMemory = if (chunkBytes <= 0) hardMax else (MAX_INFLIGHT_BYTES / chunkBytes).toInt()
        return byMemory.coerceIn(1, minOf(hardMax, byBitrate))
    }

    /**
     * Whether the playing source may be replaced by the buffered copy now.
     *
     * A swap tears the source down and rebuilds it, which is heard as a short
     * break. It is worth that only when there is enough of the track left to
     * hear the benefit, and never in the middle of a crossfade — the controller
     * reads a source discontinuity on the session player as a seek.
     */
    fun swapSafe(remainingMs: Long, minRemainingMs: Long, crossfading: Boolean): Boolean {
        if (crossfading) return false
        // A negative value means the duration is not known yet, which is not a
        // reason to withhold the swap: the caller has already established that
        // the track is the current one.
        if (remainingMs < 0) return true
        return remainingMs >= minRemainingMs
    }

    /**
     * Whether [head] looks like audio this app can hand to Media3, rather than
     * an HTML error page or a JSON body served with a 200.
     *
     * The point is not to identify the codec — the extractors do that — but to
     * refuse to call a file "fully buffered" when what landed on disk is not
     * audio at all.
     */
    fun looksLikeAudio(head: ByteArray, codecHint: String? = null): Boolean =
        containerExtension(head, codecHint) != null

    /** A file extension for [head], or null when the container is not recognised. */
    fun containerExtension(head: ByteArray, codecHint: String? = null): String? {
        if (head.size < 4) return null
        fun ascii(from: Int, to: Int): String? {
            if (to > head.size) return null
            return String(head, from, to - from, Charsets.US_ASCII)
        }
        return when {
            ascii(0, 4) == "fLaC" -> "flac"
            ascii(0, 4) == "OggS" -> "ogg"
            ascii(0, 4) == "RIFF" && ascii(8, 12) == "WAVE" -> "wav"
            // DSD: the two containers DsdExtractor plays. The extractor
            // sniffs these bytes itself, but a saved copy still needs the
            // right extension because the file is later opened by path.
            ascii(0, 4) == "DSD " -> "dsf"
            ascii(0, 4) == "FRM8" -> "dff"
            ascii(0, 3) == "ID3" -> {
                // An ID3 tag commonly precedes either MP3 or ADTS AAC. Only
                // the source's own codec word breaks that tie without scanning
                // a tag that can be megabytes long.
                if (codecHint.equals("aac", ignoreCase = true) ||
                    codecHint.equals("adts", ignoreCase = true)
                ) "aac" else "mp3"
            }
            // WebM/Matroska: EBML magic.
            head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "webm"
            // ISO base media: a four-byte box size followed by "ftyp".
            ascii(4, 8) == "ftyp" -> "m4a"
            // ADTS and MPEG audio share the sync prefix but differ in the
            // layer bits; naming both `.mp3` leaves an AAC stream with the
            // wrong container hint for extractor selection.
            head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> {
                val second = head[1].toInt() and 0xFF
                // ADTS always carries layer 00; MPEG audio layers are 01-11.
                if (second and 0x06 == 0) "aac" else "mp3"
            }
            else -> null
        }
    }

    private const val TARGET_CHUNK_SECONDS = 4.0
    private const val TARGET_SEEK_SECONDS = 4.0
    private const val TARGET_HANDOVER_CHECK_SECONDS = 1.0
    private const val MIN_ADAPTIVE_SEEK_BYTES = 128L * 1024
    private const val MAX_ADAPTIVE_SEEK_BYTES = 2L * 1024 * 1024
    private const val DEFAULT_SEEK_AHEAD_BYTES = 2L * 1024 * 1024
    private const val MIN_HANDOVER_CHECK_BYTES = 16L * 1024
    private const val MAX_SEQUENTIAL_CHUNK_BYTES = 4L * 1024 * 1024
    private const val MAX_ADAPTIVE_CHUNK_BYTES = MAX_SEQUENTIAL_CHUNK_BYTES
    /** Ranges held in memory until committed, kept comparable to the old 4×1–2 MiB ceiling. */
    private const val MAX_INFLIGHT_BYTES = 8L * 1024 * 1024
}
