package com.music.azmusic.ui.player

/** Null means no GPU readback; invalid intervals must never become busy loops. */
fun videoBackdropCaptureInterval(
    requestedMs: Long?,
    foreground: Boolean,
    rendered: Boolean,
    playing: Boolean,
    pausedForTransition: Boolean = false,
): Long? = requestedMs?.takeIf {
    it > 0 && foreground && rendered && playing && !pausedForTransition
}?.coerceAtLeast(250L)
