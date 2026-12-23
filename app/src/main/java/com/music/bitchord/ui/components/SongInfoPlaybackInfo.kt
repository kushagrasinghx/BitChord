package com.music.bitchord.ui.components

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.StreamFormat

/**
 * Playback-derived rows for Song Info, matching the desktop's Stream and
 * Format split.
 *
 * Stream describes what the decoder was actually handed: measured codec,
 * bit depth, sample rate, bitrate and channels, plus the source serving them.
 * Format is what the source declared for the stream, falling back to the
 * measured format when it declared nothing (as YouTube does). Keeping them
 * separate means a source that promised FLAC while delivering Opus cannot
 * make the two rows agree by mistake.
 */
internal fun NerdStats.Snapshot.matchesSong(song: Song): Boolean = mediaId == song.videoId

/** "FLAC · 24-bit · 96 kHz · 1411 kbps · Stereo · Tidal", omitting unknown fields. */
internal fun streamSummary(
    stats: NerdStats.Snapshot,
    channelsLabel: String? = defaultChannelsLabel(stats.channels),
): String? {
    val parts = buildList {
        NerdStats.codecLabel(stats.mimeType)?.takeIf { it.isNotBlank() }?.let(::add)
        stats.bitDepth?.takeIf { it > 0 }?.let { add("$it-bit") }
        stats.sampleRateHz?.takeIf { it > 0 }?.let { add(rateText(it)) }
        stats.bitrateKbps?.takeIf { it > 0 }?.let { add("$it kbps") }
        channelsLabel?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
        stats.sourceName?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
    }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** "FLAC · 24-bit · 96 kHz", "MP3 · 320 kbps", or the measured equivalent. */
internal fun formatSummary(stats: NerdStats.Snapshot): String? {
    stats.claimed?.takeIf { it.hasFields }?.summary
        ?.takeUnless { it == "Unknown format" }
        ?.let { return it }

    if (stats.isDolbyAtmos) return "Dolby Atmos"

    val parts = buildList {
        NerdStats.codecLabel(stats.mimeType)?.takeIf { it.isNotBlank() }?.let(::add)
        stats.bitDepth?.takeIf { it > 0 }?.let { add("$it-bit") }
        stats.sampleRateHz?.takeIf { it > 0 }?.let { add(rateText(it)) }
        // A lossless stream's encoded bitrate says more about compression than
        // the copy; the decoder's PCM throughput is a separate figure and is
        // deliberately not substituted here.
        if (!stats.isLossless) {
            stats.bitrateKbps?.takeIf { it > 0 }?.let { add("$it kbps") }
        }
    }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

private val StreamFormat.hasFields: Boolean
    get() = !codec.isNullOrBlank() || kbps != null || sampleRateHz != null || bitDepth != null

private fun defaultChannelsLabel(channels: Int?): String? = when {
    channels == null || channels <= 0 -> null
    channels == 1 -> "Mono"
    channels == 2 -> "Stereo"
    else -> "$channels channels"
}
