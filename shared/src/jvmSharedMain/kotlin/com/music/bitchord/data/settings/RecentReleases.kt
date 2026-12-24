package com.music.bitchord.data.settings

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song

/** The rules for which albums and playlists count as recently played, and in what order. */
object RecentReleases {

    /** Far more than anyone scrolls back through; it only keeps the record from growing forever. */
    const val MAX = 200

    /**
     * The album or playlist [song] is playing as part of, or null when it isn't.
     *
     * Only the release's own rows count: songs queued by hand and autoplay
     * picks carry its id as well, but neither is the release being played.
     * Artist pages and device folders are played from too, and are neither.
     */
    fun releaseOf(song: Song): String? {
        if (song.queueTier != QueueTier.CONTEXT) return null
        if (song.playbackSourceType != PlaybackSourceType.BROWSE) return null
        return song.playbackSourceId?.takeIf { id ->
            id.isNotBlank() && ',' !in id && !id.startsWith("UC") && !id.startsWith("addons:") &&
                // A playlist kept on the device has a card in the library; a folder doesn't.
                (!id.startsWith("local:") || id.startsWith("local:playlist:"))
        }
    }

    /** [recent] with [browseId] at the front. */
    fun played(recent: List<String>, browseId: String): List<String> =
        if (recent.firstOrNull() == browseId) recent else (listOf(browseId) + (recent - browseId)).take(MAX)
}
