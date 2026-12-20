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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The seam between Octave's planner and BitChord's renderer contract.
 */
class OctaveTransitionIntegrationTest {

    private fun track(
        id: String,
        bpm: Double,
        key: String = "C major",
        duration: Double = 200.0,
        albumId: String = "",
    ): TrackAnalysis {
        val beat = 60.0 / bpm
        val downbeats = generateSequence(0.5) { it + 4 * beat }.takeWhile { it < duration - 1 }.toList()
        val energy = (0 until (duration * 2).toInt()).map { EnergySample(it / 2.0, 1.0) }
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = id,
            duration = duration,
            bpm = bpm,
            beatInterval = beat,
            beatConfidence = 0.9,
            downbeats = downbeats,
            phraseBoundaries = downbeats.filterIndexed { index, _ -> index % 8 == 0 },
            firstBeat = 0.5,
            key = key,
            keyConfidence = 0.9,
            audibleStartTime = 0.5,
            contentEndTime = duration - 2,
            mixInTime = downbeats[4],
            energyCurve = energy,
        )
    }

    private fun info(track: TrackAnalysis, albumId: String = "") = TransitionTrackInfo(
        id = track.trackId,
        durationMs = (track.duration * 1000).toLong(),
        title = track.trackId,
        albumId = albumId,
    )

    private fun plan(
        current: TrackAnalysis,
        next: TrackAnalysis,
        advanced: Boolean = true,
        albumSequential: Boolean = false,
        currentAlbum: String = "",
        nextAlbum: String = "",
    ) = planTransition(
        analysis = current,
        nextAnalysis = next,
        currentTrack = info(current, currentAlbum),
        nextTrack = info(next, nextAlbum),
        currentTime = 10.0,
        duration = current.duration,
        mode = CrossfadeMode.SMART,
        albumSequential = albumSequential,
        advanced = advanced,
    )

    @Test
    fun smartModeIsPlannedByOctave() {
        val plan = plan(track("a", 120.0), track("b", 120.0))
        assertFalse(plan.blocked)
        assertTrue(plan.reason.startsWith("octave-"), "reason=${plan.reason}")
        assertTrue(plan.transitionStart > 0.0)
        assertTrue(plan.transitionEnd >= plan.transitionStart)
        assertTrue(plan.fadeSeconds > 0.0)
    }

    @Test
    fun advancedOffTakesOctavesSimplifiedPath() {
        val plan = plan(track("a", 120.0), track("b", 120.0), advanced = false)
        assertFalse(plan.blocked)
        assertEquals(TransitionStyle.EQUAL_POWER, plan.transitionStyle)
    }

    @Test
    fun sameAlbumIsStillAGaplessSeam() {
        val plan = plan(
            track("a", 120.0),
            track("b", 120.0),
            albumSequential = true,
            currentAlbum = "album",
            nextAlbum = "album",
        )
        assertEquals(TransitionStyle.GAPLESS, plan.transitionStyle)
        assertTrue(plan.reason in setOf("same-album-gapless", "before-gapless-window"))
    }

    @Test
    fun spokenOrLiveIsBlocked() {
        val live = track("b", 120.0).copy()
        val plan = planTransition(
            analysis = track("a", 120.0),
            nextAnalysis = live,
            currentTrack = TransitionTrackInfo("a", 200_000),
            nextTrack = TransitionTrackInfo("b", 200_000, title = "Live at Wembley"),
            currentTime = 10.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
        )
        assertTrue(plan.blocked)
        assertEquals("blocked-speech-or-live", plan.reason)
    }

    @Test
    fun audibleOutgoingDeckKeepsItsTempoAndNoEchoIsPlanned() {
        val plan = plan(track("a", 120.0), track("b", 111.0))
        assertEquals(1.0, plan.outgoingPlaybackRate)
        assertEquals(0.0, plan.echoSeconds)
        assertFalse(plan.phaseLock, "phase correction must not pulse AudioTrack speed while audible")
    }
}
