package com.music.bitchord.data.lyrics

/**
 * Pulls the answering vocal out of a line and hangs it underneath, as
 * [LyricLine.background].
 *
 * Only Apple's TTML says outright which spans are the backing voice
 * (`ttm:role="x-bg"`, read in [TtmlLyrics]). Every other provider — LyricsPlus,
 * SimpMusic's rich sync, LRCLIB — writes it into the line as a bracket:
 *
 * ```
 * I'm foolishly patient (Foolishly patient)
 * ```
 *
 * Which is a bracket doing the job of a second line, and it showed. The words
 * inside it are sung *over* the line that follows, so the cursor moved on with
 * the bracket half-swept and the strip cut it off mid-phrase. Split out, the
 * bracket keeps its own timings and draws below the lead instead of being
 * dragged through it.
 *
 * The parentheses are kept on the text rather than stripped. They are what the
 * provider published, they are what [toLrc] has to write back out for the
 * downloaded file to stay readable in other players, and a smaller line under
 * the lead already says "this is the answer" without the punctuation being
 * taken away.
 */
fun List<LyricLine>.withBackgroundVocals(): List<LyricLine> =
    map { it.splitTrailingBracket() }

private fun LyricLine.splitTrailingBracket(): LyricLine {
    // A source that marked its own backing vocal has already said everything
    // guessing from punctuation could, and better.
    if (background != null || isGap) return this

    val open = bracketStart(text) ?: return this
    val lead = text.substring(0, open).trimEnd()
    val backing = text.substring(open).trim()
    if (lead.isEmpty() || !backing.any { it.isLetterOrDigit() }) return this

    if (words.isEmpty()) {
        // Line-synced: there is no timing to divide, so the two halves share
        // the line's stamp and simply stack. Both keep the stated end — it is
        // the line's end, and the line is both of them.
        return copy(
            text = lead,
            background = LyricLine(timeMs, backing, sungUntilMs = sungUntilMs),
        )
    }

    // [text] is the words joined by single spaces in every word-synced parser
    // here, so the bracket's character offset is a word boundary — unless the
    // bracket opens mid-word ("wait(ing)"), in which case it isn't one and
    // there is nothing to hand the backing line for timing. Leave those be.
    val split = words.indexOfFirstStartingAt(open) ?: return this
    if (split <= 0) return this

    val backingWords = words.drop(split)
    return copy(
        text = lead,
        words = words.take(split),
        background = LyricLine(
            timeMs = backingWords.first().startMs,
            text = backing,
            words = backingWords,
        ),
    )
}

/**
 * One row of an LRC file, with the `[bg:…]` rows written under it.
 *
 * BetterLyrics, and the files written from its TTML, give the backing vocal a
 * row of its own under the line it answers, timed word by word:
 *
 * ```
 * [00:18.20]<00:18.20>Praise <00:18.90>...
 * [bg:<00:19.29><00:19.29>(Let <00:19.584><00:19.584>eve<00:19.822>...]
 * ```
 *
 * It has no line stamp of its own, so a parser looking for `[mm:ss.xx]` passed
 * straight over it and the backing vocal was lost. It is the LRC form of what
 * TTML marks `x-bg`, so it becomes [LyricLine.background] here too.
 */
internal class LrcRow(val line: String) {
    /** The bodies of the `[bg:…]` rows under this one, in file order. */
    val backgrounds = ArrayList<String>()
}

/**
 * [lrc]'s rows, each `[bg:…]` row hung on the last row before it that
 * [isLead] accepts. A `[bg:…]` row before any such row has nothing to answer
 * and is dropped.
 */
internal fun lrcRows(lrc: String, isLead: (String) -> Boolean): List<LrcRow> {
    val rows = ArrayList<LrcRow>()
    var lead: LrcRow? = null
    for (line in lrc.lineSequence()) {
        val body = BACKGROUND_TAG.matchEntire(line)?.groupValues?.get(1)
        if (body != null) {
            lead?.backgrounds?.add(body)
            continue
        }
        val row = LrcRow(line)
        rows += row
        if (isLead(line)) lead = row
    }
    return rows
}

/**
 * This line with each of [bodies], the `[bg:…]` rows written under it, as its
 * [LyricLine.background]. Two of them under one line become one backing line,
 * since a line has only one.
 */
internal fun LyricLine.withBackgroundRows(bodies: List<String>): LyricLine =
    bodies.fold(this) { line, body ->
        val backing = LrcLib.backgroundLine(body, line.timeMs) ?: return@fold line
        val merged = line.background?.let { earlier ->
            LyricLine(
                timeMs = minOf(earlier.timeMs, backing.timeMs),
                text = earlier.text + " " + backing.text,
                // Words only where both halves have them, or the words would
                // stop matching the text they are swept across.
                words = if (earlier.isWordSynced && backing.isWordSynced) earlier.words + backing.words else emptyList(),
            )
        } ?: backing
        line.copy(background = merged)
    }

private val BACKGROUND_TAG = Regex("""^\s*\[bg:(.*)]\s*$""", RegexOption.IGNORE_CASE)

/**
 * Index of the word starting at character [offset] in the joined text, or null
 * if no word starts there.
 */
private fun List<LyricWord>.indexOfFirstStartingAt(offset: Int): Int? {
    var at = 0
    forEachIndexed { index, word ->
        if (at == offset) return index
        if (at > offset) return null
        // The space that joins this word to the next one.
        at += word.text.length + 1
    }
    return null
}

/**
 * Where the bracket that closes the line opens, or null if the line does not
 * end in one.
 *
 * Walked back from the end counting depth, so a nested bracket doesn't split
 * the line at the inner pair. A line that is *entirely* bracketed is already
 * its own backing line and has no lead to hang under, so it is left alone.
 */
private fun bracketStart(text: String): Int? {
    if (!text.endsWith(')')) return null
    var depth = 0
    for (index in text.indices.reversed()) {
        when (text[index]) {
            ')' -> depth++
            '(' -> {
                depth--
                if (depth == 0) return index.takeIf { it > 0 }
            }
        }
    }
    return null
}
