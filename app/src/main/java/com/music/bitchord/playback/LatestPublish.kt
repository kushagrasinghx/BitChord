package com.music.bitchord.playback

/**
 * Orders the widget and watch publishes so the newest one wins.
 *
 * [later] defers a publish (through [post]) until the current player callbacks
 * have all run, so it reads a session player that has caught up. [now] marks a
 * publish made straight away, and any deferred one still waiting is dropped:
 * what was published since is newer, and teardown's must not be overwritten.
 */
internal class LatestPublish(private val post: (Runnable) -> Unit) {
    private var seq = 0

    fun now() {
        seq++
    }

    fun later(publish: () -> Unit) {
        val asked = ++seq
        post { if (asked == seq) publish() }
    }
}
