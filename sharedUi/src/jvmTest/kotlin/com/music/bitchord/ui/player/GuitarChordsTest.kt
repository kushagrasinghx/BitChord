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
    @Test fun chordAnchorsRenderAboveLyrics() {
        assertEquals("C     Am\nHello world", chordProAboveLyrics("[C]Hello [Am]world"))
    }
    @Test fun sectionsAndPlainLyricsStayUnchanged() {
        assertEquals("[Chorus]\nJust words", chordProAboveLyrics("[Chorus]\nJust words"))
    }
    @Test fun instrumentalAndSlashChordsRemainReadable() {
        assertEquals("G/B Am7", chordProAboveLyrics("[G/B] [Am7]"))
        assertEquals("D     Bm\nHello world", chordProAboveLyrics(transposeChordPro("[C]Hello [Am]world", 2)))
    }
    @Test fun longChordDoesNotDetachNextChordFromItsWord() {
        assertEquals("Cmaj7 G\na     b", chordProAboveLyrics("[Cmaj7]a[G]b"))
        assertEquals("C G Am\nx y z", chordProAboveLyrics("[C]x[G]y[Am]z"))
    }
    @Test fun readingLinesDistinguishChordsFromLyricsAndKeepBlankLines() {
        assertEquals(listOf(
            ChordReadingLine("[Verse]", false),
            ChordReadingLine("C", true),
            ChordReadingLine("Hello", false),
            ChordReadingLine("", false),
        ), chordProReadingLines("[Verse]\n[C]Hello\n"))
    }
    @Test fun tabStopsAreExpandedConsistentlyInBothRows() {
        assertEquals("    C\n    Hello", chordProAboveLyrics("\t[C]Hello"))
    }
}
