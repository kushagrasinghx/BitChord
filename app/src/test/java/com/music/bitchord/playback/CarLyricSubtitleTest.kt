package com.music.bitchord.playback

import com.music.bitchord.data.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The rule behind the car's Lyrics button: which of the artist and the line
 * being sung the media session carries. See [sessionSubtitle].
 */
class CarLyricSubtitleTest {

    private val artist = "Phoebe Bridgers"
    private val lines = listOf(
        LyricLine(timeMs = 0L, text = "The doctor put her hands over my liver"),
        LyricLine(timeMs = 4_000L, text = ""),
        LyricLine(timeMs = 8_000L, text = "She told me my resentment's getting smaller"),
    )

    private fun subtitle(
        positionMs: Long = 0L,
        lines: List<LyricLine>? = this.lines,
        syncedLyrics: Boolean = true,
        inCar: Boolean = false,
        carLyrics: Boolean = false,
        withNextLine: Boolean = false,
    ) = sessionSubtitle(
        artist = artist,
        lines = lines,
        positionMs = positionMs,
        syncedLyrics = syncedLyrics,
        inCar = inCar,
        carLyrics = carLyrics,
        withNextLine = withNextLine,
    )

    @Test
    fun `off the car the line is published as it always was`() {
        assertEquals("\u266a ${lines[0].text}", subtitle(positionMs = 1_000L))
        assertEquals("\u266a ${lines[2].text}", subtitle(positionMs = 9_000L))
    }

    @Test
    fun `a connected car shows the artist until the listener asks for lyrics`() {
        assertEquals(artist, subtitle(positionMs = 1_000L, inCar = true))
        assertEquals(
            "\u266a ${lines[0].text}",
            subtitle(positionMs = 1_000L, inCar = true, carLyrics = true),
        )
    }

    @Test
    fun `the car's switch does not change what the phone alone shows`() {
        assertEquals("\u266a ${lines[0].text}", subtitle(positionMs = 1_000L, carLyrics = true))
    }

    @Test
    fun `an instrumental gap falls back to the artist`() {
        assertEquals(artist, subtitle(positionMs = 5_000L, inCar = true, carLyrics = true))
    }

    @Test
    fun `before the first line there is nothing to show yet`() {
        val late = listOf(LyricLine(timeMs = 3_000L, text = "Garden Song"))
        assertEquals(artist, subtitle(positionMs = 100L, lines = late, inCar = true, carLyrics = true))
    }

    @Test
    fun `no lyrics, or the lookup switched off, leaves the artist`() {
        assertEquals(artist, subtitle(positionMs = 1_000L, lines = null, inCar = true, carLyrics = true))
        assertEquals(artist, subtitle(positionMs = 1_000L, lines = emptyList(), inCar = true, carLyrics = true))
        assertEquals(
            artist,
            subtitle(positionMs = 1_000L, syncedLyrics = false, inCar = true, carLyrics = true),
        )
    }

    @Test
    fun `a car is offered the line coming up under the one being sung`() {
        assertEquals(
            "\u266a ${lines[0].text}\n${lines[2].text}",
            subtitle(positionMs = 1_000L, inCar = true, carLyrics = true, withNextLine = true),
        )
    }

    @Test
    fun `the last line has nothing under it, and the phone is never given a second line`() {
        assertEquals(
            "\u266a ${lines[2].text}",
            subtitle(positionMs = 9_000L, inCar = true, carLyrics = true, withNextLine = true),
        )
        assertEquals("\u266a ${lines[0].text}", subtitle(positionMs = 1_000L))
    }

    @Test
    fun `a romanized copy is published verbatim, so the car reads Latin letters`() {
        val romanized = listOf(LyricLine(timeMs = 0L, text = "Yoake no michi wo aruku"))
        assertEquals(
            "\u266a Yoake no michi wo aruku",
            subtitle(positionMs = 500L, lines = romanized, inCar = true, carLyrics = true),
        )
    }
}
