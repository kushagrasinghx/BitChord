package com.music.wavr.desktop.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * wavr's own equaliser over the decoded stream: ten peaking sections at [AudioFx.BANDS],
 * the same ten sliders the Audio settings move, so the EQ keeps working when the
 * in-process FFmpeg backend is playing (mpv's lavfi chain only exists on the mpv path).
 *
 * The filter itself is ported from BitChord-Desktop-Revived (GPL-3.0), DesktopEqualizer.kt:
 * the topology-preserving state-variable filter with Cytomic's output mixes, in float all
 * the way to the sink, with gains/Q/preamp gliding across 64-frame sub-blocks so dragging
 * a slider never clicks. wavr change: the slot layout is wavr's own ten bell bands
 * (AudioFx.BANDS, Q = 1.0) instead of that repo's 7+3 shelf layout, matching the mpv
 * equalizer=w=1 shape the settings were tuned against.
 */
internal class SvfEqualizer {

    private data class Tuning(val gainsDb: FloatArray, val preampDb: Float) {
        companion object {
            val OFF = Tuning(FloatArray(SLOTS), 0f)
        }
    }

    @Volatile
    private var target: Tuning = Tuning.OFF

    private var channels = 0
    private var sampleRate = 0

    private val currentGainDb = FloatArray(SLOTS)
    private var currentPreampDb = 0f

    private val coeffA1 = FloatArray(SLOTS)
    private val coeffA2 = FloatArray(SLOTS)
    private val coeffA3 = FloatArray(SLOTS)
    private val mixBand = FloatArray(SLOTS)

    private val activeSlots = IntArray(SLOTS)
    private val running = BooleanArray(SLOTS)

    /** Two integrator states per section, per channel. */
    private var state = FloatArray(0)

    /** Make-up attenuation (preamp) as a linear gain. */
    private var channelGain = 1f

    /**
     * Aims the equaliser. [gainsDb] is wavr's ten-band slider array; [preampDb] the
     * anti-clip attenuation (AudioFx uses -maxBoost). OFF is a flat curve rather than a
     * bypass flag, so switching off glides down instead of cutting mid-note.
     */
    fun setTuning(enabled: Boolean, gainsDb: FloatArray, preampDb: Float) {
        target = if (enabled && gainsDb.size == SLOTS) Tuning(gainsDb.copyOf(), preampDb) else Tuning.OFF
    }

    /** Sizes the state for a stream. Snaps rather than glides: there is nothing to be continuous with. */
    fun configure(channels: Int, sampleRate: Int) {
        if (channels == this.channels && sampleRate == this.sampleRate) return
        this.channels = channels.coerceAtLeast(1)
        this.sampleRate = sampleRate
        state = FloatArray(this.channels * SLOTS * 2)
        running.fill(false)
        snapToTarget()
    }

    /** Forgets what the filters were ringing with, for a seek or a fresh source. */
    fun reset() {
        state.fill(0f)
        running.fill(false)
        snapToTarget()
    }

    /** Equalises [count] interleaved samples of [block], in place. */
    fun process(block: FloatArray, count: Int) {
        if (count == 0 || channels == 0 || sampleRate == 0) return
        val tuning = target
        if (isFlat(tuning) && isSettled(tuning)) return

        var index = 0
        while (index < count) {
            val remaining = count - index
            val sub = min(remaining, GLIDE_FRAMES * channels)
            glideTowards(tuning)
            val active = prepareSections()
            prepareChannelGains()

            var at = index
            val end = index + sub
            while (at < end) {
                for (channel in 0 until channels) {
                    if (at >= end) break
                    var sample = block[at]
                    for (slot in 0 until active) {
                        sample = section(activeSlots[slot], channel, sample)
                    }
                    block[at] = sample * channelGain
                    at++
                }
            }
            flushDenormals(active)
            index = end
        }
    }

    // ---- Gliding -----------------------------------------------------------

    private fun snapToTarget() {
        val tuning = target
        tuning.gainsDb.copyInto(currentGainDb)
        currentPreampDb = tuning.preampDb
    }

    private fun glideTowards(tuning: Tuning) {
        for (slot in 0 until SLOTS) {
            // Decibels, not linear gain: it is the perceptual unit, and it puts the resting
            // point at zero so a band crossing from cut to boost passes through flat.
            currentGainDb[slot] += (tuning.gainsDb[slot] - currentGainDb[slot]) * GLIDE_RATE
        }
        currentPreampDb += (tuning.preampDb - currentPreampDb) * GLIDE_RATE
    }

    private fun isFlat(tuning: Tuning): Boolean =
        abs(tuning.preampDb) < SETTLED_DB && tuning.gainsDb.all { abs(it) < SETTLED_DB }

    private fun isSettled(tuning: Tuning): Boolean {
        if (abs(currentPreampDb - tuning.preampDb) >= SETTLED_DB) return false
        for (slot in 0 until SLOTS) {
            if (abs(currentGainDb[slot] - tuning.gainsDb[slot]) >= SETTLED_DB) return false
        }
        return true
    }

    // ---- Coefficients ------------------------------------------------------

    /** A section at 0 dB is arithmetically a wire, so skipping it saves the whole cascade. */
    private fun prepareSections(): Int {
        var active = 0
        for (slot in 0 until SLOTS) {
            if (abs(currentGainDb[slot]) >= SETTLED_DB) {
                updateCoefficients(slot)
                activeSlots[active++] = slot
                running[slot] = true
            } else if (running[slot]) {
                clearState(slot)
                running[slot] = false
            }
        }
        return active
    }

    private fun updateCoefficients(slot: Int) {
        val a = 10f.pow(currentGainDb[slot] / 40f)
        val q = BAND_Q
        val g = tan(PI * usableFrequency(AudioFx.BANDS[slot].toFloat()) / sampleRate).toFloat()
        // BELL (peaking) section, Cytomic mixes for a state-variable filter.
        val k = 1f / (q * a)
        mixBand[slot] = k * (a * a - 1f)
        val d = 1f / (1f + g * (g + k))
        coeffA1[slot] = d
        coeffA2[slot] = g * d
        coeffA3[slot] = g * (g * d)
    }

    /** Highest centre the bilinear transform can still place without warping to infinity. */
    private fun usableFrequency(hz: Float): Float =
        hz.coerceIn(MIN_HZ, sampleRate * MAX_FREQUENCY_FRACTION)

    private fun prepareChannelGains() {
        channelGain = 10f.pow(currentPreampDb / 20f)
    }

    // ---- Filter ------------------------------------------------------------

    private fun section(slot: Int, channel: Int, input: Float): Float {
        val i = (channel * SLOTS + slot) * 2
        val ic1 = state[i]
        val ic2 = state[i + 1]
        val v3 = input - ic2
        val v1 = coeffA1[slot] * ic1 + coeffA2[slot] * v3
        val v2 = ic2 + coeffA2[slot] * ic1 + coeffA3[slot] * v3
        state[i] = 2f * v1 - ic1
        state[i + 1] = 2f * v2 - ic2
        return input + mixBand[slot] * v1
    }

    private fun clearState(slot: Int) {
        for (channel in 0 until channels) {
            val i = (channel * SLOTS + slot) * 2
            state[i] = 0f
            state[i + 1] = 0f
        }
    }

    /** Zeroes integrator states decayed to nothing: denormal arithmetic on an audio thread is a dropout. */
    private fun flushDenormals(active: Int) {
        for (index in 0 until active) {
            val slot = activeSlots[index]
            for (channel in 0 until channels) {
                val i = (channel * SLOTS + slot) * 2
                if (abs(state[i]) < DENORMAL_FLOOR) state[i] = 0f
                if (abs(state[i + 1]) < DENORMAL_FLOOR) state[i + 1] = 0f
            }
        }
    }

    internal companion object {
        const val SLOTS = 10

        /** Matches the mpv equalizer=w=1 shape the sliders were tuned against. */
        private const val BAND_Q = 1.0f

        /** Frames between coefficient updates. ~1.5 ms at 44.1 kHz. */
        const val GLIDE_FRAMES = 64

        /** Per-sub-block glide fraction. ~18 ms time constant — a fast drag still tracks. */
        private const val GLIDE_RATE = 0.08f

        /** Below this a band is doing nothing anyone can hear, so it counts as flat. */
        private const val SETTLED_DB = 0.01f

        private const val MIN_HZ = 10f

        /** Keeps `tan` away from its pole at Nyquist. */
        private const val MAX_FREQUENCY_FRACTION = 0.45f

        private const val DENORMAL_FLOOR = 1e-12f
    }
}
