package com.music.wavr.desktop.audio

/**
 * What is actually being decoded, for the quality line ("FLAC · 24-bit · 96 kHz").
 * Ported from BitChord-Desktop-Revived (GPL-3.0), DesktopPlaybackState.kt's DesktopStreamFormat.
 */
internal data class StreamFormatInfo(
    val codec: String? = null,
    val kbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    /** How many channels the decoder is being fed; null before anything measured one. */
    val channels: Int? = null,
) {
    /** The codec's short name, whether it arrived bare or inside a MIME type. */
    private val codecName: String?
        get() = codec?.substringAfterLast('/')?.substringBefore(';')?.trim()?.lowercase()

    val isLossless: Boolean
        get() = codecName != null && (
            codecName in LOSSLESS_CODECS ||
                codecName.orEmpty().startsWith("pcm_") ||
                codecName == "raw"
            )

    /** Dolby Atmos decoded as E-AC-3 JOC; deliberately distinct from lossless. */
    val isDolbyAtmos: Boolean
        get() = codecName == "eac3" || codecName == "eac3-joc" || codecName == "ec-3"

    /** Better than CD: past 16-bit or past 48kHz, not merely lossless. */
    val isHiRes: Boolean
        get() = isLossless && ((bitDepth ?: 0) > 16 || (sampleRateHz ?: 0) > 48_000)

    /** Lossy, but the top of what lossy gets. */
    val isHiQuality: Boolean
        get() = !isLossless && (kbps ?: 0) >= HI_QUALITY_KBPS

    private val statedKbps: Int?
        get() = when {
            !isLossless -> kbps
            bitDepth != null && sampleRateHz != null && channels != null ->
                bitDepth * sampleRateHz * channels / 1_000
            else -> null
        }

    internal val codecLabel: String?
        get() = when (val name = codecName) {
            null -> null
            "opus" -> "Opus"
            "aac", "mp4a-latm", "mp4a", "mp4", "m4a" -> "AAC"
            "vorbis" -> "Vorbis"
            "mp3", "mpeg", "mpeg-4" -> "MP3"
            "flac" -> "FLAC"
            "alac" -> "ALAC"
            "eac3", "ec-3", "eac3-joc" -> "E-AC-3"
            "ac3" -> "AC-3"
            else -> if (name.startsWith("pcm_")) "PCM" else name.uppercase()
        }

    /** "FLAC · 24-bit · 96.0 kHz · 4608 kbps · Stereo" — whichever of those is actually known. */
    val summary: String
        get() = listOfNotNull(
            codecLabel,
            bitDepth?.let { "$it-bit" },
            sampleRateHz?.let { "${it / 1000f} kHz".replace(".0 ", " ") },
            statedKbps?.let { "$it kbps" },
            when (channels) {
                null -> null
                1 -> "Mono"
                2 -> "Stereo"
                else -> "$channels channels"
            },
        ).joinToString(" · ").ifBlank { "Unknown format" }

    private companion object {
        val LOSSLESS_CODECS = setOf("flac", "alac", "wav", "aiff", "ape", "wv", "wavpack", "dsf", "dff", "tta")
        const val HI_QUALITY_KBPS = 256
    }
}
