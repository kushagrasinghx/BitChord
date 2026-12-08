package com.music.bitchord.playback

import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song

data class ShelfPlaybackQueue(
    val songs: List<Song>,
    val startIndex: Int,
)

fun ShelfItem.toPlayableSong(): Song? = videoId?.let { id ->
    Song(
        videoId = id,
        title = title,
        artist = InnertubeParser.artistFromSubtitle(subtitle),
        thumbnailUrl = thumbnailUrl,
        isVideo = isVideo,
    )
}

fun HomeShelf.canPlayAll(): Boolean = items.count { it.videoId != null } >= 2

/**
 * Collects playable tracks from a Home shelf in order and resolves the starting index.
 * Non-track items (albums, playlists, artists) in mixed shelves are skipped.
 */
fun HomeShelf.buildPlaybackQueue(tappedItem: ShelfItem? = null): ShelfPlaybackQueue? {
    if (tappedItem != null && tappedItem.videoId == null) return null
    val songs = ArrayList<Song>(items.size)
    var refIndex = -1
    var equalIndex = -1
    var videoIdIndex = -1
    for (item in items) {
        val song = item.toPlayableSong() ?: continue
        val songIndex = songs.size
        songs += song
        if (tappedItem != null) {
            if (refIndex < 0 && item === tappedItem) refIndex = songIndex
            if (equalIndex < 0 && item == tappedItem) equalIndex = songIndex
            if (videoIdIndex < 0 && item.videoId == tappedItem.videoId) videoIdIndex = songIndex
        }
    }
    if (songs.isEmpty()) return null
    val startIndex = when {
        tappedItem == null -> 0
        refIndex >= 0 -> refIndex
        equalIndex >= 0 -> equalIndex
        videoIdIndex >= 0 -> videoIdIndex
        else -> return null
    }
    return ShelfPlaybackQueue(songs = songs, startIndex = startIndex)
}
