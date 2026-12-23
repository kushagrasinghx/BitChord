package com.music.bitchord.playback.smart

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The desktop player's planner.test.ts, on the phone's analysis: the two must mix a pair the same way. */
class MixPlannerTest {
    private fun analysis(
        bpm: Double = 120.0,
        duration: Double = 240.0,
        outroStart: Double = 216.0,
        contentEnd: Double = 0.0,
        audibleStart: Double? = null,
        tailBeats: BeatSide? = null,
        vocals: List<CurveWindow> = emptyList(),
    ) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        duration = duration,
        bpm = bpm,
        beatInterval = 60 / bpm,
        beatConfidence = 0.9,
        downbeats = listOf(0.5),
        firstBeat = 0.5,
        key = "A minor",
        keyConfidence = 0.9,
        audibleStartTime = audibleStart,
        introEndTime = 16.0,
        outroStartTime = outroStart,
        contentEndTime = contentEnd,
        energyCurve = List(240) { EnergySample(it * duration / 240, 0.5) },
        tailBeats = tailBeats,
        vocalWindows = vocals,
    )

    private fun beats(confidence: Double) = BeatSide(emptyList(), emptyList(), 120.0, confidence)

    /** A vocal curve over [start, start + sec) at [level]. */
    private fun sung(start: Double, sec: Int, level: Float) = CurveWindow(start, 10.0, FloatArray(sec * 10) { level })

    private fun plan(
        out: TrackAnalysis,
        into: TrackAnalysis,
        earliest: Double = 0.0,
        seamReason: String? = null,
    ) = MixPlanner.plan(
        MixPlanInput(
            out = out, into = into, outId = "a", inId = "b",
            outDurationSec = out.duration, inDurationSec = into.duration,
            earliestOutSec = earliest, maxBars = 16, seamReason = seamReason,
        ),
    )

    private fun facts(
        haveAnalysis: Boolean = true,
        outGrid: Boolean = true,
        beatLocked: Boolean = true,
        keysClash: Boolean = false,
        vocalClash: Boolean = false,
        soft: Boolean = false,
        strongEntry: Boolean = false,
        runwaySec: Double = 60.0,
        barsAvailable: Int = 10,
        inId: String = "b",
    ) = PairFacts(haveAnalysis, outGrid, beatLocked, keysClash, vocalClash, soft, strongEntry, runwaySec, barsAvailable, "a", inId)

    private fun close(expected: Double, actual: Double, tolerance: Double = 1e-6) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected, got $actual")

    // ---- the strategy ------------------------------------------------------------------------

    @Test
    fun joinsGaplessWithTooLittleRoomAndCrossfadesWithoutAnalysis() {
        assertEquals(MixStyleId.SEAM, MixStrategy.select(facts(runwaySec = 1.0)).style.id)
        assertEquals(MixStyleId.CROSSFADE, MixStrategy.select(facts(haveAnalysis = false)).style.id)
    }

    @Test
    fun routesEachKindOfPairToItsStrategy() {
        assertEquals("groove", MixStrategy.select(facts()).strategy)
        assertEquals("groove-clash", MixStrategy.select(facts(keysClash = true)).strategy)
        assertEquals(MixStyleId.BEAT_ECHO_OUT, MixStrategy.select(facts(vocalClash = true)).style.id)
        assertEquals("phrase", MixStrategy.select(facts(beatLocked = false)).strategy)
        assertEquals(MixStyleId.ECHO_OUT, MixStrategy.select(facts(beatLocked = false, vocalClash = true)).style.id)
        assertEquals(MixStyleId.SOFT_LANDING, MixStrategy.select(facts(soft = true)).style.id)
        assertEquals(MixStyleId.CROSSFADE, MixStrategy.select(facts(outGrid = false, beatLocked = false)).style.id)
    }

    @Test
    fun breaksATieByThePairTheSameWayEveryTime() {
        val picks = mutableSetOf<MixStyleId>()
        for (inId in listOf("b", "c", "d", "e", "f", "g")) {
            val first = MixStrategy.select(facts(inId = inId)).selected
            assertEquals(first, MixStrategy.select(facts(inId = inId)).selected)
            picks += first
        }
        assertEquals(setOf(MixStyleId.BASS_SWAP, MixStyleId.FILTER_SWEEP), picks)
        // djb2("a:b"), unsigned: the desktop's number, so a pair mixes the same on both
        assertEquals(193484642L, MixStrategy.pairHash("a", "b"))
    }

    @Test
    fun prefersTheEarlyHandoverWhenTheNextSongComesInStrong() {
        assertEquals(MixStyleId.EARLY_HANDOVER, MixStrategy.select(facts(strongEntry = true)).selected)
    }

    @Test
    fun swapsALongStyleForAShorterOneWhenItsBarsDoNotFit() {
        val d = MixStrategy.select(facts(barsAvailable = 4))
        assertEquals(MixStyleId.QUICK_SWAP, d.style.id)
        assertTrue(d.substitute!!.startsWith("short-runway ") && d.substitute!!.endsWith(" → quick-swap"))
    }

    // ---- the planner -------------------------------------------------------------------------

    @Test
    fun beatMatchesAPairOneTempoApartOnTheOutgoingPhrase() {
        val p = plan(analysis(), analysis(bpm = 118.0))
        assertTrue(p.style.beatMatched)
        close(120.0 / 118.0, p.rate)
        assertTrue(p.durationSec <= 20)
        // 8 bars at 120 BPM: 16 s
        assertEquals(8, p.bars)
        // on a phrase of the outgoing grid (8 bars = 16 s from the downbeat at 0.5)
        val phrases = (p.mixOutSec - 0.5) / 16
        close(0.0, phrases - Math.round(phrases))
        assertTrue(p.mixOutSec + p.durationSec <= 240)
    }

    @Test
    fun capsABlendAtAQuarterOfAShortSong() {
        val p = plan(analysis(duration = 40.0, outroStart = 36.0), analysis())
        assertTrue(p.durationSec <= 10, "${p.durationSec}")
    }

    @Test
    fun placesAPairItCannotStretchOnThePhraseAtTheIncomingTempo() {
        val p = plan(analysis(), analysis(bpm = 90.0))
        assertEquals("phrase", p.decision.strategy)
        assertEquals(1.0, p.rate)
    }

    @Test
    fun givesALoosePulseSongASoftLandingIntoItsAudibleEnd() {
        val out = analysis(tailBeats = beats(0.4), contentEnd = 231.0)
        val into = analysis(audibleStart = 1.2)
        val p = plan(out, into)
        assertEquals(MixStyleId.SOFT_LANDING, p.style.id)
        close(231 - 0.3, p.mixOutSec + p.durationSec)
        close(1.2, p.mixInSec)
    }

    @Test
    fun joinsTwoSongsFromOneAlbumGaplessWhenTold() {
        val p = plan(analysis(contentEnd = 238.0), analysis(), seamReason = "same album")
        assertEquals(MixStyleId.SEAM, p.style.id)
        assertTrue(p.durationSec < 0.2)
        close(238 - 0.08, p.mixOutSec)
    }

    @Test
    fun keepsTwoVocalsFromOverlapping() {
        val out = analysis(vocals = listOf(sung(170.0, 70, 0.6f)))
        val into = analysis(vocals = listOf(sung(0.0, 45, 0.6f)))
        val p = plan(out, into)
        assertTrue(p.facts.vocalClash)
        assertEquals("groove-clash", p.decision.strategy)
    }

    @Test
    fun neverStartsEarlierThanTheEarliestPointItIsGiven() {
        val p = plan(analysis(), analysis(), earliest = 230.0)
        assertTrue(p.mixOutSec >= 230)
        assertTrue(p.mixOutSec + p.durationSec <= 240)
    }

    @Test
    fun anUnanalysedPairCrossfadesAtTheEnd() {
        val p = plan(analysis(), TrackAnalysis())
        assertEquals(MixStyleId.CROSSFADE, p.style.id)
        close(240 - 0.3, p.mixOutSec + p.durationSec)
    }

    @Test
    fun readsKeysOntoTheCamelotWheel() {
        assertEquals(8 to true, MixPlanner.camelot("A minor"))
        assertEquals(8 to false, MixPlanner.camelot("C major"))
        assertEquals(4 to true, MixPlanner.camelot("F minor"))
        assertEquals(2 to false, MixPlanner.camelot("F♯ major"))
        assertEquals(0.0, MixPlanner.camelotScore(8 to true, 4 to true))
    }

    @Test
    fun anEchoOutCuesTheIncomingSongAndStartsItPartWayIn() {
        val out = analysis(vocals = listOf(sung(170.0, 70, 0.6f)))
        val into = analysis(bpm = 90.0, vocals = listOf(sung(0.0, 45, 0.6f)))
        val p = plan(out, into)
        assertEquals(MixStyleId.ECHO_OUT, p.style.id)
        val t = MixPlanner.toTransitionPlan(p)
        assertEquals(0.4, t.inStartFraction)
        assertTrue(t.echoSeconds > 0 && t.echoSeconds <= MAX_ECHO_SECONDS)
        assertEquals(TransitionStyle.DJ_FILTER, t.transitionStyle)
    }

    /** A level curve at 10 frames a second from [start]: [levels] in order, each for [sec] seconds. */
    private fun levels(start: Double, vararg levels: Pair<Double, Int>) = CurveWindow(
        start,
        10.0,
        levels.flatMap { (level, sec) -> List(sec * 10) { level.toFloat() } }.toFloatArray(),
    )

    @Test
    fun aGaplessJoinKeepsASoftIntroAndSkipsOnlySilence() {
        // Two seconds of silence, six of a soft intro 30 dB down, then the song.
        val soft = analysis(audibleStart = 8.0).copy(
            levelWindows = listOf(levels(0.0, 0.0 to 2, 0.45 to 6, 0.95 to 22)),
        )
        val p = plan(analysis(contentEnd = 238.0), soft, seamReason = "same album")
        assertEquals(MixStyleId.SEAM, p.style.id)
        close(2.0, p.mixInSec)
    }

    @Test
    fun aSongsSoundEndsAtItsLastAudibleMomentNotItsLastLoudOne() {
        // A fade-out to the end of the file: still sound, so the join waits for it.
        val fading = analysis(contentEnd = 225.0).copy(
            levelWindows = listOf(levels(0.0, 0.95 to 30), levels(210.0, 0.95 to 15, 0.4 to 15)),
        )
        val p = plan(fading, analysis(), seamReason = "same album")
        assertTrue(p.mixOutSec > 239.0, "joined at ${p.mixOutSec}")
    }

    // ---- the lanes ---------------------------------------------------------------------------

    @Test
    fun holdsTheEndsAndSweepsAFilterInReferences() {
        val keys = MixStyles[MixStyleId.FILTER_HANDOVER].out[MixLane.HP]
        assertEquals(20.0, MixStyles.laneValue(MixLane.HP, keys, 0.0))
        close(1800.0, MixStyles.laneValue(MixLane.HP, keys, 1.0))
        // halfway in references between 20 and 1800 Hz is their geometric mean
        close(sqrt(20.0 * 1800), MixStyles.laneValue(MixLane.HP, keys, 0.5))
        assertEquals(20.0, MixStyles.laneValue(MixLane.HP, null, 0.5))
    }

    @Test
    fun crossesGainsAtEqualPower() {
        val style = MixStyles[MixStyleId.BASS_SWAP]
        val out = MixStyles.value(style, true, MixLane.GAIN, 0.5)
        val into = MixStyles.value(style, false, MixLane.GAIN, 0.5)
        close(1.0, out * out + into * into)
    }

    @Test
    fun aMidSongOutroDoesNotPullTheMixIntoTheMiddle() {
        // the analyzer read an energy dip at 1:40 of a 4:00 song as its outro
        val p = plan(analysis(outroStart = 100.0, tailBeats = beats(0.9)), analysis())
        assertTrue(p.mixOutSec >= 0.75 * 240, "mixed at ${p.mixOutSec}")
        assertTrue(p.mixOutSec + p.durationSec <= 240)
        // ridden into the end instead, as with no outro at all
        assertTrue(p.mixOutSec + p.durationSec >= 240 - 0.3 - 2 * 2.0 - 16 * 2.0, "ended at ${p.mixOutSec + p.durationSec}")
    }

    @Test
    fun everyMixStartsInTheLastQuarter() {
        for (duration in listOf(40.0, 90.0, 180.0, 240.0, 420.0)) {
            for (outro in listOf(0.0, 0.3, 0.5, 0.7, 0.9).map { it * duration }) {
                for (tail in listOf(null, beats(0.3), beats(0.9))) {
                    val p = plan(analysis(duration = duration, outroStart = outro, tailBeats = tail), analysis())
                    assertTrue(
                        p.mixOutSec >= 0.75 * duration - 1e-6,
                        "${p.style.id} on a ${duration}s song, outro $outro: mixed at ${p.mixOutSec}",
                    )
                }
            }
        }
    }
}
