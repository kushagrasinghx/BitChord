package com.music.bitchord.desktop

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The stereo widener, ported from Android's `SpatialAudioProcessor`. */
internal class DesktopSpatialAudio(private val channels: Int, sampleRate: Int) {

    @Volatile
    var enabled: Boolean = false

    /** Only stereo has a mid and a side to widen. */
    val applies: Boolean = channels == 2

    private val widthGain = 2.5f
    private val outputGain = 0.82f
    private val crossfeedGain = 0.2f
    private val lowpassCoeff = 0.3f

    private val delayFrames = (sampleRate * DELAY_MS / 1000f).roundToInt().coerceAtLeast(1)
    private var delayLeft = FloatArray(delayFrames)
    private var delayRight = FloatArray(delayFrames)
    private var delayIndex = 0
    private var lowpassLeft = 0f
    private var lowpassRight = 0f

    /** Widens [count] interleaved samples where they lie. */
    fun process(samples: FloatArray, count: Int) {
        if (!enabled || !applies) return
        var index = 0
        while (index + 1 < count) {
            val left = samples[index]
            val right = samples[index + 1]

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            lowpassLeft += lowpassCoeff * (delayRight[delayIndex] - lowpassLeft)
            lowpassRight += lowpassCoeff * (delayLeft[delayIndex] - lowpassRight)
            widenedLeft += lowpassLeft * crossfeedGain
            widenedRight += lowpassRight * crossfeedGain

            delayLeft[delayIndex] = left
            delayRight[delayIndex] = right
            delayIndex = (delayIndex + 1) % delayFrames

            samples[index] = widenedLeft * outputGain
            samples[index + 1] = widenedRight * outputGain
            index += 2
        }
    }

    fun reset() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
    }

    private companion object {
        const val DELAY_MS = 15
    }
}

/** Skips long silences, after Media3's `SilenceSkippingAudioProcessor`. */
internal class DesktopSilenceSkipper(private val channels: Int, sampleRate: Int) {

    @Volatile
    var enabled: Boolean = false

    private val minSilenceFrames = (sampleRate * MIN_SILENCE_US / 1_000_000L).toInt()
    private val keptFrames = (sampleRate * KEPT_EACH_END_US / 1_000_000L).toInt().coerceAtLeast(1)

    /** Silence seen so far in a run that may yet turn out to be short. */
    private var pending = FloatArray(minSilenceFrames * channels)
    private var pendingFrames = 0

    /** The tail of a run being skipped, kept so its end can be heard. */
    private var tail = FloatArray(keptFrames * channels)
    private var tailFrames = 0
    private var tailWrite = 0

    private var skipping = false
    private var output = FloatArray(0)

    /** How much of the array [process] returned belongs to this call. */
    var outputCount: Int = 0
        private set

    /** How much has been dropped, in frames — the position clock needs it. */
    var skippedFrames: Long = 0L
        private set

    fun process(samples: FloatArray, count: Int): FloatArray {
        if (!enabled) {
            outputCount = count
            return samples
        }
        grow(count + (pendingFrames + keptFrames) * channels)
        var produced = 0
        var index = 0

        while (index + channels <= count) {
            if (isSilent(samples, index)) {
                if (skipping) {
                    // Only the last [keptFrames] of a skipped run matter.
                    val at = tailWrite * channels
                    System.arraycopy(samples, index, tail, at, channels)
                    tailWrite = (tailWrite + 1) % keptFrames
                    tailFrames = minOf(tailFrames + 1, keptFrames)
                    skippedFrames++
                } else {
                    System.arraycopy(samples, index, pending, pendingFrames * channels, channels)
                    pendingFrames++
                    if (pendingFrames >= minSilenceFrames) {
                        // Long enough to be a gap.
                        produced = emit(pending, keptFrames * channels, produced, attenuate = true)
                        skippedFrames += (pendingFrames - keptFrames).toLong()
                        pendingFrames = 0
                        tailFrames = 0
                        tailWrite = 0
                        skipping = true
                    }
                }
            } else {
                produced = when {
                    skipping -> emitTail(produced)
                    // A short run of quiet is part of the music; it goes out exactly as it came in.
                    pendingFrames > 0 -> emit(pending, pendingFrames * channels, produced, attenuate = false)
                    else -> produced
                }
                pendingFrames = 0
                skipping = false
                grow(produced + channels)
                System.arraycopy(samples, index, output, produced, channels)
                produced += channels
            }
            index += channels
        }

        outputCount = produced
        return output
    }

    private fun emitTail(produced: Int): Int {
        if (tailFrames == 0) return produced
        grow(produced + tailFrames * channels)
        var at = produced
        // The ring holds the most recent frames; oldest first on the way out.
        val start = if (tailFrames < keptFrames) 0 else tailWrite
        repeat(tailFrames) { step ->
            val frame = (start + step) % keptFrames
            System.arraycopy(tail, frame * channels, output, at, channels)
            at += channels
        }
        for (index in produced until at) output[index] *= KEPT_VOLUME
        tailFrames = 0
        tailWrite = 0
        return at
    }

