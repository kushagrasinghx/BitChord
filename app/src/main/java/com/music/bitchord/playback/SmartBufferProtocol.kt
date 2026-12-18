package com.music.bitchord.playback

/**
 * The parts of Smart Track Buffering that are decisions rather than IO.
 *
 * Kept apart from [SmartTrackBuffer] so they can be tested on the plain JVM:
 * what a byte count means, whether a range response can be appended to what is
 * already on disk, and what the first bytes of a response actually are. None of
 * this needs Android, a player or a network.
 */
internal object SmartBufferProtocol {

    /** One `Content-Range: bytes start-end/total` header, parsed. */
    data class ContentRange(val start: Long, val end: Long, val total: Long)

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
    fun looksLikeAudio(head: ByteArray): Boolean = containerExtension(head) != null

    /** A file extension for [head], or null when the container is not recognised. */
    fun containerExtension(head: ByteArray): String? {
        if (head.size < 4) return null
        fun ascii(from: Int, to: Int): String? {
            if (to > head.size) return null
            return String(head, from, to - from, Charsets.US_ASCII)
        }
        return when {
            ascii(0, 4) == "fLaC" -> "flac"
            ascii(0, 4) == "OggS" -> "ogg"
            ascii(0, 4) == "RIFF" && ascii(8, 12) == "WAVE" -> "wav"
            ascii(0, 3) == "ID3" -> "mp3"
            // WebM/Matroska: EBML magic.
            head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "webm"
            // ISO base media: a four-byte box size followed by "ftyp".
            ascii(4, 8) == "ftyp" -> "m4a"
            // MPEG audio / ADTS frame sync: eleven set bits.
            head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> "mp3"
            else -> null
        }
    }
}
