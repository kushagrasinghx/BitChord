package com.music.azmusic.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals

class GuitarChordsTest {
    @Test fun transposesRootsExtensionsAndSlashBass() {
        assertEquals("[D]Hello [Bm7]world [A/C#]", transposeChordPro("[C]Hello [Am7]world [G/B]", 2))
    }
    @Test fun preservesLyricsAndSectionHeaders() {
        assertEquals("[Chorus] A beautiful day [Bridge] [H]", transposeChordPro("[Chorus] A beautiful day [Bridge] [H]", 5))
    }
    @Test fun negativeOffsetsWrapAndFlatsStayFlat() {
        assertEquals("[A#] [Abmaj7] [F#]", transposeChordPro("[C] [Bbmaj7] [G#]", -2))
    }
    @Test fun octavePreservesPitch() {
        assertEquals("[C] [Dm] [G7/B]", transposeChordPro("[C] [Dm] [G7/B]", 12))
    }
}
