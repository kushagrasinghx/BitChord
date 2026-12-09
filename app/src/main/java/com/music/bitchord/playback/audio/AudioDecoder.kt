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
enum class AudioDecoder(val available: Boolean) {
    /** System decoders first; FFmpeg decodes what they cannot. */
    AUTOMATIC(true),

    /** FFmpeg decodes everything it can; the system covers the rest. */
    PREFER_FFMPEG(true),

    /** System decoders only — no FFmpeg renderer in the chain at all. */
    SYSTEM_ONLY(true),

    /**
     * Whole-player engine: mpv demuxes, clocks and renders itself, so it
     * cannot ride the ExoPlayer chain — it arrives as an alternate backend
     * behind the session. Listed so the choice is the whole menu; not in
     * this build, and never selectable until its backend lands.
     */
    LIBMPV(false),

    /**
     * Decode-only engine over JNI, emitting PCM exactly the way FFmpeg's
     * renderer does. Listed so the choice is the whole menu; not in this
     * build, and never selectable until its renderer lands.
     */
    SYMPHONIA(false),
}

/**
 * Runtime availability, set by engines that probe native libraries after
 * load. The enum's own [AudioDecoder.available] is the static answer; this
 * is the live one — libmpv flips it once its `.so` proves loadable.
 */
object DecoderAvailability {
    @Volatile
    var libmpv: Boolean = false
}

/** Whether this engine can be chosen right now, on this device, in this build. */
fun AudioDecoder.isAvailable(): Boolean =
    available || (this == AudioDecoder.LIBMPV && DecoderAvailability.libmpv)

/**
 * The next *selectable* mode, for rows that cycle. Unavailable engines are
 * skipped — and a stored one from a newer build falls back to the first.
 */
fun AudioDecoder.next(): AudioDecoder {
    val selectable = AudioDecoder.entries.filter { it.isAvailable() }
    val at = selectable.indexOf(this).takeIf { it >= 0 } ?: -1
    return selectable[(at + 1) % selectable.size]
}

/**
 * Whether the bundled FFmpeg renderer is in the chain at all. Only
 * system-only drops it; unavailable engines keep today's fallback chain, so
 * a stored one can never strand playback without a decoder.
 */
fun AudioDecoder.usesFfmpegRenderer(): Boolean = this != AudioDecoder.SYSTEM_ONLY

/** Whether FFmpeg is tried before the platform decoders. */
fun AudioDecoder.prefersFfmpeg(): Boolean = this == AudioDecoder.PREFER_FFMPEG
