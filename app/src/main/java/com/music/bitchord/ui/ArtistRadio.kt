package com.music.bitchord.ui

import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.WatchTarget

/**
 * The station an artist page's Radio button starts.
 *
 * The artist header's own Mix target is preferred: that is YouTube Music's
 * radio for them, them and the artists around them, and it is the one the page
 * itself offers. A page that never carried one — a device folder, or a header
 * shape the parser doesn't know — falls back to a song radio seeded from the
 * artist's first track, which builds the same station by hand.
 */
fun DetailPage.artistRadioTarget(): WatchTarget? =
    radio ?: (songs as? UiState.Success)?.data?.firstOrNull()?.let { song ->
        WatchTarget(playlistId = "RDAMVM${song.videoId}", videoId = song.videoId)
    }
