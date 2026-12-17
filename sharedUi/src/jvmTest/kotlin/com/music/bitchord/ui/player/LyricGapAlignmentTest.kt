package com.music.bitchord.ui.player

import com.music.bitchord.data.lyrics.LyricAlignment
import com.music.bitchord.data.lyrics.LyricLine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricGapAlignmentTest {
    @Test fun gapAlignsWithTheNextDuetVoice() {
        val lines = listOf(
            LyricLine(1_000, "left"),
            LyricLine(2_000, ""),
            LyricLine(3_000, "right", alignment = LyricAlignment.End),
        )

        assertTrue(instrumentalGapAlignsEnd(lines, index = 1, duet = true))
    }

    @Test fun nextVoiceTakesPrecedenceOverThePreviousVoice() {
        val lines = listOf(
            LyricLine(1_000, "right", alignment = LyricAlignment.End),
            LyricLine(2_000, ""),
            LyricLine(3_000, "left"),
        )

        assertFalse(instrumentalGapAlignsEnd(lines, index = 1, duet = true))
    }

    @Test fun trailingGapKeepsThePreviousVoiceSide() {
        val lines = listOf(
            LyricLine(1_000, "right", alignment = LyricAlignment.End),
            LyricLine(2_000, ""),
        )

        assertTrue(instrumentalGapAlignsEnd(lines, index = 1, duet = true))
    }

    @Test fun singleVoiceGapStaysOnTheStartSide() {
        val lines = listOf(
            LyricLine(1_000, "line"),
            LyricLine(2_000, ""),
            LyricLine(3_000, "right", alignment = LyricAlignment.End),
        )

        assertFalse(instrumentalGapAlignsEnd(lines, index = 1, duet = false))
    }
}
