/*
 * BitChord: one planned Automix transition, as the crossfade controller reads
 * it. Produced by [MixPlanner.toTransitionPlan] from a [MixPlan].
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 */

package com.music.bitchord.playback.smart

import kotlin.math.roundToLong

/** The broad family a mix falls in, for the stats line and the "mixing" badge. */
enum class TransitionStyle {
    /** A plain equal-power fade (or a soft landing), off the beat grid. */
    EQUAL_POWER,

    /** A gapless join: the next song starts as this one's sound ends. */
    GAPLESS,

    /** On one tempo: the incoming song is stretched onto the outgoing one. */
    DJ_BLEND,

    /** On the outgoing song's bars, at each song's own tempo. */
    DJ_FILTER,
}

/**
 * The planned transition for one pair of tracks, in outgoing-track timeline
 * seconds. A plan is produced on every tick; the controller arms it once the
 * playhead is close enough to [transitionStart].
 */
data class TransitionPlan(
    /** Whether the seek bar may show the window: not for a gapless join. */
    val markerVisible: Boolean = false,
    /** The planner's one-line account of the plan, for the log. */
    val reason: String = "",
    val transitionStart: Double = 0.0,
    val transitionEnd: Double = 0.0,
    /** The blend's length, in outgoing seconds. */
    val fadeSeconds: Double = 0.0,
    val transitionStyle: TransitionStyle = TransitionStyle.EQUAL_POWER,
    /** Where in the incoming track playback starts. */
    val incomingCueTime: Double = 0.0,
    /** The incoming track's speed through the blend, against the listener's own. */
    val incomingPlaybackRate: Double = 1.0,
    /** The outgoing track's speed through the blend; Automix never moves it. */
    val outgoingPlaybackRate: Double = 1.0,
    /** The blend's length in outgoing beats; 0 off the grid. */
    val transitionBeats: Int = 0,
    /** Whether the low end changes hands at a set point. */
    val bassSwap: Boolean = false,
    /** The outgoing beat, in seconds; 0 without a trusted grid. */
    val beatSeconds: Double = 0.0,
    /** The echo's delay for a style that echoes out; 0 for none. */
    val echoSeconds: Double = 0.0,
    /** Why the planner chose this: the strategy, its reason, any substitution. */
    val policyReasons: List<String> = emptyList(),
    /** The [MixStyleId.id] the blend is rendered with. */
    val mixStyle: String = "",
    /** What the stats line calls the style. */
    val mixStyleName: String = "",
    /** Where in the blend (0..1) the incoming song starts playing. */
    val inStartFraction: Double = 0.0,
) {
    val fadeMs: Long get() = (fadeSeconds * 1000).roundToLong()
}

/**
 * How many times an echo repeats before it is inaudible. The renderer's
 * feedback is sized to this, so the controller keeps the outgoing player
 * alive for this many repeats after the send closes.
 */
const val ECHO_REPEATS = 5

/** The longest echo time; a slow track's beat is halved until it fits. */
const val MAX_ECHO_SECONDS = 1.0

fun echoTailSeconds(echoSeconds: Double): Double = echoSeconds * ECHO_REPEATS
