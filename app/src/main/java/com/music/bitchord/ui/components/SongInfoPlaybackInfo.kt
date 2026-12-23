package com.music.bitchord.ui.components

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.model.Song

/**
 * Playback-derived rows for Song Info, matching the desktop's Stream and
 * Format split.
 *
 * Stream describes what the decoder was actually handed: measured codec,
 * bit depth, sample rate, bitrate and channels, plus the source serving them.
 * Format names only the codec/format, taking the source's declared format
 * first and falling back to the measured codec when it declared nothing (as
 * YouTube does). Keeping them separate means a source that promised FLAC
 * while delivering Opus cannot make the two rows agree by mistake.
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

/** "FLAC", "ALAC", "MP3", "Opus", "AAC": the codec/format name only. */
internal fun formatSummary(stats: NerdStats.Snapshot): String? {
    stats.claimed?.let { claimed ->
        if (claimed.isDolbyAtmos) return "Dolby Atmos"
        claimed.codec?.takeIf { it.isNotBlank() }?.let { codec ->
            return NerdStats.codecLabel(codec)?.takeIf { it.isNotBlank() }
        }
    }

    if (stats.isDolbyAtmos) return "Dolby Atmos"

    return NerdStats.codecLabel(stats.mimeType)?.takeIf { it.isNotBlank() }
}

private fun defaultChannelsLabel(channels: Int?): String? = when {
    channels == null || channels <= 0 -> null
    channels == 1 -> "Mono"
    channels == 2 -> "Stereo"
    else -> "$channels channels"
}
