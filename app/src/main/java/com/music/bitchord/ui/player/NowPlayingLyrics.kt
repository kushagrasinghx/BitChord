package com.music.bitchord.ui.player

import com.music.bitchord.data.lyrics.LyricLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whatever lyrics the player is showing for the track playing right now.
 *
 * Screens outside the player that read lyrics — the lockscreen — take these
 * instead of running the provider race a second time: a second race can
 * resolve differently (or fail outright) and show other words than the ones
 * being sung. Null while nothing has settled, which is the lockscreen's cue
 * to look them up itself.
 */
object NowPlayingLyrics {

    data class Snapshot(val videoId: String, val lines: List<LyricLine>)

    private val _current = MutableStateFlow<Snapshot?>(null)
    val current: StateFlow<Snapshot?> = _current.asStateFlow()

    fun publish(videoId: String?, lines: List<LyricLine>?) {
        _current.value =
            if (videoId != null && lines != null) Snapshot(videoId, lines) else null
    }
}
