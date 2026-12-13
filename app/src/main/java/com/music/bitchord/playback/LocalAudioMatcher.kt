package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import kotlin.math.abs

enum class LocalAudioTier(val rank: Int) {
    STANDARD_LOSSY(1),
    HIGH_LOSSY(2),
    LOSSLESS(3),
}

/**
 * Matches streaming tracks against device local audio files and determines
 * whether a local copy offers clearer audio quality (e.g. local FLAC/WAV
 * replacing a lossy stream).
 */
object LocalAudioMatcher {

    private const val MAX_DURATION_DIFF_SEC = 5
    private const val HIGH_LOSSY_BEAT_KBPS = 160

    private val BRACKETED_SUFFIX = Regex("""\s*[\(\[].*?[\)\]]""")
    private val FEAT_SUFFIX = Regex("""\s+(feat\.?|ft\.?|featuring)\b.*$""")
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}\s]+""")
    private val MULTI_SPACE = Regex("""\s+""")

    fun classifyLocalFormat(localUri: String?): LocalAudioTier {
        val lower = localUri?.lowercase().orEmpty()
        val ext = lower.substringBefore('?').substringAfterLast('.', "")
        return when (ext) {
            "flac", "wav", "alac", "aiff", "dsf", "dff", "pcm" -> LocalAudioTier.LOSSLESS
            "m4a", "aac", "mp4", "opus", "ogg" -> LocalAudioTier.HIGH_LOSSY
            else -> LocalAudioTier.STANDARD_LOSSY
        }
    }

    fun isLocalCopyClearer(
        localTier: LocalAudioTier,
        streamBitrateKbps: Int?,
        streamIsLossless: Boolean,
    ): Boolean {
        if (streamIsLossless) return false
        return when (localTier) {
            LocalAudioTier.LOSSLESS -> true
            LocalAudioTier.HIGH_LOSSY -> streamBitrateKbps != null && streamBitrateKbps in 1..HIGH_LOSSY_BEAT_KBPS
            LocalAudioTier.STANDARD_LOSSY -> false
        }
    }

    fun normalizeTitle(title: String): String =
        title.lowercase()
            .replace(BRACKETED_SUFFIX, "")
            .replace(FEAT_SUFFIX, "")
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()

    fun normalizeArtist(artist: String): String =
        artist.lowercase()
            .replace(FEAT_SUFFIX, "")
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()

    fun parseDurationSeconds(durationText: String?): Int? {
        val raw = durationText?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split(':')
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        if (numbers.any { it < 0 }) return null
        return when (numbers.size) {
            2 -> numbers[0] * 60 + numbers[1]
            3 -> numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
            else -> null
        }
    }

    fun findClearerLocalMatch(
        target: Song,
        targetDurationSec: Int?,
        streamBitrateKbps: Int?,
        streamIsLossless: Boolean,
        localLibrary: List<Song>,
    ): Song? {
        if (target.localUri != null || target.isVideo || streamIsLossless) return null
        val normTitle = normalizeTitle(target.title)
        val normArtist = normalizeArtist(target.artist)
        if (normTitle.isEmpty() || normArtist.isEmpty()) return null
        val expectedDuration = targetDurationSec ?: parseDurationSeconds(target.durationText)

        return localLibrary
            .asSequence()
            .filter { candidate ->
                val uri = candidate.localUri ?: return@filter false
                if (uri.isBlank()) return@filter false
                if (normalizeTitle(candidate.title) != normTitle) return@filter false
                val candArtist = normalizeArtist(candidate.artist)
                if (candArtist.isEmpty()) return@filter false
                val artistMatches = candArtist == normArtist ||
                    candArtist.contains(normArtist) ||
                    normArtist.contains(candArtist)
                if (!artistMatches) return@filter false
                val candDuration = parseDurationSeconds(candidate.durationText)
                if (expectedDuration != null && candDuration != null &&
                    abs(expectedDuration - candDuration) > MAX_DURATION_DIFF_SEC
                ) {
                    return@filter false
                }
                isLocalCopyClearer(
                    localTier = classifyLocalFormat(uri),
                    streamBitrateKbps = streamBitrateKbps,
                    streamIsLossless = streamIsLossless,
                )
            }
            .maxByOrNull { classifyLocalFormat(it.localUri).rank }
    }
}
