package com.music.azmusic.data.settings

/** Bounds shared by saved settings and sound controls; invalid backup floats must not reach DSP. */
fun safePlaybackMultiplier(value: Float): Float =
    if (!value.isFinite() || value <= 0f) 1f else value.coerceIn(0.5f, 2f)
