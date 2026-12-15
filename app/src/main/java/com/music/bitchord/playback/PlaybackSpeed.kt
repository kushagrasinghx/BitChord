package com.music.bitchord.playback

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The playback speed control's range and notches: half to double speed in
 * steps of 0.05. Worked in whole hundredths so a run of presses lands exactly
 * on 1x again rather than on 0.99999994x, which would read as "not normal"
 * and keep loop mixes refused for no reason.
 */
object PlaybackSpeed {
    const val MIN = 0.5f
    const val MAX = 2.0f
    const val NORMAL = 1.0f

    private const val STEP_HUNDREDTHS = 5
    private const val MIN_HUNDREDTHS = 50
    private const val MAX_HUNDREDTHS = 200

    private fun toHundredths(speed: Float): Int {
        if (speed.isNaN()) return 100
        val raw = (speed * 100).roundToInt()
        val snapped = ((raw.toFloat() / STEP_HUNDREDTHS).roundToInt()) * STEP_HUNDREDTHS
        return snapped.coerceIn(MIN_HUNDREDTHS, MAX_HUNDREDTHS)
    }

    private fun fromHundredths(hundredths: Int): Float = hundredths / 100f

    /** [speed] on the range and on a notch; anything unreadable is normal speed. */
    fun clamp(speed: Float): Float = fromHundredths(toHundredths(speed))

    /** [speed] moved [notches] steps (negative for slower), kept in range. */
    fun step(speed: Float, notches: Int): Float =
        fromHundredths((toHundredths(speed) + notches * STEP_HUNDREDTHS).coerceIn(MIN_HUNDREDTHS, MAX_HUNDREDTHS))

    /** The speed a slider at [fraction] (0..1) of its travel stands for. */
    fun speedAt(fraction: Float): Float =
        clamp(MIN + fraction.coerceIn(0f, 1f) * (MAX - MIN))

    /** Where [speed] sits along the slider, the inverse of [speedAt]. */
    fun fractionOf(speed: Float): Float = (clamp(speed) - MIN) / (MAX - MIN)

    fun isNormal(speed: Float): Boolean = toHundredths(speed) == 100

    /** "1×", "1.5×", "0.75×", with [locale]'s decimal mark. */
    fun label(speed: Float, locale: Locale = Locale.getDefault()): String {
        val format = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 0
            maximumFractionDigits = 2
        }
        return format.format(clamp(speed).toDouble()) + "×"
    }
}
