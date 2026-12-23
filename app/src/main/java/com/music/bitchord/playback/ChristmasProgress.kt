package com.music.bitchord.playback

import android.content.Context
import androidx.media3.common.MediaItem
import com.music.bitchord.data.model.QueueTier

/**
 * Home's Santa cap: which playlists it plays, and how far through each of the
 * in-order ones the listener has got.
 *
 * Progress is the last of the playlist's own tracks to become current, kept on
 * disk so it outlives the app. It is booked by the playback service, not the
 * screen, so tracks the queue moves on to while the app is closed count too.
 * Only the playlist's own rows count: autoplay picks after it and songs the
 * listener queued carry its source id as well, and are not where it got to.
 */
object ChristmasProgress {

    /** A playlist the cap may play, and whether it is shuffled or played in order. */
    data class Playlist(val browseId: String, val shuffle: Boolean)

    /** In the order tried: the first that loads is played. */
    val PLAYLISTS = listOf(
        Playlist("VLPLyORnIW1xT6zGkZuHOleCkyUdTIlSQkS9", shuffle = false),
        // YouTube Music's own Christmas playlist stands in, shuffled.
        Playlist("VLRDCLAK5uy_kOeihDkxwRjMxrIyvzrY3K-iUiWeaxZhY", shuffle = true),
    )

    /**
     * The most tracks the cap puts in the player all at once, rather than the
     * usual window, so the whole queue can be scrolled to and picked from.
     * Every queue edit re-sends what is in the player to the media
     * controllers, which is why longer lists keep the window.
     */
    const val FULL_QUEUE_MAX = 100

    private val ordered = PLAYLISTS.filterNot { it.shuffle }.map { it.browseId }.toSet()

    private const val PREFS = "christmas_progress"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Books [item] as where its in-order playlist has got to, if it is one of that playlist's own tracks. */
    fun onTrackBecameCurrent(context: Context, item: MediaItem?) {
        item ?: return
        if (item.queueTier != QueueTier.CONTEXT) return
        val song = item.toSong()
        val playlist = song.playbackSourceId?.takeIf { it in ordered } ?: return
        if (song.videoId.isBlank()) return
        prefs(context).edit().putString(playlist, song.videoId).apply()
    }

    /** The video id of the last of [browseId]'s tracks played, or null if none has been. */
    fun lastPlayed(context: Context, browseId: String): String? =
        prefs(context).getString(browseId, null)
}