    private fun emit(source: FloatArray, length: Int, produced: Int, attenuate: Boolean): Int {
        grow(produced + length)
        System.arraycopy(source, 0, output, produced, length)
        if (attenuate) for (index in produced until produced + length) output[index] *= KEPT_VOLUME
        return produced + length
    }

    private fun isSilent(samples: FloatArray, at: Int): Boolean {
        for (channel in 0 until channels) {
            if (abs(samples[at + channel]) > THRESHOLD) return false
        }
        return true
    }

    private fun grow(required: Int) {
        if (output.size < required) output = output.copyOf(maxOf(required, output.size * 2))
    }

    fun reset() {
        pendingFrames = 0
        tailFrames = 0
        tailWrite = 0
        skipping = false
        skippedFrames = 0
    }

    private companion object {
        /** Android's own minimum, an order of magnitude above Media3's default. */
        const val MIN_SILENCE_US = 1_000_000L

        /** Media3's retention ratio against that minimum, split across both ends. */
        const val KEPT_EACH_END_US = 100_000L

        /** `DEFAULT_SILENCE_THRESHOLD_LEVEL` of 1024, on a 16-bit scale. */
        const val THRESHOLD = 1024f / 32_768f

        /** `DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE` of 10. */
        const val KEPT_VOLUME = 0.1f
    }
}

/**
 * Real-time Karaoke Sing-Along processor using Mid/Side center-channel vocal reduction
 * with crossover low-pass bass preservation.
 *
 * Most stereo studio recordings place lead vocals in the phantom center (Left + Right).
 * Bass frequencies (< 140 Hz) are also in the center. By preserving frequencies below 140 Hz
 * via a 1st-order crossover filter and attenuating the center channel above 140 Hz,
 * vocals are attenuated up to 85-90% without losing punch, kick drum, or bassline,
 * providing a zero-billing, offline karaoke experience with synchronized lyrics.
 */
internal class DesktopKaraokeProcessor(private val channels: Int, sampleRate: Int) {
    @Volatile
    var enabled: Boolean = false

    /** 0.0f = vocals completely removed; 1.0f = full vocals (normal track). Default 0.15f */
    @Volatile
    var vocalLevel: Float = 0.15f

    val applies: Boolean = channels >= 2

    // 1-pole lowpass crossover around 140 Hz to preserve bass & kick drum
    private val rcLow = 1.0f / (2.0f * Math.PI.toFloat() * 140.0f)
    private val dt = 1.0f / sampleRate.coerceAtLeast(8000).toFloat()
    private val alphaLow = dt / (rcLow + dt)

    // High shelf crossover around 7500 Hz to preserve high-hats and acoustic air
    private val rcHigh = 1.0f / (2.0f * Math.PI.toFloat() * 7500.0f)
    private val alphaHigh = dt / (rcHigh + dt)

    private var lowMid = 0f
    private var highShelf = 0f

    fun process(samples: FloatArray, count: Int) {
        if (!enabled || !applies) return
        val vLevel = vocalLevel.coerceIn(0f, 1f)
        val ch = channels
        var i = 0
        while (i + 1 < count) {
            val left = samples[i]
            val right = samples[i + 1]

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f

            // Bass preservation filter (< 140 Hz)
            lowMid += alphaLow * (mid - lowMid)

            // High air preservation filter (> 7500 Hz)
            highShelf += alphaHigh * (mid - highShelf)
            val trebleAir = mid - highShelf

            // Vocal band is between 140 Hz and 7500 Hz
            val vocalBand = highShelf - lowMid

            // Attenuate mid channel in vocal band by vLevel
            val filteredMid = lowMid + trebleAir + (vocalBand * vLevel)

            // Reconstruct stereo channels with side instrument presence preserved
            samples[i] = filteredMid + side * 1.2f
            samples[i + 1] = filteredMid - side * 1.2f
            i += ch
        }
    }

    fun reset() {
        lowMid = 0f
        highShelf = 0f
    }
}

internal object DesktopKaraokeSetting {
    private val persistence = DesktopPersistence()
    private val _enabled = MutableStateFlow(persistence.boolean("karaoke_enabled", false))
    val enabled: StateFlow<Boolean> = _enabled

    private val _vocalLevel = MutableStateFlow(persistence.float("karaoke_vocal_level", 0.15f))
    val vocalLevel: StateFlow<Float> = _vocalLevel

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        persistence.saveBoolean("karaoke_enabled", value)
    }

    fun setVocalLevel(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _vocalLevel.value = clamped
        persistence.saveFloat("karaoke_vocal_level", clamped)
    }

    fun toggle() {
        setEnabled(!_enabled.value)
    }
}
