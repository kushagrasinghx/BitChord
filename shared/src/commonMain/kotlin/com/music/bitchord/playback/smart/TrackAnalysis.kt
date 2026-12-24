/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into BitChord -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

import kotlin.math.log10
import kotlin.math.pow

/**
 * Stored offline analysis for one track, in that track's own timeline seconds.
 *
 * This is the contract between [TrackAnalyzer] and [MixPlanner]. Nothing
 * here is PCM: the planner reads these fields and their confidences, and
 * never touches audio. Every field is optional, because the planner degrades
 * on missing evidence rather than requiring it; an all-defaults instance is a
 * legitimate input that simply plans a plain crossfade.
 *
 * Phase 1 fills every field from DSP alone (see native/analyzer/), so
 * [beatConfidence] and [vocalActivityMask] are heuristics rather than a
 * trained model's output — the planner already treats them with the same
 * scrutiny it would a model that failed to load.
 */
data class TrackAnalysis(
    /**
     * Blank means "no status was reported", which counts as ready. Any other
     * value must be [STATUS_READY] for the planner to trust the rest of the
     * fields.
     */
    val status: String = "",
    /** Guards against a stale analysis being paired with the wrong track. */
    val trackId: String = "",
    val duration: Double = 0.0,

    val bpm: Double = 0.0,
    /**
     * Seconds per beat. Redundant with [bpm], but the analyzer measures it
     * directly and it survives tempo drift better, so it is preferred
     * wherever both are available.
     */
    val beatInterval: Double = 0.0,
    /**
     * How far the beat grid can be trusted, 0..1. A catalog tempo lookup
     * merges in at 0, so a metadata BPM alone can never authorize
     * beat-matching.
     */
    val beatConfidence: Double = 0.0,
    val downbeats: List<Double> = emptyList(),
    val phraseBoundaries: List<Double> = emptyList(),
    val firstBeat: Double = 0.0,

    val key: String = "",
    val keyConfidence: Double = 0.0,

    /** Where the file starts making sound, and where the first musical event lands. */
    val audibleStartTime: Double? = null,
    val pickupTime: Double? = null,
    val introEndTime: Double = 0.0,
    /** Where the content actually ends, excluding trailing silence. */
    val contentEndTime: Double = 0.0,
    val outroStartTime: Double = 0.0,

    val mixInTime: Double = 0.0,
    val mixOutTime: Double = 0.0,
    val mixInCandidates: List<MixCandidate> = emptyList(),
    val mixOutCandidates: List<MixCandidate> = emptyList(),

    val energyCurve: List<EnergySample> = emptyList(),
    /** Low-band energy, present only when the analyzer ran a band split. Drives the bass swap. */
    val lowEnergyCurve: List<EnergySample> = emptyList(),
    /**
     * Per-sample vocal activity, indexed against [energyCurve] sample times.
     * Empty, or any length other than the energy curve's, means "no
     * evidence", which never blocks a transition.
     */
    val vocalActivityMask: List<Double> = emptyList(),
    /** Whole-track vocal likelihood, distinct from the per-sample [vocalActivityMask]. */
    val vocalProbability: Double = 0.0,

    /**
     * Beat This!'s grid over the opening (what the track is mixed *in* on) and
     * over its last minute (what it is mixed *out* on), kept apart. One grid
     * cannot fit both: a breakdown that comes back half a beat off breaks any
     * single fit. Null where the model found too few beats there.
     */
    val headBeats: BeatSide? = null,
    val tailBeats: BeatSide? = null,
    /**
     * The open-unmix model's own output over each window it ran on, unresampled.
     * Unlike [vocalActivityMask] this says where nothing was measured, which is
     * what Automix must not read as instrumental. See [MixPlanner.sungShare].
     */
    val vocalWindows: List<CurveWindow> = emptyList(),
    /**
     * RMS level over the same windows, at [LEVEL_FRAME_RATE]: fine enough to
     * judge one bar's loudness, which the 240-point [energyCurve] is not.
     */
    val levelWindows: List<CurveWindow> = emptyList(),
) {
    /**
     * Whether this analysis actually describes a track, as opposed to standing
     * in for one that has not been analysed or could not be.
     *
     * Both no-analysis states have to be excluded, and they look different: a
     * track nothing has looked at yet has a blank [status], while one whose
     * decode failed is recorded [STATUS_READY] with every field at its default
     * so it is not retried forever. A zero [bpm] is what separates the second
     * from a real result — and it is also the threshold the planner uses, since
     * a tempo outside 40–220 drops a pairing to a plain crossfade anyway.
     */
    val isUsable: Boolean get() = status == STATUS_READY && bpm > 0

    companion object {
        const val STATUS_READY = "ready"
    }
}

