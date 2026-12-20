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
 * Adapts BitChord's stored [TrackAnalysis] onto the Octave planner's model.
 *
 * Octave's analysis is richer than BitChord's in a few places (sections,
 * phrase scores, genre ids, danceability, acousticness). Where a field has no
 * BitChord source it is left null, which the selector and planner both treat
 * as "no evidence" rather than as a negative answer.
 */

/** Pitch classes as the analyzer spells them, sharps and flats both. */
private val PitchClasses = mapOf(
    "C" to 0, "C♯" to 1, "D♭" to 1, "D" to 2, "D♯" to 3, "E♭" to 3, "E" to 4, "F" to 5,
    "F♯" to 6, "G♭" to 6, "G" to 7, "G♯" to 8, "A♭" to 8, "A" to 9, "A♯" to 10, "B♭" to 10, "B" to 11,
)

/** Camelot wheel numbers by pitch class: major keys are the B ring, minor keys the A ring. */
private val MajorCamelot = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
private val MinorCamelot = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)

/** "F minor" → "4A"; null for a key that cannot be read. */
fun camelotOf(key: String): String? {
    val parts = key.trim().replace('#', '♯').replace('b', '♭').split(' ')
    if (parts.size != 2) return null
    val pitch = PitchClasses[parts[0].replaceFirstChar { it.uppercase() }] ?: return null
    val minor = when (parts[1].lowercase()) {
        "minor" -> true
        "major" -> false
        else -> return null
    }
    val number = if (minor) MinorCamelot[pitch] else MajorCamelot[pitch]
    return "$number${if (minor) "A" else "B"}"
}

/**
 * The bar length implied by the analysis, in seconds.
 *
 * The stored downbeats are the best source; four beats at the measured tempo
 * is the fallback.
 */
fun TrackAnalysis.barLengthSeconds(): Double? {
    if (downbeats.size >= 2) {
        val diffs = downbeats.zipWithNext { a, b -> b - a }.filter { it > 0.2 }
        if (diffs.isNotEmpty()) return diffs.sorted()[diffs.size / 2]
    }
    val beat = beatInterval.takeIf { it > 0.0 } ?: if (bpm > 0) 60.0 / bpm else 0.0
    return if (beat > 0) beat * 4 else null
}

/** The mean of the energy curve, or 0 when there is none. */
private fun TrackAnalysis.meanEnergy(): Double =
    if (energyCurve.isEmpty()) 0.0 else energyCurve.sumOf { it.energy } / energyCurve.size

/**
 * Rough structural sections from the energy curve: eight equal windows, each
 * carrying its mean energy. Null when the curve is too short to split.
 */
private fun TrackAnalysis.derivedSections(): List<OctaveSection>? {
    if (energyCurve.size < 8) return null
    val windows = 8
    val per = energyCurve.size / windows
    return (0 until windows).map { index ->
        val slice = energyCurve.subList(index * per, (index + 1) * per)
        OctaveSection(
            start = slice.first().time,
            energy = slice.sumOf { it.energy } / slice.size,
        )
    }
}

/** Converts a stored analysis into the planner's input model. */
fun TrackAnalysis.toOctaveAnalysis(): OctaveTrackAnalysis {
    val barLength = barLengthSeconds()
    val mixIn = mixInTime.takeIf { it > 0.0 }
        ?: mixInCandidates.maxByOrNull { it.score }?.time
    val salient = mixOutCandidates.maxByOrNull { it.score }?.time
    return OctaveTrackAnalysis(
        bpm = bpm,
        beatPhase = firstBeat,
        beatConfidence = beatConfidence,
        camelot = if (keyConfidence >= 0.25) camelotOf(key) else null,
        leadIn = audibleStartTime ?: 0.0,
        audibleEnd = contentEndTime.takeIf { it > 0.0 } ?: duration,
        energy = meanEnergy(),
        downbeatPhase = downbeats.firstOrNull(),
        barLength = barLength,
        phraseBars = null,
        phrasePhase = null,
        mixInPoint = mixIn,
        sections = derivedSections(),
        salientPoint = salient,
        src = null,
        fadeToBlack = null,
        bars = null,
        phrases = phraseBoundaries.takeIf { it.isNotEmpty() },
        phraseScores = null,
        deadAirStart = contentEndTime.takeIf { it > 0.0 && it < duration - 1.0 },
        loudOnset = pickupTime,
        leadInPeakDb = null,
        genreIds = null,
        danceability = null,
        acousticness = null,
    )
}
