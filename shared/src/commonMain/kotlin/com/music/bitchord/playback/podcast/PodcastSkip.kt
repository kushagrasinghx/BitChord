package com.music.bitchord.playback.podcast

/** Back far enough to hear a missed sentence again. */
const val SKIP_BACK_MS = 15_000L

/** Forward far enough to clear an ad read in a tap or two. */
const val SKIP_FORWARD_MS = 30_000L

/** How close to the end a forward skip may land: the episode still ends by itself. */
private const val END_GUARD_MS = 1_000L

/**
 * Where a skip of [deltaMs] from [positionMs] lands in an episode [durationMs]
 * long: never before 0, and never into the last second, so the player's own end
 * handling (played, autoplay) runs instead of the skip jumping to the next track.
 * A duration of 0 or less is unknown and clamps at 0 only. The web player ports
 * this line for line; both run `shared/src/jvmTest/resources/podcast-skip.json`.
 */
fun skipTargetMs(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
    val target = (positionMs + deltaMs).coerceAtLeast(0)
    if (durationMs <= 0 || deltaMs <= 0) return target
    // Already inside the guard: stay put rather than step backwards.
    return target.coerceAtMost(maxOf(positionMs, durationMs - END_GUARD_MS))
}
