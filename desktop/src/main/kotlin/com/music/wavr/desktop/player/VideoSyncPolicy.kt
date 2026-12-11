package com.music.wavr.desktop.player

import kotlin.math.abs

/**
 * How the music-video picture is held to the audio clock.
 *
 * The audio is the clock — it always was, in the Android player and here. The
 * picture only follows: a small offset is caught up (or waited out) by nudging
 * mpv's playback rate a few percent, a large one costs a seek, and a seek in
 * flight is never doubled by a second one. These are the numbers the Android
 * player uses (MusicVideoEngine: SEEK_DRIFT_MS, IGNORE_DRIFT_MS,
 * SEEK_COOLDOWN_MS), kept here as plain functions so the rules can be read and
 * tested without a decoder, a window or a network.
 */
object VideoSyncPolicy {

    /** How often the picture is compared against the audio. */
    const val TICK_MS = 250L

    /** Past this the picture jumps to the audio rather than easing toward it. */
    const val SEEK_DRIFT_SECONDS = 0.450

    /** Under this the two are close enough that touching the rate is noise. */
    const val IGNORE_DRIFT_SECONDS = 0.025

    /** No second seek inside this, while the first is still landing. */
    const val SEEK_COOLDOWN_MS = 1_500L

    /** Where a seek aims: slightly ahead, so the frame arrives with the audio. */
    const val SEEK_LEAD_SECONDS = 0.250

    /** Paused, the picture is put on the exact frame, so a scrub shows where it lands. */
    const val PAUSED_DRIFT_SECONDS = 0.040
    const val PAUSED_SEEK_COOLDOWN_MS = 120L

    /** The most the rate may be bent either way, as a fraction. */
    const val MAX_NUDGE = 0.1f

    /** What to do about a picture that is [driftSeconds] away from the audio. */
    enum class Action { HOLD, NUDGE, SEEK }

    /**
     * While playing. Buffering is a hold: mpv's own position means nothing
     * while it is starved, and chasing it would only stutter.
     */
    fun playingAction(driftSeconds: Double, msSinceSeek: Long, buffering: Boolean): Action = when {
        buffering -> Action.HOLD
        abs(driftSeconds) > SEEK_DRIFT_SECONDS ->
            if (msSinceSeek >= SEEK_COOLDOWN_MS) Action.SEEK else Action.HOLD
        abs(driftSeconds) > IGNORE_DRIFT_SECONDS -> Action.NUDGE
        else -> Action.HOLD
    }

    /** The rate that closes [driftSeconds] over about a second; 1.0 when it is close enough. */
    fun speedFor(driftSeconds: Double): Float {
        if (abs(driftSeconds) <= IGNORE_DRIFT_SECONDS) return 1f
        return 1f + (-driftSeconds).toFloat().coerceIn(-MAX_NUDGE, MAX_NUDGE)
    }

    /** Paused: whether the picture is far enough off to be put on the exact frame. */
    fun shouldLandOnFrame(driftSeconds: Double, msSinceSeek: Long): Boolean =
        abs(driftSeconds) > PAUSED_DRIFT_SECONDS && msSinceSeek > PAUSED_SEEK_COOLDOWN_MS

    /** Where a seek aims, given the audio's position. */
    fun seekTarget(audioSeconds: Double): Double = audioSeconds + SEEK_LEAD_SECONDS
}
