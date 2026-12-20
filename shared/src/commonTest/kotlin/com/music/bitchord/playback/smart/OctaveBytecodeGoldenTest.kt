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

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Golden values from an offline register-machine trace of Octave's `k9.f`.
 *
 * A small Dalvik interpreter was run directly over `apktool/smali/x9/k9.smali`
 * with the same synthetic analysis fixtures the planner tests use, and these
 * are the fields of the resulting `g9` plan. They pin the parts of the
 * planner that were verified against real bytecode, independently of this
 * port:
 *
 * - matched 120/120 at 10 s: `fireAt=192.0`, `fade=7.95`, `ratio=1.0`,
 *   `seam=BEAT_MATCHED`;
 * - the same pair at 195 s: `fireAt=192.0`, `fade=4.95`;
 * - no analysis at 10 s: `fireAt=197.0`, `fade=2.95`, `kind=AUTOMIX`,
 *   `style=LEGACY`.
 *
 * Fields the trace produced but this port does not reproduce exactly (the
 * incoming cue offset) are documented as divergences in
 * [OctaveAutomixPlanner] rather than asserted here.
 */
class OctaveBytecodeGoldenTest {

    private fun analysis(bpm: Double = 120.0): OctaveTrackAnalysis {
        val bar = 60.0 / bpm * 4
        return OctaveTrackAnalysis(
            bpm = bpm,
            beatConfidence = 0.9,
            camelot = "8B",
            leadIn = 0.5,
            audibleEnd = 198.0,
            energy = 0.5,
            downbeatPhase = 0.5,
            barLength = bar,
            mixInPoint = 8.5,
            salientPoint = 32.0,
            sections = listOf(OctaveSection(0.0, 0.5), OctaveSection(100.0, 0.6)),
            phrases = (1..12).map { it * 16.0 },
            bars = (0 until 100).map { it * 2.0 },
            deadAirStart = 198.0,
        )
    }

    private fun plan(
        out: OctaveTrackAnalysis?,
        incoming: OctaveTrackAnalysis?,
        position: Double = 10.0,
    ): OctavePlan? = OctaveAutomixPlanner.plan(
        OctaveInputs(
            out = out,
            incoming = incoming,
            positionSec = position,
            durationSec = 200.0,
            baseSeconds = 6.0,
            bassSwap = true,
            selfLoop = false,
            incomingReady = true,
            activeLevel = 0.5f,
            automixStyle = OctaveAutomixStyle.AUTOMATIC,
            outId = "out",
            inId = "in",
            preview = true,
        ),
    )

    @Test
    fun matchedPairGolden() {
        val result = plan(analysis(), analysis())!!
        assertEquals(192.0, result.fireAtSec, 1e-9)
        assertEquals(7.95f, result.fadeSeconds, 1e-6f)
        assertEquals(1.0f, result.beatmatchRatio)
        assertEquals(OctaveSeamLaw.BEAT_MATCHED, result.seamLaw)
    }

    @Test
    fun matchedPairPastTheBlendGolden() {
        val result = plan(analysis(), analysis(), position = 195.0)!!
        assertEquals(192.0, result.fireAtSec, 1e-9)
        assertEquals(4.95f, result.fadeSeconds, 1e-6f)
    }

    @Test
    fun noAnalysisGolden() {
        val result = plan(null, null)!!
        assertEquals(197.0, result.fireAtSec, 1e-9)
        assertEquals(2.95f, result.fadeSeconds, 1e-6f)
        assertEquals(OctaveTransitionKind.AUTOMIX, result.kind)
        assertEquals(OctaveAutomixStyle.LEGACY, result.plannerStyle)
    }
}
