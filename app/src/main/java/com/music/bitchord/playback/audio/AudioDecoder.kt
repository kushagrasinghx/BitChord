package com.music.bitchord.playback.audio

/**
 * Which engine decodes the music, chosen by the listener in Settings.
 *
 * Today the two engines are both ExoPlayer renderers: the platform's
 * MediaCodec decoders, and the bundled FFmpeg build they fall back to. The
 * renderers factory reads this at build time and orders them accordingly; a
 * change rebuilds the players in place, queue and position kept.
 *
 * Where later engines plug in:
 * - A whole-player engine (libmpv, which demuxes, clocks and renders itself)
 *   cannot be an ExoPlayer renderer — it arrives as an alternate backend
 *   behind the session, and this choice grows a fourth arm that swaps the
 *   backend rather than reordering renderers.
 * - A decode-only engine (Symphonia over JNI, emitting PCM) arrives exactly
 *   the way FFmpeg did: a renderer appended to the chain, ordered by the
 *   same preference.
 */
enum class AudioDecoder {
    /** System decoders first; FFmpeg decodes what they cannot. */
    AUTOMATIC,

    /** FFmpeg decodes everything it can; the system covers the rest. */
    PREFER_FFMPEG,

    /** System decoders only — no FFmpeg renderer in the chain at all. */
    SYSTEM_ONLY,
}

/** The next mode in the settings row's cycle. */
fun AudioDecoder.next(): AudioDecoder = when (this) {
    AudioDecoder.AUTOMATIC -> AudioDecoder.PREFER_FFMPEG
    AudioDecoder.PREFER_FFMPEG -> AudioDecoder.SYSTEM_ONLY
    AudioDecoder.SYSTEM_ONLY -> AudioDecoder.AUTOMATIC
}

/** Whether the bundled FFmpeg renderer is in the chain at all. */
fun AudioDecoder.usesFfmpegRenderer(): Boolean = this != AudioDecoder.SYSTEM_ONLY

/** Whether FFmpeg is tried before the platform decoders. */
fun AudioDecoder.prefersFfmpeg(): Boolean = this == AudioDecoder.PREFER_FFMPEG
