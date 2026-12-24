package com.music.bitchord.playback.voice

import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchResult

/**
 * What a `MEDIA_PLAY_FROM_SEARCH` request — from Gemini, Google Assistant, a
 * headset, Android Auto, or a legacy `MediaBrowser` — is actually asking to be
 * played.
 *
 * The platform hands the same action two different shapes, and neither alone
 * names a track reliably:
 *
 *  - `SearchManager.QUERY` is the words that were spoken: "play Blinding
 *    Lights by The Weeknd".
 *  - The `MediaStore.EXTRA_MEDIA_*` extras split that sentence into the
 *    structured request the assistant understood: a focus (song, artist,
 *    album, playlist) and the title/artist/album/playlist names.
 *
 * Composing a catalogue query from the structured parts is what stops an
 * album request from resolving to whichever track happens to mention the album
 * name, and it is the only hint available when the query string itself is
 * empty (some head units send only the extras).
 *
 * Live in `commonMain` on purpose: it is plain data and string handling, so
 * Android code and shared tests use the same parser.
 */
data class VoiceSearchRequest(
    /** The raw utterance, trimmed. May be empty when only extras were sent. */
    val query: String = "",
    val focus: Focus = Focus.ANY,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val playlist: String? = null,
) {
    /** What the assistant said the user wanted played. */
    enum class Focus { ANY, SONG, ARTIST, ALBUM, PLAYLIST }

    /**
     * The words to send to the catalogue.
     *
     * A song keeps its credited artist so two recordings of one title do not
     * tie; an album and a playlist keep their own name; an artist keeps the
     * name alone. Every branch falls back to the raw query, because a focus
     * with no matching extra still says something useful about how to read it.
     */
    val searchQuery: String
        get() = when (focus) {
            Focus.SONG -> join(title ?: query, artist)
            Focus.ARTIST -> artist ?: query
            Focus.ALBUM -> join(album ?: query, artist)
            Focus.PLAYLIST -> playlist ?: query
            Focus.ANY -> query
        }.trim()

    /** Nothing was said, so there is nothing to search for. */
    val isEmpty: Boolean get() = searchQuery.isEmpty()

    /**
     * The collection page a structured request points at, when the search
     * returned one: the first result of the requested kind, with a browse-id
     * shape as a second opinion for results the parser typed loosely.
     *
     * Null for a song or an unstructured query — those play a track, not a
     * page — and null when the search had no matching collection, so the
     * caller can fall back to playing the best track instead of failing.
     */
    fun pickBrowse(rows: List<SearchResult>): BrowseItem? {
        val browses = rows.mapNotNull { (it as? SearchResult.Browse)?.item }
        if (browses.isEmpty()) return null
        fun typed(type: BrowseType) = browses.firstOrNull { it.type == type }
        return when (focus) {
            Focus.ALBUM -> typed(BrowseType.ALBUM) ?: browses.firstOrNull { it.browseId.startsWith("MPRE") }
            Focus.ARTIST -> typed(BrowseType.ARTIST) ?: browses.firstOrNull { it.browseId.startsWith("UC") }
            Focus.PLAYLIST -> typed(BrowseType.PLAYLIST) ?: browses.firstOrNull {
                it.browseId.startsWith("VL") || it.browseId.startsWith("PL")
            }
            Focus.SONG, Focus.ANY -> null
        }
    }

    companion object {
        /** `MediaStore.EXTRA_MEDIA_FOCUS`. */
        const val EXTRA_MEDIA_FOCUS = "android.intent.extra.focus"

        /** `MediaStore.EXTRA_MEDIA_TITLE`. */
        const val EXTRA_MEDIA_TITLE = "android.intent.extra.title"

        /** `MediaStore.EXTRA_MEDIA_ARTIST`. */
        const val EXTRA_MEDIA_ARTIST = "android.intent.extra.artist"

        /** `MediaStore.EXTRA_MEDIA_ALBUM`. */
        const val EXTRA_MEDIA_ALBUM = "android.intent.extra.album"

        /** `MediaStore.EXTRA_MEDIA_PLAYLIST`. */
        const val EXTRA_MEDIA_PLAYLIST = "android.intent.extra.playlist"

        /** `SearchManager.QUERY`. */
        const val EXTRA_QUERY = "query"

        /**
         * Reads a request out of the extras a legacy controller sends, with
         * `query` as the fallback utterance.
         *
         * [extras] is a plain map rather than an Android `Bundle` so this stays
         * testable off-device; the callers unwrap theirs into it.
         */
        fun from(extras: Map<String, String?>, query: String? = null): VoiceSearchRequest {
            fun nonBlankExtra(key: String): String? = extras[key]?.trim()?.takeIf { it.isNotEmpty() }
            // Accept the old keys as aliases, but prefer Android's actual keys.
            fun mediaExtra(key: String): String? = nonBlankExtra(key)
                ?: nonBlankExtra("android.intent.extra.media.${key.substringAfterLast('.')}")
            val utterance = (query ?: extras[EXTRA_QUERY]).orEmpty().trim()
            // `vnd.android.cursor.item/audio` — the entry type a song request
            // carries. The rest are matched by their tail, because OEMs ship
            // spellings with and without the `vnd.android.cursor.item/` prefix.
            val rawFocus = mediaExtra(EXTRA_MEDIA_FOCUS)?.lowercase()
            val focus = when {
                rawFocus == null -> Focus.ANY
                rawFocus.endsWith("/artist") || rawFocus == "artist" -> Focus.ARTIST
                rawFocus.endsWith("/album") || rawFocus == "album" -> Focus.ALBUM
                rawFocus.endsWith("/playlist") || rawFocus == "playlist" -> Focus.PLAYLIST
                rawFocus.endsWith("/audio") || rawFocus.endsWith("/song") || rawFocus == "song" -> Focus.SONG
                else -> Focus.ANY
            }
            return VoiceSearchRequest(
                query = utterance,
                focus = focus,
                title = mediaExtra(EXTRA_MEDIA_TITLE),
                artist = mediaExtra(EXTRA_MEDIA_ARTIST),
                album = mediaExtra(EXTRA_MEDIA_ALBUM),
                playlist = mediaExtra(EXTRA_MEDIA_PLAYLIST),
            )
        }

        private fun join(first: String, second: String?): String =
            if (second.isNullOrBlank()) first else "$first $second"
    }
}
