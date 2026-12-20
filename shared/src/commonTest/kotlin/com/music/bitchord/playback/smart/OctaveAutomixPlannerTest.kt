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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OctaveAutomixPlannerTest {

    private fun inputs(
        out: OctaveTrackAnalysis? = null,
        incoming: OctaveTrackAnalysis? = null,
        position: Double = 10.0,
        duration: Double = 200.0,
        base: Double = 6.0,
        bassSwap: Boolean = false,
        style: OctaveAutomixStyle = OctaveAutomixStyle.AUTOMATIC,
        incomingReady: Boolean = true,
        preview: Boolean = true,
        activeLevel: Float = 0.5f,
    ) = OctaveInputs(
        out = out,
        incoming = incoming,
        positionSec = position,
        durationSec = duration,
        baseSeconds = base,
        bassSwap = bassSwap,
        selfLoop = false,
        incomingReady = incomingReady,
        activeLevel = activeLevel,
        automixStyle = style,
        outId = "out",
        inId = "in",
        preview = preview,
    )

    private fun analysis(
        bpm: Double = 120.0,
        camelot: String? = "8B",
        barLength: Double = 2.0,
        mixIn: Double = 8.5,
    ) = OctaveTrackAnalysis(
        bpm = bpm,
        beatConfidence = 0.9,
        camelot = camelot,
        downbeatPhase = 0.5,
        barLength = barLength,
        mixInPoint = mixIn,
        audibleEnd = 198.0,
        sections = listOf(OctaveSection(0.0, 0.4), OctaveSection(100.0, 0.6), OctaveSection(180.0, 0.3)),
    )

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    @Test
    fun tempoLoopClampsAndFallsBack() {
        assertEquals(6.0, OctaveAutomixPlanner.tempoLoop(6.0, null), 1e-9)
        assertEquals(6.0, OctaveAutomixPlanner.tempoLoop(6.0, 0.0), 1e-9)
        assertEquals(8.0, OctaveAutomixPlanner.tempoLoop(6.0, 120.0), 1e-9)
        assertEquals(12.0, OctaveAutomixPlanner.tempoLoop(6.0, 40.0), 1e-9)
        assertEquals(6.0, OctaveAutomixPlanner.tempoLoop(6.0, 240.0), 1e-9)
    }

    @Test
    fun tempoRatioFoldsIntoTheOctave() {
        assertEquals(1.0, OctaveAutomixPlanner.foldTempoRatio(2.0)!!, 1e-9)
        assertEquals(1.0, OctaveAutomixPlanner.foldTempoRatio(0.5)!!, 1e-9)
        assertEquals(0.85, OctaveAutomixPlanner.foldTempoRatio(1.7)!!, 1e-9)
        assertEquals(1.2, OctaveAutomixPlanner.foldTempoRatio(0.6)!!, 1e-9)
        assertNull(OctaveAutomixPlanner.foldTempoRatio(null))
        assertNull(OctaveAutomixPlanner.foldTempoRatio(0.0))
    }

    @Test
    fun camelotWeightsFollowTheWheel() {
        assertEquals(1.0, OctaveAutomixPlanner.camelotWeight("8B", "8B"))
        assertEquals(0.85, OctaveAutomixPlanner.camelotWeight("8B", "8A"))
        assertEquals(0.8, OctaveAutomixPlanner.camelotWeight("8B", "9B"))
        assertEquals(0.55, OctaveAutomixPlanner.camelotWeight("8B", "9A"))
        assertEquals(0.45, OctaveAutomixPlanner.camelotWeight("8B", "10B"))
        assertEquals(0.3, OctaveAutomixPlanner.camelotWeight("8B", "10A"))
        assertEquals(0.3, OctaveAutomixPlanner.camelotWeight(null, "8B"))
        // The wheel wraps: 1 and 12 are neighbours.
        assertEquals(0.8, OctaveAutomixPlanner.camelotWeight("1A", "12A"))
    }

    @Test
    fun barQuantizationNeedsAGridAndAPositionAfterIt() {
        val analysis = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5)
        assertEquals(4.5, OctaveAutomixPlanner.quantizeToBar(analysis, 5.0)!!, 1e-9)
        assertEquals(0.5, OctaveAutomixPlanner.quantizeToBar(analysis, 0.7)!!, 1e-9)
        assertNull(OctaveAutomixPlanner.quantizeToBar(analysis, 0.2))
        assertNull(OctaveAutomixPlanner.quantizeToBar(null, 5.0))
        assertNull(OctaveAutomixPlanner.quantizeToBar(OctaveTrackAnalysis(barLength = 0.1), 5.0))
    }

    @Test
    fun sectionEnergyFindsTheContainingSection() {
        val sections = listOf(OctaveSection(0.0, 0.2), OctaveSection(10.0, 0.8))
        assertEquals(0.2, OctaveAutomixPlanner.sectionEnergy(sections, 5.0, -1.0), 1e-9)
        assertEquals(0.8, OctaveAutomixPlanner.sectionEnergy(sections, 10.0, -1.0), 1e-9)
        // Before the first section: the first section's energy.
        assertEquals(0.2, OctaveAutomixPlanner.sectionEnergy(sections, -1.0, -1.0), 1e-9)
        // Past the last start: the last section covers to infinity.
        assertEquals(0.8, OctaveAutomixPlanner.sectionEnergy(sections, 500.0, -1.0), 1e-9)
        assertEquals(-1.0, OctaveAutomixPlanner.sectionEnergy(emptyList(), 5.0, -1.0), 1e-9)
        assertEquals(-1.0, OctaveAutomixPlanner.sectionEnergy(null, 5.0, -1.0), 1e-9)
    }

    @Test
    fun fadeToBlackIsBoundedAndGuarded() {
        assertEquals(9.0, OctaveAutomixPlanner.boundedFadeToBlack(null, 5.0, 9.0), 1e-9)
        assertEquals(9.0, OctaveAutomixPlanner.boundedFadeToBlack(OctaveTrackAnalysis(fadeToBlack = 0.0), 5.0, 9.0), 1e-9)
        assertEquals(5.0, OctaveAutomixPlanner.boundedFadeToBlack(OctaveTrackAnalysis(fadeToBlack = 8.0), 5.0, 9.0), 1e-9)
        assertEquals(8.0, OctaveAutomixPlanner.boundedFadeToBlack(OctaveTrackAnalysis(fadeToBlack = 8.0), 0.0, 9.0), 1e-9)
    }

    // ------------------------------------------------------------------
    // Planner
    // ------------------------------------------------------------------

    @Test
    fun rejectsInvalidDurationsAndPositions() {
        assertNull(OctaveAutomixPlanner.plan(inputs(duration = 0.0, position = 0.0)))
        assertNull(OctaveAutomixPlanner.plan(inputs(duration = -1.0, position = 0.0)))
        assertNull(OctaveAutomixPlanner.plan(inputs(duration = 200.0, position = 199.95)))
        assertNull(OctaveAutomixPlanner.plan(inputs(duration = 200.0, position = 210.0)))
    }

    @Test
    fun simplePathIsAPlainCrossfadeWithNoDecision() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(base = 8.0, bassSwap = false)),
        )
        assertEquals(8f, plan.fadeSeconds)
        assertEquals(OctaveTransitionKind.CROSSFADE, plan.kind)
        assertEquals(192.0, plan.fireAtSec, 1e-9)
        assertEquals(OctaveAutomixStyle.LEGACY, plan.plannerStyle)
        assertEquals(OctaveEntryLaw.MIX_IN, plan.entryLaw)
        assertEquals(OctaveSeamLaw.BEAT_MATCHED, plan.seamLaw)
        assertNull(plan.decision)
        assertNull(plan.beatmatchRatio)
    }

    @Test
    fun shortSimpleFadeIsASeam() {
        val plan = assertNotNull(OctaveAutomixPlanner.plan(inputs(base = 0.4, bassSwap = false)))
        assertEquals(OctaveTransitionKind.SEAM, plan.kind)
        assertEquals(0.4f, plan.fadeSeconds)
    }

    @Test
    fun advancedPathWithoutAnalysisUsesTheFallbackAndOctaveStyle() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(base = 6.0, bassSwap = true)),
        )
        assertEquals(OctaveTransitionKind.AUTOMIX, plan.kind)
        assertEquals(OctaveAutomixStyle.LEGACY, plan.plannerStyle)
        assertEquals("fallbackCrossFade", plan.decision?.strategy)
        // No analysis: the final window (3 s minus 0.05) sizes the fade; the
        // unlocked branch needs a pair to lock onto.
        assertEquals(2.95f, plan.fadeSeconds)
        assertEquals(197.0, plan.fireAtSec, 1e-9)
        assertEquals(OctaveSeamLaw.BEAT_MATCHED, plan.seamLaw)
        assertEquals(OctaveGate.UNKNOWN, plan.decision?.gate)
    }

    @Test
    fun matchedPairsKeepTheWholeBarWindow() {
        // 70 BPM: the four-bar loop is clamped to 12 s, not to the 9 s band,
        // because a clean beat-matched pair keeps its window.
        val slowBar = 60.0 / 70.0 * 4
        val out = analysis(bpm = 70.0, barLength = slowBar)
        val incoming = analysis(bpm = 70.0, barLength = slowBar)
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(out = out, incoming = incoming, bassSwap = true)),
        )
        assertEquals(1.0f, plan.beatmatchRatio)
        // The final window keeps 0.05 s of the 12 s.
        assertEquals(11.95f, plan.fadeSeconds)
    }

    @Test
    fun nearSilentOutputShortensTheWindowWithoutAnalysis() {
        val audible = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(bassSwap = true, activeLevel = 0.5f)),
        )
        val silent = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(bassSwap = true, activeLevel = 0.0f)),
        )
        assertEquals(197.0, audible.fireAtSec, 1e-9)
        assertEquals(194.0, silent.fireAtSec, 1e-9)
    }

    @Test
    fun matchedTempoAndKeyProduceABeatMatchedFilterPlan() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(
                inputs(out = analysis(), incoming = analysis(), bassSwap = true),
            ),
        )
        assertEquals(1.0f, plan.beatmatchRatio)
        // The final window caps the 8 s blend at remaining - 0.05.
        assertEquals(7.95f, plan.fadeSeconds)
        assertEquals(192.0, plan.fireAtSec, 1e-9)
        assertEquals(192.5, plan.fireAtSec + 0.5, 1e-9) // seam snaps to the outgoing downbeat
        assertEquals("beatMatchedFilteredCrossFade", plan.decision?.strategy)
        assertEquals(8, plan.decision?.selected)
        assertTrue(plan.filterOut)
        // The beat-grid JOIN aligns the incoming downbeat to the outgoing
        // grid, keeping the mix-in entry rather than restarting the track.
        assertEquals(8.5, plan.startOffsetMs / 1000.0, 1e-9)
        assertEquals(OctaveEntryLaw.JOIN, plan.entryLaw)
    }

    @Test
    fun joinGridKeepsTheMixInEntryInsteadOfRestartingTheTrack() {
        val out = analysis()
        val incoming = analysis(mixIn = 30.0)
        val entry = OctaveAutomixPlanner.chooseIncomingEntry(incoming, out, 150.0, OctaveAutomixStyle.AUTOMATIC)
        assertEquals(OctaveEntryLaw.MIX_IN, entry.law)
        val refined = OctaveAutomixPlanner.refineEntryWithJoinGrid(entry, out, incoming, 150.0)
        assertEquals(OctaveEntryLaw.JOIN, refined.law)
        assertTrue(refined.position >= 30.0 - 1e-9, "refined ${refined.position} restarted before the mix-in")
        assertTrue(refined.position < 30.5 + 1e-9, "refined ${refined.position} is more than a beat past the mix-in")
    }

    @Test
    fun distantTempiAreNotBeatMatched() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(
                inputs(
                    out = analysis(bpm = 120.0),
                    incoming = analysis(bpm = 90.0),
                    bassSwap = true,
                ),
            ),
        )
        assertNull(plan.beatmatchRatio)
    }

    // ------------------------------------------------------------------
    // Exact seam / entry windows (k9.f)
    // ------------------------------------------------------------------

    @Test
    fun appleEntryIsPhaseAlignedToTheNextOutgoingDownbeat() {
        val out = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5)
        val incoming = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.25, mixInPoint = 8.5)
        // position 10 is 75% through the bar -> 0.5 s to the next downbeat;
        // the first incoming bar line after 8.501 is 10.25 -> 9.75.
        val entry = OctaveAutomixPlanner.chooseIncomingEntry(
            incoming = incoming,
            outgoing = out,
            position = 10.0,
            style = OctaveAutomixStyle.APPLE,
        )
        assertEquals(9.75, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.MIX_IN, entry.law)
    }

    @Test
    fun appleEntryFallsBackToMixInWithoutAGrid() {
        val incoming = OctaveTrackAnalysis(mixInPoint = 8.5)
        val entry = OctaveAutomixPlanner.chooseIncomingEntry(
            incoming = incoming,
            outgoing = null,
            position = 10.0,
            style = OctaveAutomixStyle.APPLE,
        )
        assertEquals(8.5, entry.position, 1e-9)
    }

    @Test
    fun legacyEntrySnapsToThePhraseHead() {
        val incoming = OctaveTrackAnalysis(
            barLength = 2.0,
            downbeatPhase = 0.5,
            phraseBars = 8,
            phrasePhase = 0.5,
            mixInPoint = 17.0,
        )
        val entry = OctaveAutomixPlanner.chooseIncomingEntry(
            incoming = incoming,
            outgoing = null,
            position = 10.0,
            style = OctaveAutomixStyle.LEGACY,
        )
        assertEquals(16.5, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.PHRASE_HEAD, entry.law)
    }

    @Test
    fun appleSeamUsesDeadAirWithTheExactClamp() {
        val out = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5, deadAirStart = 199.0)
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = out,
            duration = 200.0,
            endBound = 200.0,
            window = 8.0,
            style = OctaveAutomixStyle.APPLE,
        )
        // gap = clamp(max(1.34, 1.0), 1.34, 4.86) = 1.34
        assertEquals(198.66, seam.position, 1e-9)
        assertEquals(OctaveSeamLaw.JOIN, seam.law)
    }

    @Test
    fun appleSeamClampsToTheWidestWindow() {
        val out = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5, deadAirStart = 150.0)
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = out,
            duration = 200.0,
            endBound = 200.0,
            window = 8.0,
            style = OctaveAutomixStyle.APPLE,
        )
        assertEquals(195.14, seam.position, 1e-9)
    }

    @Test
    fun appleSeamQuantizesToTheBarGrid() {
        val out = OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5)
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = out,
            duration = 200.0,
            endBound = 200.0,
            window = 8.0,
            style = OctaveAutomixStyle.APPLE,
        )
        // target 192 -> floor((192 - 0.5) / 2) * 2 + 0.5 = 190.5.
        assertEquals(190.5, seam.position, 1e-9)
        assertEquals(OctaveSeamLaw.SMART, seam.law)
    }

    @Test
    fun appleSeamClampsToTheWindowWithoutAGrid() {
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = OctaveTrackAnalysis(),
            duration = 200.0,
            endBound = 200.0,
            window = 8.0,
            style = OctaveAutomixStyle.APPLE,
        )
        assertEquals(200.0 - 7.29, seam.position, 1e-9)
        assertEquals(OctaveSeamLaw.SMART, seam.law)
    }

    @Test
    fun appleSeamRaisesAShortWindowToTheMinimum() {
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = OctaveTrackAnalysis(),
            duration = 200.0,
            endBound = 200.0,
            window = 2.0,
            style = OctaveAutomixStyle.APPLE,
        )
        assertEquals(200.0 - 3.66, seam.position, 1e-9)
    }

    @Test
    fun legacySeamSnapsToAPhraseWithinTwoBars() {
        val out = OctaveTrackAnalysis(
            barLength = 2.0,
            downbeatPhase = 0.5,
            phraseBars = 8,
            phrasePhase = 0.5,
        )
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = out,
            duration = 200.0,
            endBound = 200.0,
            window = 3.0,
            style = OctaveAutomixStyle.LEGACY,
        )
        assertEquals(192.5, seam.position, 1e-9)
        assertEquals(OctaveSeamLaw.BEAT_MATCHED, seam.law)
    }

    @Test
    fun legacySeamKeepsTheTargetWhenNoPhraseIsClose() {
        val out = OctaveTrackAnalysis(
            barLength = 2.0,
            downbeatPhase = 0.5,
            phraseBars = 8,
            phrasePhase = 0.5,
        )
        val seam = OctaveAutomixPlanner.chooseOutgoingSeam(
            out = out,
            duration = 200.0,
            endBound = 200.0,
            window = 8.0,
            style = OctaveAutomixStyle.LEGACY,
        )
        assertEquals(192.0, seam.position, 1e-9)
    }

    @Test
    fun smartCrossFadeReanchorsOnTheBarGrid() {
        val out = analysis(bpm = 120.0, mixIn = 8.5).copy(
            fadeToBlack = 100.0,
            deadAirStart = 150.0,
        )
        val incoming = analysis(bpm = 90.0, mixIn = 8.5).copy(loudOnset = 8.0)
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(out = out, incoming = incoming, bassSwap = true)),
        )
        assertEquals("smartCrossFade", plan.decision?.strategy)
        // boundedFadeToBlack(100) quantized to the 2 s bar grid from 0.5 = 98.5
        assertEquals(98.5, plan.fireAtSec, 1e-9)
        assertEquals(OctaveSeamLaw.SMART, plan.seamLaw)
    }

    @Test
    fun smartCrossFadeWithoutFadeToBlackUsesTheClampedWindow() {
        val out = analysis(bpm = 120.0, mixIn = 8.5).copy(deadAirStart = 150.0)
        val incoming = analysis(bpm = 90.0, mixIn = 8.5).copy(loudOnset = 8.0)
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(out = out, incoming = incoming, bassSwap = true)),
        )
        assertEquals("smartCrossFade", plan.decision?.strategy)
        // window 3 s clamped up to 3.66 s before the end
        assertEquals(196.34, plan.fireAtSec, 1e-9)
        assertEquals(OctaveSeamLaw.SMART, plan.seamLaw)
    }

    @Test
    fun unlockedPairCapsTheFadeAtTwoPointSixOne() {
        // No bar length and no tempo ratio; dead air without a quiet head
        // pushes past Smart Cross-Fade to Dead-Air Removal.
        val out = OctaveTrackAnalysis(bpm = 120.0, beatConfidence = 0.9, deadAirStart = 150.0)
        val incoming = OctaveTrackAnalysis(bpm = 90.0, beatConfidence = 0.9)
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(inputs(out = out, incoming = incoming, bassSwap = true)),
        )
        assertNull(plan.beatmatchRatio)
        assertEquals(OctaveSeamLaw.UNLOCKED, plan.seamLaw)
        assertEquals(2.61f, plan.fadeSeconds)
    }

    @Test
    fun noIncomingDeckMeansAnEndSeam() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(
                inputs(
                    bassSwap = true,
                    incomingReady = false,
                    preview = false,
                    position = 199.9,
                ),
            ),
        )
        assertEquals(0f, plan.fadeSeconds)
    }

    // ------------------------------------------------------------------
    // Final window guard (k9.f L4180-L4260)
    // ------------------------------------------------------------------

    private fun window(
        fireAt: Double = 192.0,
        fade: Double = 8.0,
        position: Double = 10.0,
        endBound: Double = 200.0,
        preview: Boolean = false,
        selfLoop: Boolean = false,
        incomingReady: Boolean = true,
    ) = OctaveAutomixPlanner.finalizeWindow(
        fireAt = fireAt,
        fade = fade,
        position = position,
        endBound = endBound,
        preview = preview,
        selfLoop = selfLoop,
        incomingReady = incomingReady,
        fadeLimit = 20.0,
        phaseFactor = 1.0,
    )

    @Test
    fun nonPreviewCannotPlanBeforeTheFiringPoint() {
        assertNull(window())
        assertNotNull(window(position = 192.0))
    }

    @Test
    fun previewPlansAheadAsIfAtTheFiringPoint() {
        val result = assertNotNull(window(preview = true))
        assertEquals(192.0, result.fireAt, 1e-9)
        // start = max(10, 192) = 192; remaining = 8 -> min(8, 7.95).
        assertEquals(7.95f, result.fadeSeconds, 1e-6f)
    }

    @Test
    fun fadeIsCappedByTheRemainingWindow() {
        val result = assertNotNull(window(position = 195.0))
        // remaining = 5 -> min(8, 4.95).
        assertEquals(4.95f, result.fadeSeconds, 1e-6f)
    }

    @Test
    fun nothingStagedOnlyAllowsAnEndSeam() {
        assertNull(window(position = 195.0, incomingReady = false))
        val seam = assertNotNull(window(position = 199.9, incomingReady = false))
        assertEquals(0f, seam.fadeSeconds)
    }

    @Test
    fun selfLoopKeepsTheBlendWithoutAnIncomingDeck() {
        val result = assertNotNull(window(position = 195.0, incomingReady = false, selfLoop = true))
        assertEquals(4.95f, result.fadeSeconds, 1e-6f)
    }

    // ------------------------------------------------------------------
    // Section-energy re-ranking (k9.f Lb50-Lbe3)
    // ------------------------------------------------------------------

    @Test
    fun sectionEnergyReranksThePairWhenItImprovesTheMatch() {
        val out = OctaveTrackAnalysis(
            sections = listOf(
                OctaveSection(0.0, 0.5),
                OctaveSection(180.0, 0.9),
                OctaveSection(190.0, 0.1),
            ),
        )
        val incoming = OctaveTrackAnalysis(
            leadIn = 2.0,
            sections = listOf(
                OctaveSection(0.0, 0.5),
                OctaveSection(110.0, 0.9),
                OctaveSection(120.0, 0.9),
            ),
        )
        val window = assertNotNull(
            OctaveAutomixPlanner.refineSeamBySectionEnergy(
                out = out,
                incoming = incoming,
                fireAt = 190.0,
                entry = 120.0,
                duration = 200.0,
            ),
        )
        // The energy at 190 (0.1) mismatches the incoming 0.9; 180 matches it.
        assertEquals(180.0, window.fireAt, 1e-9)
        assertEquals(120.0, window.entry, 1e-9)
    }

    @Test
    fun sectionEnergyKeepsThePairWhenNothingScoresBetter() {
        val flat = listOf(OctaveSection(0.0, 0.5), OctaveSection(100.0, 0.5), OctaveSection(190.0, 0.5))
        val out = OctaveTrackAnalysis(sections = flat)
        val incoming = OctaveTrackAnalysis(leadIn = 1.0, sections = flat)
        assertNull(
            OctaveAutomixPlanner.refineSeamBySectionEnergy(out, incoming, 190.0, 100.0, 200.0),
        )
    }

    @Test
    fun sectionEnergyNeedsAFiveHundredthImprovement() {
        val out = OctaveTrackAnalysis(
            sections = listOf(
                OctaveSection(0.0, 0.5),
                OctaveSection(189.0, 0.9),
                OctaveSection(190.0, 0.85),
            ),
        )
        val incoming = OctaveTrackAnalysis(
            sections = listOf(OctaveSection(0.0, 0.5), OctaveSection(120.0, 0.9)),
        )
        // 0.57 initial vs 0.573 best: an improvement too small to accept.
        assertNull(
            OctaveAutomixPlanner.refineSeamBySectionEnergy(out, incoming, 190.0, 120.0, 200.0),
        )
    }

    @Test
    fun sectionEnergyNeedsBothSides() {
        assertNull(
            OctaveAutomixPlanner.refineSeamBySectionEnergy(null, null, 10.0, 5.0, 200.0),
        )
        assertNull(
            OctaveAutomixPlanner.refineSeamBySectionEnergy(
                OctaveTrackAnalysis(), OctaveTrackAnalysis(sections = emptyList()), 10.0, 5.0, 200.0,
            ),
        )
    }

    // ------------------------------------------------------------------
    // Seam-law-driven entry placement (k9.f L723-L8d8)
    // ------------------------------------------------------------------

    @Test
    fun authoredSeamPrefersTheSalientPoint() {
        val incoming = OctaveTrackAnalysis(
            leadIn = 0.5,
            mixInPoint = 8.5,
            salientPoint = 32.0,
            phrases = listOf(16.0, 32.0),
        )
        val entry = OctaveAutomixPlanner.salientPhraseEntry(incoming, ratio = 1.0, span = 8.0)
        // window = (1 + 1) * 8 / 2 = 8; salient 32 is on a phrase and > 8 + 0.5 + 0.01.
        assertEquals(24.0, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.SALIENT, entry.law)
    }

    @Test
    fun authoredSeamFallsBackToAPhraseHead() {
        val incoming = OctaveTrackAnalysis(
            leadIn = 0.5,
            mixInPoint = 8.5,
            phrases = listOf(16.0, 40.0),
        )
        val entry = OctaveAutomixPlanner.salientPhraseEntry(incoming, ratio = 1.0, span = 8.0)
        assertEquals(8.0, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.PHRASE_HEAD, entry.law)
    }

    @Test
    fun authoredSeamFallsBackToMixIn() {
        val incoming = OctaveTrackAnalysis(leadIn = 0.5, mixInPoint = 8.5)
        val entry = OctaveAutomixPlanner.salientPhraseEntry(incoming, ratio = 1.0, span = 8.0)
        assertEquals(8.5, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.MIX_IN, entry.law)
    }

    @Test
    fun weakPhraseScoresAreNotTrusted() {
        val incoming = OctaveTrackAnalysis(
            leadIn = 0.5,
            mixInPoint = 8.5,
            phrases = listOf(16.0),
            phraseScores = listOf(900),
        )
        val entry = OctaveAutomixPlanner.salientPhraseEntry(incoming, ratio = 1.0, span = 8.0)
        assertEquals(OctaveEntryLaw.MIX_IN, entry.law)
    }

    @Test
    fun quietHeadJoinNeedsAQuietPeakAndALeadIn() {
        assertEquals(
            OctaveAutomixPlanner.EntryChoice(2.0, OctaveEntryLaw.JOIN),
            OctaveAutomixPlanner.quietHeadJoinEntry(
                OctaveTrackAnalysis(leadIn = 2.0, leadInPeakDb = -45.0),
            ),
        )
        assertNull(
            OctaveAutomixPlanner.quietHeadJoinEntry(
                OctaveTrackAnalysis(leadIn = 2.0, leadInPeakDb = -30.0),
            ),
        )
        assertNull(
            OctaveAutomixPlanner.quietHeadJoinEntry(
                OctaveTrackAnalysis(leadIn = 0.01, leadInPeakDb = -45.0),
            ),
        )
        assertNull(OctaveAutomixPlanner.quietHeadJoinEntry(null))
    }

    @Test
    fun entryForSeamLawDispatchesLikeTheOriginalSwitch() {
        val loudIncoming = OctaveTrackAnalysis(
            barLength = 2.0,
            downbeatPhase = 0.5,
            mixInPoint = 8.5,
            loudOnset = 11.0,
        )
        assertEquals(
            OctaveEntryLaw.SMART_EARLY,
            OctaveAutomixPlanner.entryForSeamLaw(
                OctaveSeamLaw.SMART, loudIncoming, ratio = 1.0, span = 8.0,
            )?.law,
        )
        assertEquals(
            OctaveEntryLaw.MIX_IN,
            OctaveAutomixPlanner.entryForSeamLaw(
                OctaveSeamLaw.AUTHORED, OctaveTrackAnalysis(mixInPoint = 4.0), ratio = 1.0, span = 8.0,
            )?.law,
        )
        assertNull(
            OctaveAutomixPlanner.entryForSeamLaw(
                OctaveSeamLaw.JOIN, OctaveTrackAnalysis(leadIn = 2.0, leadInPeakDb = -30.0), null, 8.0,
            ),
        )
        assertNull(
            OctaveAutomixPlanner.entryForSeamLaw(
                OctaveSeamLaw.BEAT_MATCHED, loudIncoming, ratio = 1.0, span = 8.0,
            ),
        )
    }

    // ------------------------------------------------------------------
    // Loud-onset SMART_EARLY entry (k9.f L81b-L887)
    // ------------------------------------------------------------------

    @Test
    fun smartEarlyEntryCuesAtTheQuantizedLoudOnset() {
        val incoming = OctaveTrackAnalysis(
            barLength = 2.0,
            downbeatPhase = 0.5,
            mixInPoint = 8.5,
            loudOnset = 11.0,
        )
        val entry = assertNotNull(OctaveAutomixPlanner.smartEarlyEntry(incoming))
        assertEquals(10.5, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.SMART_EARLY, entry.law)
    }

    @Test
    fun smartEarlyEntryNeedsAUsableOnset() {
        assertNull(OctaveAutomixPlanner.smartEarlyEntry(null))
        // Quantizes to 0.5, which is not past the threshold.
        assertNull(
            OctaveAutomixPlanner.smartEarlyEntry(
                OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5, loudOnset = 0.3),
            ),
        )
        // No bar grid to quantize against.
        assertNull(
            OctaveAutomixPlanner.smartEarlyEntry(OctaveTrackAnalysis(loudOnset = 11.0)),
        )
        // Outside the accepted onset range.
        assertNull(
            OctaveAutomixPlanner.smartEarlyEntry(
                OctaveTrackAnalysis(barLength = 2.0, downbeatPhase = 0.5, loudOnset = 60.0),
            ),
        )
    }

    // ------------------------------------------------------------------
    // Beat-grid JOIN entry (k9.f L984-L9dd)
    // ------------------------------------------------------------------

    @Test
    fun joinEntryAlignsTheIncomingBeatToTheOutgoingBeat() {
        val out = OctaveTrackAnalysis(bpm = 120.0, beatPhase = 0.25, beatConfidence = 0.9)
        val incoming = OctaveTrackAnalysis(
            bpm = 120.0,
            beatPhase = 0.1,
            beatConfidence = 0.9,
            leadIn = 0.5,
        )
        val entry = OctaveAutomixPlanner.refineEntryWithJoinGrid(
            entry = OctaveAutomixPlanner.EntryChoice(0.5, OctaveEntryLaw.MIX_IN),
            out = out,
            incoming = incoming,
            position = 10.0,
        )
        // Outgoing beat 0.5 s at phase 0.5 leaves 0.25 s; the first incoming
        // beat after 0.501 is 0.6, so 0.35 wraps forward to 0.85.
        assertEquals(0.85, entry.position, 1e-9)
        assertEquals(OctaveEntryLaw.JOIN, entry.law)
    }

    @Test
    fun joinEntryNeedsConfidentBeatGrids() {
        val weak = OctaveTrackAnalysis(bpm = 120.0, beatConfidence = 0.1)
        val entry = OctaveAutomixPlanner.EntryChoice(0.5, OctaveEntryLaw.MIX_IN)
        assertEquals(
            entry,
            OctaveAutomixPlanner.refineEntryWithJoinGrid(entry, weak, weak, 10.0),
        )
    }

    @Test
    fun joinEntryKeepsAnAuthoredPhraseHead() {
        val entry = OctaveAutomixPlanner.EntryChoice(4.0, OctaveEntryLaw.PHRASE_HEAD)
        assertEquals(
            entry,
            OctaveAutomixPlanner.refineEntryWithJoinGrid(entry, null, null, 10.0),
        )
    }

    // ------------------------------------------------------------------
    // Phrase-window scoring (k9.f)
    // ------------------------------------------------------------------

    private fun bars(count: Int = 100, step: Double = 2.0) = (0 until count).map { it * step }

    @Test
    fun phraseWindowAlignsToTheNearestPhraseHead() {
        val out = OctaveTrackAnalysis(bars = bars(), phrases = listOf(172.0))
        val window = assertNotNull(
            OctaveAutomixPlanner.phraseWindow(out, fadePoint = 192.0, barCount = 8),
        )
        // Last bar <= 192 is index 96; eight bars back is index 88 (176).
        // 176/174 are not phrases, 172 is: start 172, end 188.
        assertEquals(172.0, window.start, 1e-9)
        assertEquals(188.0, window.end, 1e-9)
        assertEquals(2, window.phraseBackoff)
    }

    @Test
    fun phraseWindowWithoutPhrasesEndsAtTheFadePoint() {
        val out = OctaveTrackAnalysis(bars = bars())
        val window = assertNotNull(
            OctaveAutomixPlanner.phraseWindow(out, fadePoint = 192.0, barCount = 8),
        )
        assertEquals(176.0, window.start, 1e-9)
        assertEquals(192.0, window.end, 1e-9)
        assertEquals(0, window.phraseBackoff)
    }

    @Test
    fun phraseWindowGivesUpAfterThreeBars() {
        // 168 sits four bars back, past the search limit.
        val out = OctaveTrackAnalysis(bars = bars(), phrases = listOf(168.0))
        val window = assertNotNull(
            OctaveAutomixPlanner.phraseWindow(out, fadePoint = 192.0, barCount = 8),
        )
        assertEquals(176.0, window.start, 1e-9)
    }

    @Test
    fun phraseWindowNeedsEnoughBars() {
        val out = OctaveTrackAnalysis(bars = bars(count = 8))
        assertNull(OctaveAutomixPlanner.phraseWindow(out, fadePoint = 10.0, barCount = 8))
        assertNull(OctaveAutomixPlanner.phraseWindow(out, fadePoint = -1.0, barCount = 4))
        assertNull(OctaveAutomixPlanner.phraseWindow(null, fadePoint = 10.0, barCount = 4))
        assertNull(OctaveAutomixPlanner.phraseWindow(out, fadePoint = 10.0, barCount = 0))
    }

    @Test
    fun tempoPhaseFactorFollowsTheRatio() {
        val tempoStyle = OctaveAutomixSelector.style8
        val plainStyle = OctaveAutomixSelector.style1
        assertEquals(1.0, OctaveAutomixPlanner.tempoPhaseFactor(1.0, tempoStyle), 1e-9)
        assertEquals(
            (1.0 / 1.2 + 1.0) / 2.0,
            OctaveAutomixPlanner.tempoPhaseFactor(1.2, tempoStyle),
            1e-9,
        )
        assertEquals(1.0, OctaveAutomixPlanner.tempoPhaseFactor(1.2, plainStyle), 1e-9)
        assertEquals(1.0, OctaveAutomixPlanner.tempoPhaseFactor(null, tempoStyle), 1e-9)
    }

    @Test
    fun styleCatalogMapsOntoTheRenderer() {
        // The album segue is routed before planning; in the mix path Gapless
        // renders as a blend rather than a 0.12 s cut.
        assertEquals(TransitionStyle.DJ_BLEND, OctaveAutomixSelector.style0.renderProfile().style)
        assertEquals(TransitionStyle.EQUAL_POWER, OctaveAutomixSelector.style1.renderProfile().style)
        assertEquals(TransitionStyle.DJ_BLEND, OctaveAutomixSelector.style7.renderProfile().style)
        assertEquals(TransitionStyle.DJ_FILTER, OctaveAutomixSelector.style8.renderProfile().style)
        assertEquals(TransitionStyle.DJ_FILTER, OctaveAutomixSelector.style12.renderProfile().style)
        assertEquals(TransitionStyle.DJ_BLEND, OctaveAutomixSelector.style15.renderProfile().style)
        assertEquals(TransitionStyle.DJ_FILTER, OctaveAutomixSelector.style19.renderProfile().style)
        assertEquals(
            FILTER_SWEEP,
            OctaveAutomixSelector.style9.renderProfile().filterSweep,
            1e-9,
        )
        assertEquals(
            0.0,
            OctaveAutomixSelector.style9.renderProfile().bassSwapFraction - 0.5,
            1e-9,
        )
    }

    @Test
    fun explicitStyleIsKept() {
        val plan = assertNotNull(
            OctaveAutomixPlanner.plan(
                inputs(out = analysis(), incoming = analysis(), bassSwap = true, style = OctaveAutomixStyle.APPLE),
            ),
        )
        assertEquals(OctaveAutomixStyle.APPLE, plan.plannerStyle)
        assertNotNull(plan.appleStyle)
    }
}
