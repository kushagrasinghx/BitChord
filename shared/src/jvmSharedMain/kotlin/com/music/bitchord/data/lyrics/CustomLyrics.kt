package com.music.bitchord.data.lyrics

enum class CustomLyricsFormat {
    WORD_SYNCED,
    LINE_SYNCED,
    PLAIN,
}

data class ParsedCustomLyrics(
    val lines: List<LyricLine>,
    val format: CustomLyricsFormat,
) {
    val lineCount: Int get() = lines.count { !it.isGap }
}

/**
 * Parses user-supplied lyrics in Enhanced LRC, standard LRC, or plain text
 * using the existing parsers in this package.
 */
object CustomLyrics {

    const val MAX_BYTES = 512 * 1024

    private val LRC_ID_TAG = Regex("""\[[A-Za-z#]+:[^\]]*]""")

    fun parse(raw: String): List<LyricLine>? = parseWithFormat(raw)?.lines

    fun parseWithFormat(raw: String): ParsedCustomLyrics? {
        val cleaned = raw.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val enhanced = EnhancedLrc.parse(cleaned)
        if (enhanced.any { it.text.isNotBlank() }) {
            return ParsedCustomLyrics(
                lines = enhanced.withBackgroundVocals(),
                format = CustomLyricsFormat.WORD_SYNCED,
            )
        }

        val synced = LrcLib.parseLrc(cleaned)
        if (synced.any { it.text.isNotBlank() }) {
            val format = if (synced.any { it.isWordSynced }) {
                CustomLyricsFormat.WORD_SYNCED
            } else {
                CustomLyricsFormat.LINE_SYNCED
            }
            return ParsedCustomLyrics(
                lines = synced.withBackgroundVocals(),
                format = format,
            )
        }

        val plain = cleaned.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !LRC_ID_TAG.matches(it) }
            .map { LyricLine(0L, it) }
            .toList()
        if (plain.isEmpty()) return null

        return ParsedCustomLyrics(
            lines = plain.withBackgroundVocals(),
            format = CustomLyricsFormat.PLAIN,
        )
    }

    /**
     * Formats parsed lyrics back into editable text, keeping Enhanced LRC word
     * timestamps when present, standard LRC timestamps for line-synced lyrics,
     * or plain lines otherwise.
     */
    fun formatForEditing(lines: List<LyricLine>): String {
        val editable = lines.dropWhile { it.isGap && it.timeMs == 0L }
        if (editable.isEmpty()) return ""
        return editable.toEnhancedLrc().ifEmpty { editable.toLrc() }
    }

    /** Returns true only when the user actually changed the pre-filled text. */
    fun hasMeaningfulEdit(initialText: String, draftText: String): Boolean {
        fun normalize(value: String) = value.replace("\r\n", "\n").trim()
        return normalize(initialText) != normalize(draftText)
    }
}
