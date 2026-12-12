package com.music.azmusic.playback

/** Corrupt/restored floating-point preferences must never reach the DSP as NaN. */
fun safeEqualizerBalance(value: Float): Float = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

fun safeEqualizerGain(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB) else 0f

fun safeEqualizerBands(values: List<Float>): List<Float> =
    List(EqLayout.MANUAL_COUNT) { safeEqualizerGain(values.getOrElse(it) { 0f }) }

/** Preserve frequency positions: a malformed second band must not shift the third. */
fun parseEqualizerBands(stored: String?): List<Float> =
    safeEqualizerBands(stored?.split(',')?.map { it.trim().toFloatOrNull() ?: 0f }.orEmpty())
