package com.music.azmusic.data.listentogether

/**
 * The public invite URL for a party, and the only shape that is accepted back.
 *
 * Shared because both applications have to agree on it exactly: a link built on one and opened on
 * the other must resolve to the same code, and a link that is not this shape must be refused on
 * both rather than half-parsed into a join attempt.
 */
object JamInvite {

    const val ORIGIN = "https://azmusic.kushagrasingh.in"
    const val BITCHORD_ORIGIN = "https://bitchord.kushagrasingh.in"

    /** How many characters a party code carries. */
    const val CODE_LENGTH = 6

    /** The normalized party code, for the public invite URL shape only. */
    fun parse(value: String?): String? {
        val text = value?.trim() ?: return null
        val prefix = listOf(ORIGIN, BITCHORD_ORIGIN).map { "$it/invite/" }
            .firstOrNull { text.startsWith(it, ignoreCase = true) } ?: return null
        // Not removePrefix: it is case-sensitive, and the check above is not.
        val code = text.substring(prefix.length).substringBefore('?').substringBefore('#')
        if (code.length != CODE_LENGTH || !code.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }) return null
        return code.uppercase()
    }

    fun url(code: String): String = "$ORIGIN/invite/${code.uppercase()}"
}
