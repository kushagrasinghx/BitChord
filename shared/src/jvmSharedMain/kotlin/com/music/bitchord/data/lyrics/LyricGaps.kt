package com.music.bitchord.data.lyrics

/** Shorter instrumental breaks aren't worth interrupting the line for. */
internal const val MIN_GAP_MS = 4_000L

/**
 * Marks the instrumental stretches with blank lines, the way an LRC file
 * marks them with a bare timestamp.
 *
 * A break is only drawn where the line before it says when its singing
 * stopped — see [LyricLine.hasKnownEnd]. Given that, the note appears the
 * moment the vocal ends rather than several seconds later once the next line
 * was due, which is the whole advantage over [LrcLib.parseLrc]'s stamp-to-stamp
 * guess. Without it there is nothing to measure silence against: the distance
 * to the next stamp is the line's own slot, and treating that as a break puts a
 * note after every single line of a line-synced source.
 */
internal fun List<LyricLine>.withInstrumentalGaps(): List<LyricLine> {
    if (isEmpty()) return this
    val out = ArrayList<LyricLine>(size + 4)
    // Nothing stands for the intro, so give the run-up its own break.
    if (first().timeMs >= MIN_GAP_MS) out += LyricLine(0L, "")
    forEachIndexed { index, line ->
        out += line
        val next = getOrNull(index + 1) ?: return@forEachIndexed
        if (!line.hasKnownEnd) return@forEachIndexed
        val silence = next.timeMs - line.endMs
        // A marker sharing its line's stamp could never be reached: the cursor
        // takes the last line whose stamp has passed, so the note would sit on
        // top of the line it belongs to and the words would never light up.
        if (silence >= MIN_GAP_MS && line.endMs > line.timeMs) out += LyricLine(line.endMs, "")
    }
    return out
}

/** The music notes a source writes in place of words over an instrumental stretch. */
private val INSTRUMENTAL_MARKS = setOf(0x266A, 0x266B, 0x266C, 0x2669, 0x1F3B5, 0x1F3B6)

/**
 * True for a line that is only music notes, like YouTube Music's "♪": the
 * source's own way of saying "no singing here". Read as a break, it gets the
 * dots and the instrumental one-liner instead of a lone note sung as a word.
 */
internal fun isInstrumentalMark(text: String): Boolean {
    var any = false
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        when {
            cp in INSTRUMENTAL_MARKS -> any = true
            // The emoji forms can carry a variation selector.
            !Character.isWhitespace(cp) && cp != 0xFE0F && cp != 0xFE0E -> return false
        }
        i += Character.charCount(cp)
    }
    return any
}

/** Drops a break that follows another one, which would only repeat it. */
internal fun List<LyricLine>.withoutDoubledGaps(): List<LyricLine> =
    filterIndexed { index, line -> !line.isGap || getOrNull(index - 1)?.isGap != true }
