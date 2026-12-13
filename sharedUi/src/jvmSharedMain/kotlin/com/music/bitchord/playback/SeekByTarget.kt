package com.music.bitchord.playback

/**
 * Where a relative seek of [deltaMs] from [positionMs] should land, or null when
 * there is nowhere to go.
 *
 * Never leaves the current track: rewinding stops at zero, and skipping forward
 * stops [endGuardMs] short of the end, because a seek to the last millisecond
 * ends the track and starts the next one. A skip forward from inside that guard
 * does nothing rather than moving backwards. A [durationMs] of zero or less
 * means the length isn't known yet, so only the start is clamped.
 */
fun seekByTarget(positionMs: Long, deltaMs: Long, durationMs: Long, endGuardMs: Long): Long? {
    val wanted = (positionMs + deltaMs).coerceAtLeast(0L)
    val target = if (durationMs > 0) {
        wanted.coerceAtMost((durationMs - endGuardMs).coerceAtLeast(0L))
    } else {
        wanted
    }
    val moves = if (deltaMs > 0) target > positionMs else target < positionMs
    return target.takeIf { moves }
}
