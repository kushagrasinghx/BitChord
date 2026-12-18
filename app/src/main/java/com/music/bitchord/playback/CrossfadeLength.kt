package com.music.bitchord.playback

/** Manual crossfade length, in whole seconds: 0 is off, up to [MAX_SECONDS]. */
object CrossfadeLength {
    const val MAX_SECONDS = 12

    /** [seconds] moved by [deltaSeconds], kept between off and [MAX_SECONDS]. */
    fun step(seconds: Int, deltaSeconds: Int): Int =
        (seconds + deltaSeconds).coerceIn(0, MAX_SECONDS)
}
