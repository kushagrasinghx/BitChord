package com.music.azmusic.ui.player

/** Only bracketed ChordPro symbols are transposed; lyric words are never altered. */
internal fun transposeChordPro(text: String, semitones: Int): String {
    val symbol = Regex("^([A-G](?:#|b)?)([^/]*)(?:/([A-G](?:#|b)?))?$")
    val sharp = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val flat = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    fun note(value: String): String {
        val index = when (value) {
            "Cb" -> 11; "B#" -> 0; "E#" -> 5; "Fb" -> 4
            else -> sharp.indexOf(value).takeIf { it >= 0 } ?: flat.indexOf(value)
        }
        if (index < 0) return value
        val names = if ('b' in value) flat else sharp
        return names[((index + semitones) % 12 + 12) % 12]
    }
    return Regex("\\[([^]\\n]+)]").replace(text) { bracket ->
        val match = symbol.matchEntire(bracket.groupValues[1]) ?: return@replace bracket.value
        val suffix = match.groupValues[2]
        // Section labels such as [Bridge] are not musical symbols.
        if (!Regex("(?:m|maj|min|dim|aug|sus|add|M|no|[0-9#+()°ø-])*").matches(suffix)) return@replace bracket.value
        val bass = match.groupValues[3]
        "[${note(match.groupValues[1])}$suffix${if (bass.isNotEmpty()) "/${note(bass)}" else ""}]"
    }
}

internal data class ChordReadingLine(val text: String, val isChord: Boolean)

private val chordAnchor = Regex("\\[([A-G](?:#|b)?(?:m|maj|min|dim|aug|sus|add|M|no|[0-9#+()°ø-])*(?:/[A-G](?:#|b)?)?)\\]")

/** Keep both rows aligned when a long chord would collide with the next anchor. */
internal fun chordProReadingLines(text: String): List<ChordReadingLine> = text.lines().flatMap { raw ->
    val line = raw.replace("\t", "    ")
    val lyrics = StringBuilder()
    val chords = StringBuilder()
    var end = 0
    chordAnchor.findAll(line).forEach { match ->
        lyrics.append(line.substring(end, match.range.first))
        if (chords.isNotEmpty()) {
            while (lyrics.length <= chords.length) lyrics.append(' ')
        }
        while (chords.length < lyrics.length) chords.append(' ')
        chords.append(match.groupValues[1])
        end = match.range.last + 1
    }
    lyrics.append(line.substring(end))
    if (chords.isEmpty()) listOf(ChordReadingLine(line, false))
    else buildList {
        add(ChordReadingLine(chords.toString().trimEnd(), true))
        if (lyrics.isNotBlank()) add(ChordReadingLine(lyrics.toString(), false))
    }
}

/** ChordPro anchors are printed above their lyric column, never inside its text. */
internal fun chordProAboveLyrics(text: String): String =
    chordProReadingLines(text).joinToString("\n") { it.text }
