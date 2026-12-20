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
 * Octave's transition-style automation catalog, extracted from the static
 * initializers of `x9.e0` and `x9.d0` in the Octave decompilation.
 *
 * Each style is a pair of automation programs, one per side, plus optional FX
 * rack programs. Times are `ATime(relative, offset)`: a fraction of the
 * enclosing span plus a fixed offset in seconds.
 *
 * Generated data: do not hand-edit individual entries. See OctaveAutomation.kt
 * for the evaluator.
 */
private val LIN = OctaveCurve.Linear

val OCTAVE_STYLE_CATALOG: Map<Int, OctaveStyleData> = listOf(
    st(
        0, "Gapless", null,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, EI(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(1.0, -0.3), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 0.3),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        1, "constant-power cross-fade", null,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, EI(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        2, "constant-power long fade-out short fade-in", null,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, EI(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.75, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        4, "Ease-in Ring-out", null,
        out =
        emptyList(),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 2.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        5, "BM - Short filter high to low", 2,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 200.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(1.0, -0.3), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 20000.0, 10.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 1200.0, 20000.0, EI(4.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 0.3),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        6, "Beat-matched long fade-out short fade-in - Same Bar num", null,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, EI(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.75, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        7, "Beat-matched long fade-out dynamic fade-in", null,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, EI(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        8, "BM - Filter high to low", 8,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 200.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(1.0, -0.3), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 20000.0, 10.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 1200.0, 20000.0, EI(4.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 0.3),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        9, "BM - Filter expansion", 8,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 20.0, EO(2.0), t(0.5, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 20.0, 200.0, EO(0.5), t(0.5, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(1.0, -0.3), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 1000.0, 20000.0, EO(0.5), t(0.0, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 1000.0, 20.0, EO(2.0), t(0.5, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 0.3),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        12, "BM - Long filter high to low", 16,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 200.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.25, 0.0), t(0.75, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.75, -0.3), t(0.75, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 20000.0, 10.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.25, 0.0), t(0.75, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 1200.0, 20000.0, EI(4.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.25, 0.0), t(0.75, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.25, 0.0), t(0.25, 0.3),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        14, "No vocal clash one", 10,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 20.0, EO(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 10.0, 300.0, EO(0.5), t(0.0, 0.0), t(0.8, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.PLAYER_GAIN, 1.0, 0.0, LIN, t(0.8, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 250.0, 250.0, EO(0.5), t(0.0, 0.0), t(0.0, 0.0)),
            au(OctaveParam.LP_CUTOFF, 500.0, 20000.0, EI(2.0), t(0.6, 0.0), t(0.8, 0.0)),
            au(OctaveParam.LP_RESO, -5.0, -5.0, EI(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 150.0, 150.0, EI(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            au(OctaveParam.HP_CUTOFF, 150.0, 20.0, EI(2.0), t(0.7, 0.0), t(0.8, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 0.75, LIN, t(0.0, 0.0), t(0.1, 0.0)),
            au(OctaveParam.OUT_GAIN, 0.75, 1.0, LIN, t(0.65, 0.0), t(0.7, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        emptyList(),
        rackIn =
        emptyList(),
    ),
    st(
        15, "Hiphop - Delay out", 4,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 20.0, 200.0, EO(0.5), t(0.25, 0.0), t(0.5, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(1.0, -1.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 200.0, 20000.0, EI(4.0), t(0.25, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 300.0, 20.0, EO(0.5), t(0.25, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.375, 0.0), t(0.375, 1.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("FX_DELAY_DRY_WET", K(0.0), K(100.0), EO(2.0), t(0.0, 0.0), t(0.0, 1.0)),
            ra("FX_DELAY_TIME", Y(2), Y(2), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_DELAY_LP_CUTOFF", K(3000.0), K(3000.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_DELAY_FEEDBACK", K(35.0), K(35.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.5, 0.0), t(0.75, 0.0),
        ),
        rins(
            listOf(
            ra("SEND_MIXER_GAIN", K(1.0), K(0.0), LIN, t(0.0, 0.0), t(0.0, 0.1)),
            ),
            t(0.5, 0.0), t(0.75, 0.0),
        ),
        rins(
            listOf(
            ra("FX_MIXER_WET", K(0.0), K(1.0), EI(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ra("FX_MIXER_DRY", K(1.0), K(0.0), EI(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.5, 0.0), t(0.5, 0.0),
        ),
        ),
        rackIn =
        emptyList(),
    ),
    st(
        16, "Pop - Delay out", 4,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(0.5, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.LP_CUTOFF, 20000.0, 3500.0, EO(2.0), t(0.125, 0.0), t(0.25, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.0, LIN, t(0.375, 0.0), t(0.5, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.PLAYER_GAIN, 1.0, 0.0, LIN, t(0.25, 0.0), t(0.25, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(0.5, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.HP_CUTOFF, 5200.0, 20.0, EO(2.0), t(0.1875, 0.0), t(0.4375, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.1875, 0.0), t(0.375, 0.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("FX_DELAY_DRY_WET", K(0.0), K(100.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_DELAY_TIME", Y(0), Y(0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_DELAY_LP_CUTOFF", K(3500.0), K(3500.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_DELAY_FEEDBACK", K(60.0), K(60.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("SEND_MIXER_GAIN", K(0.0), K(0.5), LIN, t(0.0, 0.0), t(0.25, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("FX_MIXER_WET", K(0.0), K(1.0), EI(2.0), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 0.0),
        ),
        ),
        rackIn =
        emptyList(),
    ),
    st(
        17, "Dance - Repeater", 18,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 0.4467, LIN, t(0.0, 0.0), t(0.4444, 0.0)),
            au(OctaveParam.OUT_GAIN, 0.4467, 1.0, LIN, t(0.4444, 0.0), t(0.7778, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.45, 0.0), t(0.45, 0.0)),
            ra("FILTER_A_CUTOFF", K(20.0), K(1000.0), EO(2.0), t(0.45, 0.0), t(0.8889, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.5556, 0.0), t(0.5556, 0.0)),
            ra("FILTER_B_CUTOFF", K(20000.0), K(2111.0), EO(2.0), t(0.8333, 0.0), t(0.8611, 0.0)),
            ra("FILTER_B_CUTOFF", K(2111.0), K(20.0), EO(2.0), t(0.8611, 0.0), t(0.8889, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.3), K(0.3), EO(2.0), t(0.8611, 0.0), t(0.8611, 0.0)),
            ra("FILTER_B_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REPEATER_ON", K(0.0), K(1.0), EO(2.0), t(0.4444, 0.0), t(0.4444, 0.0)),
            ra("REPEATER_ON", K(1.0), K(0.0), EO(2.0), t(0.8889, 0.0), t(0.8889, 0.0)),
            ra("REPEATER_RATE", K(1.0), K(1.0), EO(2.0), t(0.4444, 0.0), t(0.4444, 0.0)),
            ra("REPEATER_RATE", K(2.0), K(2.0), EO(2.0), t(0.6667, 0.0), t(0.6667, 0.0)),
            ra("REPEATER_RATE", K(3.0), K(3.0), EO(2.0), t(0.7778, 0.0), t(0.7778, 0.0)),
            ra("REPEATER_RATE", K(4.0), K(4.0), EO(2.0), t(0.8333, 0.0), t(0.8333, 0.0)),
            ra("REPEATER_RATE", K(5.0), K(5.0), EO(2.0), t(0.8611, 0.0), t(0.8611, 0.0)),
            ra("REPEATER_MIX", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_ON", K(0.0), K(1.0), EO(2.0), t(0.6389, 0.0), t(0.6389, 0.0)),
            ra("REVERB_TIME", K(6.0), K(6.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_SEND", K(0.0), K(0.56), EO(2.0), t(0.6667, 0.0), t(0.7778, 0.0)),
            ra("REVERB_DRY", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_WET", K(0.7), K(0.7), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_ON", K(0.0), K(1.0), EO(2.0), t(0.6667, 0.0), t(0.6667, 0.0)),
            ra("FLANGER_RATE", K(2.0), K(2.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_MIX", K(0.0), K(0.45), EO(2.0), t(0.6722, 0.0), t(0.8333, 0.0)),
            ra("FLANGER_FEEDBACK", K(0.52), K(0.52), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_DEPTH", K(0.32), K(0.32), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_CENTER", K(0.51), K(0.51), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("LFO_PHASE_SYNC", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_CUTOFF", K(1250.0), K(950.0), EO(2.0), t(0.0, 0.0), t(0.2222, 0.0)),
            ra("FILTER_A_CUTOFF", K(950.0), K(200.0), EO(2.0), t(0.2222, 0.0), t(0.3889, 0.0)),
            ra("FILTER_A_CUTOFF", K(200.0), K(20.0), EO(2.0), t(0.3889, 0.0), t(0.5556, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.3), K(0.3), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_CUTOFF", K(70.0), K(1600.0), EO(2.0), t(0.0, 0.0), t(0.4444, 0.0)),
            ra("FILTER_B_CUTOFF", K(1600.0), K(20000.0), EO(2.0), t(0.4444, 0.0), t(0.8889, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
    ),
    st(
        18, "Hiphop - Looping", 4,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.3162, 1.0, EI(0.5), t(0.0, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("LFO_PHASE_SYNC", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REPEATER_ON", K(0.0), K(1.0), EO(2.0), t(0.5, 0.0), t(0.5, 0.0)),
            ra("REPEATER_RATE", K(2.0), K(2.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REPEATER_MIX", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.525, 0.0), t(0.525, 0.0)),
            ra("FILTER_A_CUTOFF", K(20000.0), K(20.0), EO(2.0), t(0.525, 0.0), t(1.0, 0.0)),
            ra("FILTER_A_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        listOf(
        rins(
            listOf(
            ra("LFO_PHASE_SYNC", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_CUTOFF", K(2000.0), K(20.0), EO(2.0), t(0.0, 0.0), t(0.75, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
    ),
    st(
        19, "Dance - Any Key", 8,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.2239, 1.0, LIN, t(0.0, 0.0), t(0.5, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.2813, 0.0), t(0.2813, 0.0)),
            ra("FILTER_A_CUTOFF", K(20.0), K(1031.0), EO(2.0), t(0.25, 0.0), t(0.625, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.2656, 0.0), t(0.2656, 0.0)),
            ra("FILTER_B_CUTOFF", K(20000.0), K(2375.0), EO(2.0), t(0.2656, 0.0), t(0.375, 0.0)),
            ra("FILTER_B_CUTOFF", K(2375.0), K(20.0), LIN, t(0.375, 0.0), t(0.875, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REPEATER_ON", K(0.0), K(1.0), EO(2.0), t(0.25, 0.0), t(0.25, 0.0)),
            ra("REPEATER_RATE", K(2.0), K(2.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REPEATER_MIX", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_ON", K(0.0), K(1.0), EO(2.0), t(0.5, 0.0), t(0.5, 0.0)),
            ra("REVERB_TIME", K(18.0), K(18.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_SEND", K(0.0), K(1.0), EO(2.0), t(0.5, 0.0), t(0.75, 0.0)),
            ra("REVERB_DRY", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_WET", K(0.815), K(0.815), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("DELAY_ON", K(0.0), K(1.0), EO(2.0), t(0.375, 0.0), t(0.375, 0.0)),
            ra("DELAY_RATE", K(7.0), K(7.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("DELAY_FEEDBACK", K(0.5), K(0.5), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("DELAY_LEVEL", K(0.0), K(0.5), EO(2.0), t(0.625, 0.0), t(0.875, 0.0)),
            ra("GATER_ON", K(0.0), K(1.0), EO(2.0), t(0.375, 0.0), t(0.375, 0.0)),
            ra("GATER_RATE", K(7.0), K(7.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("GATER_DEPTH", K(0.0), K(1.0), EO(2.0), t(0.25, 0.0), t(1.0, 0.0)),
            ra("GATER_PW", K(0.5), K(0.5), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("GATER_NOISE_LEVEL", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("GATER_NOISE_CUTOFF", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_ON", K(0.0), K(1.0), EO(2.0), t(0.5, 0.0), t(0.5, 0.0)),
            ra("FLANGER_RATE", K(2.0), K(2.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_MIX", K(0.0), K(0.63), EO(2.0), t(0.5, 0.0), t(1.0, 0.0)),
            ra("FLANGER_FEEDBACK", K(0.5), K(0.5), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_DEPTH", K(0.3), K(0.3), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FLANGER_CENTER", K(0.5), K(0.5), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("LFO_PHASE_SYNC", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_CUTOFF", K(1730.0), K(20.0), EO(2.0), t(0.0, 0.0), t(0.5, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_CUTOFF", K(20.0), K(20000.0), EI(4.0), t(0.0, 0.0), t(0.5, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
    ),
    st(
        20, "Pop - Reverb", 4,
        out =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 1.0, 2.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 1.0, 0.4217, LIN, t(0.375, 0.0), t(0.75, 0.0)),
            au(OctaveParam.OUT_GAIN, 0.4217, 0.0, LIN, t(0.75, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.TS_RATE, 2.0, 1.0, LIN, t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(2.0), t(0.25, 0.0), t(0.75, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(0.0), K(1.0), EO(2.0), t(0.25, 0.0), t(0.25, 0.0)),
            ra("FILTER_A_CUTOFF", K(20000.0), K(20.0), EO(4.0), t(0.25, 0.0), t(0.75, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.2813, 0.0), t(0.2813, 0.0)),
            ra("FILTER_B_CUTOFF", K(20.0), K(600.0), LIN, t(0.2813, 0.0), t(0.5, 0.0)),
            ra("FILTER_B_CUTOFF", K(600.0), K(927.0), LIN, t(0.5, 0.0), t(0.75, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_ON", K(0.0), K(1.0), EO(2.0), t(0.3125, 0.0), t(0.3125, 0.0)),
            ra("REVERB_TIME", K(6.0), K(6.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_SEND", K(0.0), K(1.0), LIN, t(0.3125, 0.0), t(0.525, 0.0)),
            ra("REVERB_DRY", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("REVERB_WET", K(0.8), K(0.8), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("LFO_PHASE_SYNC", K(0.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        listOf(
        rins(
            listOf(
            ra("BEATS_PER_MINUTE", Y(1), Y(1), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_ON", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_CUTOFF", K(3300.0), K(20.0), EO(2.0), t(0.25, 0.0), t(0.75, 0.0)),
            ra("FILTER_A_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_A_TYPE", K(1.0), K(1.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_ON", K(0.0), K(1.0), EO(2.0), t(0.25, 0.0), t(0.25, 0.0)),
            ra("FILTER_B_CUTOFF", K(20.0), K(20000.0), EI(4.0), t(0.25, 0.0), t(0.75, 0.0)),
            ra("FILTER_B_RESONANCE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ra("FILTER_B_TYPE", K(0.0), K(0.0), EO(2.0), t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
    ),
    st(
        33, "overlap + Reverb", null,
        out =
        emptyList(),
        incoming =
        emptyList(),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("FX_REVERB_HF_DECAY", K(0.001), K(6.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_LF_DECAY", K(0.001), K(5.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_MIN_DELAY", K(0.008), K(0.9), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_DRY_WET", K(0.0), K(100.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("SEND_MIXER_GAIN", K(0.0), K(0.75), LIN, t(0.0, 0.0), t(0.0, 2.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("FX_MIXER_WET", K(0.0), K(1.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        emptyList(),
    ),
    st(
        44, "Ease-in Ring-out + Reverb", null,
        out =
        emptyList(),
        incoming =
        listOf(
        ins(
            listOf(
            au(OctaveParam.OUT_GAIN, 0.0, 1.0, EO(0.5), t(0.0, 0.0), t(1.0, 0.0)),
            ),
            t(0.0, 0.0), t(0.0, 2.0),
        ),
        ),
        rackOut =
        listOf(
        rins(
            listOf(
            ra("FX_REVERB_HF_DECAY", K(0.001), K(6.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_LF_DECAY", K(0.001), K(5.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_MIN_DELAY", K(0.008), K(0.9), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ra("FX_REVERB_DRY_WET", K(0.0), K(100.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("SEND_MIXER_GAIN", K(0.0), K(0.75), LIN, t(0.0, 0.0), t(0.0, 2.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        rins(
            listOf(
            ra("FX_MIXER_WET", K(0.0), K(1.0), LIN, t(0.0, 0.0), t(0.0, 0.0)),
            ),
            t(0.0, 0.0), t(1.0, 0.0),
        ),
        ),
        rackIn =
        emptyList(),
    ),
).associateBy { it.id }

private fun t(relative: Double, offset: Double) = OctaveTime(relative, offset)

private fun au(
    param: OctaveParam,
    from: Double,
    to: Double,
    curve: OctaveCurve,
    start: OctaveTime,
    end: OctaveTime,
) = OctaveAutomation(param, from, to, curve, start, end)

private fun ins(
    automations: List<OctaveAutomation>,
    start: OctaveTime,
    end: OctaveTime,
) = OctaveInstruction(automations, start, end)

private fun ra(
    param: String,
    from: OctaveCurve,
    to: OctaveCurve,
    curve: OctaveCurve,
    start: OctaveTime,
    end: OctaveTime,
) = OctaveRackAutomation(param, from, to, curve, start, end)

private fun rins(
    automations: List<OctaveRackAutomation>,
    start: OctaveTime,
    end: OctaveTime,
) = OctaveRackInstruction(automations, start, end)

private fun st(
    id: Int,
    name: String,
    bars: Int?,
    out: List<OctaveInstruction>,
    incoming: List<OctaveInstruction>,
    rackOut: List<OctaveRackInstruction>,
    rackIn: List<OctaveRackInstruction>,
) = OctaveStyleData(id, name, bars, out, incoming, rackOut, rackIn)

private fun EI(power: Double) = OctaveCurve.EaseIn(power)
private fun EO(power: Double) = OctaveCurve.EaseOut(power)
private fun Y(index: Int) = OctaveCurve.Y(index)
private fun K(value: Double) = OctaveCurve.Const(value)