/** One point on an energy curve. [energy] is in whatever scale the analyzer chose. */
data class EnergySample(val time: Double, val energy: Double)

/**
 * A candidate point for a transition to enter or leave on. [score] is the
 * analyzer's own confidence; [type] is what it recognized, and carries its
 * own weight during ranking.
 */
data class MixCandidate(val time: Double, val score: Double, val type: String)

/**
 * The model's beats over one stretch of a track, in its own seconds.
 * [bpm] is the tempo across them; [confidence] the grid's, 0..1.
 */
data class BeatSide(
    val beats: List<Double>,
    val downbeats: List<Double>,
    val bpm: Double,
    val confidence: Double,
)

/**
 * A vocal-activity mask value at or above this counts as singing.
 *
 * Measured on the open-unmix mask (Hymn for the Weekend, 2026-10-23): a clear
 * chorus reads 0.57–0.71, a soft verse over the music 0.2–0.4, an instrumental
 * break 0.02–0.15. The old 0.6 called a soft verse instrumental. The DSP
 * fallback mask is rescaled onto this scale when it is stored (see
 * [heuristicVocalOnModelScale]), and unmeasured instants are stored just under
 * it, so neither trips vocal logic on its own.
 */
const val VOCAL_ACTIVE_THRESHOLD = 0.25

/**
 * The DSP heuristic's vocal value, moved onto the model's scale: its own
 * decision boundary (0.6, where it was tuned) lands on [VOCAL_ACTIVE_THRESHOLD],
 * linearly on either side, so it decides exactly what it used to.
 */
fun heuristicVocalOnModelScale(value: Double): Double {
    if (!value.isFinite()) return value
    val v = value.coerceIn(0.0, 1.0)
    return if (v < HEURISTIC_VOCAL_THRESHOLD) {
        v / HEURISTIC_VOCAL_THRESHOLD * VOCAL_ACTIVE_THRESHOLD
    } else {
        VOCAL_ACTIVE_THRESHOLD + (v - HEURISTIC_VOCAL_THRESHOLD) / (1 - HEURISTIC_VOCAL_THRESHOLD) * (1 - VOCAL_ACTIVE_THRESHOLD)
    }
}

/** Where the DSP heuristic was tuned to call a frame sung. */
private const val HEURISTIC_VOCAL_THRESHOLD = 0.6

/** Non-finite guards: `NaN` and `Infinity` read as zero. */
fun Double.orZero(): Double = if (isFinite()) this else 0.0

fun Double?.orZero(): Double = if (this != null && isFinite()) this else 0.0

/** Frames per second of [TrackAnalysis.levelWindows]. */
const val LEVEL_FRAME_RATE = 10.0

/**
 * One curve over one analysed window: [values] at [frameRate] per second from
 * [startTime] (track seconds). The vocal model's output (0..1, compared against
 * [VOCAL_ACTIVE_THRESHOLD]), or the RMS level.
 */
class CurveWindow(
    val startTime: Double,
    val frameRate: Double,
    val values: FloatArray,
) {
    val endTime: Double get() = startTime + values.size / frameRate
}

/** A level window's value for an RMS: -60..0 dBFS onto 0..1, so hundredths are 0.6 dB steps. */
fun levelFromRms(rms: Double): Double =
    if (rms <= 1e-3) 0.0 else ((20 * log10(rms) + 60) / 60).coerceIn(0.0, 1.0)

/** The RMS a [levelFromRms] value stands for. */
fun rmsFromLevel(level: Double): Double = if (level <= 0) 0.0 else 10.0.pow((level * 60 - 60) / 20)
