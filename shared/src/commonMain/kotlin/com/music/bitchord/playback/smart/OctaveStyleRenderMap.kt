/*
 * Copyright (C) 2026 BitChord contributors
 *
 * This file is part of BitChord.
 *
 * BitChord is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 *
 * BitChord is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with BitChord. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

/**
 * How one of Octave's render styles is expressed in BitChord's renderer.
 *
 * Octave's catalog automates its own FX rack (delay, reverb, repeater,
 * flanger, gater and filter sends). BitChord's renderer understands a smaller
 * vocabulary, so each Octave style is folded onto the closest combination it
 * does understand, and the original style id stays on the plan for
 * diagnostics. [bassSwapFraction] and [filterSweep] are the renderer's
 * knobs, not Octave's.
 */
data class OctaveRenderProfile(
    val style: TransitionStyle,
    val bassSwapFraction: Double,
    val filterVariant: FilterTransitionVariant,
    val filterSweep: Double,
)

/**
 * The Octave style id → BitChord render profile table.
 *
 * The classification comes from each style's automation metadata: styles that
 * ride a filter (LP/HP cutoff or the filter rack) render as [TransitionStyle.DJ_FILTER],
 * styles that only retime and fade render as [TransitionStyle.DJ_BLEND], the
 * straight fades stay [TransitionStyle.EQUAL_POWER], and the gapless style
 * stays [TransitionStyle.GAPLESS].
 */
fun OctaveStyle.renderProfile(): OctaveRenderProfile = when (id) {
    // Octave's Gapless is a dead-air trim: the outgoing gain closes in the last
    // fraction of a second. Rendered as a blend here because the album case
    // that genuinely wants a seam is routed before the planner ever runs; a
    // 0.12 s cut in the middle of a queue is not what "Automix" promises.
    0 -> OctaveRenderProfile(TransitionStyle.DJ_BLEND, 0.7, FilterTransitionVariant.SWEEP, 0.0)
    1, 2 -> OctaveRenderProfile(TransitionStyle.EQUAL_POWER, 0.5, FilterTransitionVariant.SWEEP, 0.0)
    4 -> OctaveRenderProfile(TransitionStyle.EQUAL_POWER, 0.5, FilterTransitionVariant.SWEEP, 0.0)
    5 -> OctaveRenderProfile(TransitionStyle.DJ_FILTER, 0.5, FilterTransitionVariant.SWEEP, FILTER_SWEEP)
    6, 7 -> OctaveRenderProfile(TransitionStyle.DJ_BLEND, 0.7, FilterTransitionVariant.SWEEP, 0.0)
    8, 9, 12, 14 -> OctaveRenderProfile(TransitionStyle.DJ_FILTER, 0.5, FilterTransitionVariant.SWEEP, FILTER_SWEEP)
    15, 16, 18, 20 -> OctaveRenderProfile(TransitionStyle.DJ_BLEND, 0.7, FilterTransitionVariant.SWEEP, 0.0)
    17, 19 -> OctaveRenderProfile(TransitionStyle.DJ_FILTER, 0.5, FilterTransitionVariant.SWEEP, FILTER_SWEEP)
    33, 44 -> OctaveRenderProfile(TransitionStyle.EQUAL_POWER, 0.5, FilterTransitionVariant.SWEEP, 0.0)
    else -> OctaveRenderProfile(TransitionStyle.EQUAL_POWER, 0.5, FilterTransitionVariant.SWEEP, 0.0)
}
