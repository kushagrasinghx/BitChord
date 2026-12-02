package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * Apple Music Sing–style karaoke vocal removal processor with an adjustable percentage slider.
 *
 * Uses high-precision center-channel phase cancellation with frequency-selective preservation:
 *
 * 1. **Mid/Side decomposition**: Splits stereo into Mid (Center: vocals, kick, bass) and
 *    Side (Stereo difference: panned instruments, reverbs, ambient width).
 *
 * 2. **Phase-matched frequency split**: Fourth-order Linkwitz-Riley crossovers separate
 *    bass below 150 Hz, the vocal-heavy middle band, and air above 8.5 kHz. Their matched
 *    phase response prevents the cancellation hole caused by subtracting a phase-shifted
 *    bandpass from the original signal.
 *
 * 3. **Center-channel attenuation**: The slider scales down the center vocal-heavy band.
 *    The side channel stays unchanged so stereo reverb and panned instruments are not boosted.
 *
 * 4. **Click-free smoothing**: Uses per-sample slew interpolation so slider movements
 *    are buttery smooth with zero audible clicks or pops.
 */
@UnstableApi
class VocalRemovalProcessor : BaseAudioProcessor(), FloatAudioProcessor, KaraokeVocalProcessor {

    /**
     * Vocal removal intensity: 0.0 = full original (no removal), 1.0 = maximum vocal
     * attenuation. Corresponds to the UI slider percentage / 100.
     *
     * Thread-safe: written from the UI/main thread, read from the audio thread.
     */
    @Volatile
    override var removalPercentage: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    /** Whether karaoke mode is active. When false, the processor is a no-op passthrough. */
    override fun isActive(): Boolean = removalPercentage > 0.001f

    // ── Internal state ──────────────────────────────────────────────────────

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    // Smooth ramp to avoid clicks when the slider moves
    private var currentRemoval: Float = 0f
    private val rampCoeff: Float = 0.002f // ~1 ms transition slew at 48 kHz
    @Volatile private var instrumentalStem: FloatArray? = null
    @Volatile private var stemSampleRate: Int = 0
    @Volatile private var stemStartSeconds: Double = 0.0
    private var stemFrameCursor: Long = 0L

    // Matched Linkwitz-Riley crossovers keep the center-channel bands phase-aligned.
    private var bassFilters = emptyArray<Biquad>()
    private var aboveBassFilters = emptyArray<Biquad>()
    private var vocalFilters = emptyArray<Biquad>()
    private var airFilters = emptyArray<Biquad>()

    companion object {
        private const val BASS_CUTOFF_HZ = 150f
        private const val AIR_CUTOFF_HZ = 8500f
        private val LINKWITZ_RILEY_Q = floatArrayOf(0.5411961f, 1.306563f)
    }
    // ── Float32 DSP Chain Interface ─────────────────────────────────────────

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        if (sampleRate > 0) {
            bassFilters = linkwitzRiley(BASS_CUTOFF_HZ, sampleRate, highPass = false)
            aboveBassFilters = linkwitzRiley(BASS_CUTOFF_HZ, sampleRate, highPass = true)
            vocalFilters = linkwitzRiley(AIR_CUTOFF_HZ, sampleRate, highPass = false)
            airFilters = linkwitzRiley(AIR_CUTOFF_HZ, sampleRate, highPass = true)
        } else {
            bassFilters = emptyArray()
            aboveBassFilters = emptyArray()
            vocalFilters = emptyArray()
            airFilters = emptyArray()
        }
        resetFilterState()
    }

    /**
     * In-place Float32 processing for the [DspChain].
     */
    override fun process(block: AudioBlock) {
        if (block.frameCount == 0) return
        val stem = instrumentalStem
        if (stem != null && block.channelCount == 2 && sampleRate > 0 && stemSampleRate > 0) {
            processStem(block, stem, removalPercentage)
            return
        }
        val targetRemoval = removalPercentage
        if (targetRemoval <= 0.001f && currentRemoval <= 0.001f) {
            currentRemoval = 0f
            return // Full bit-perfect bypass
        }
        if (block.channelCount != 2) return // Only stereo tracks support center cancellation

        val totalSamples = block.frameCount * 2
        var idx = 0
        var smooth = currentRemoval

        while (idx < totalSamples) {
            // Smooth slew toward target removal percentage
            smooth += rampCoeff * (targetRemoval - smooth)

            val left = block.samples[idx]
            val right = block.samples[idx + 1]

            // Mid/Side decomposition
            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f

            // Split with phase-matched Linkwitz-Riley crossovers. Their low/high pair
            // sums to a flat-magnitude all-pass, avoiding the phase hole of subtracting
            // an ordinary IIR bandpass from the unfiltered center channel.
            val cBass = runCrossover(mid, bassFilters)
            val aboveBass = runCrossover(mid, aboveBassFilters)
            val cVocalBand = runCrossover(aboveBass, vocalFilters)
            val cAir = runCrossover(aboveBass, airFilters)
            val cOut = cBass + cVocalBand * (1f - smooth) + cAir

            // Do not boost the side channel: stereo vocal reverb lives there too.
            val sOut = side

            // Reconstruct stereo channels
            block.samples[idx] = cOut + sOut
            block.samples[idx + 1] = cOut - sOut
            idx += 2
        }

        currentRemoval = smooth
    }

    override fun onTrackChanged() {
        stemFrameCursor = (stemStartSeconds * sampleRate).toLong().coerceAtLeast(0L)
        currentRemoval = 0f
        resetFilterState()
    }

    override fun setInstrumentalStem(interleaved: FloatArray?, sampleRate: Int, startSeconds: Double) {
        instrumentalStem = interleaved
        stemSampleRate = sampleRate
        stemStartSeconds = startSeconds.coerceAtLeast(0.0)
        stemFrameCursor = (stemStartSeconds * this.sampleRate).toLong().coerceAtLeast(0L)
    }

    private fun processStem(block: AudioBlock, stem: FloatArray, targetRemoval: Float) {
        var smooth = currentRemoval
        val srcRate = stemSampleRate.toDouble()
        val dstRate = sampleRate.toDouble()
        val stemFrames = stem.size / 2
        for (frame in 0 until block.frameCount) {
            smooth += rampCoeff * (targetRemoval - smooth)
            val sourcePosition = (stemFrameCursor + frame) * srcRate / dstRate
            val i0 = sourcePosition.toInt()
            if (i0 >= 0 && i0 < stemFrames) {
                val i1 = (i0 + 1).coerceAtMost(stemFrames - 1)
                val fraction = (sourcePosition - i0).toFloat()
                val outIndex = frame * 2
                for (channel in 0..1) {
                    val original = block.samples[outIndex + channel]
                    val separated = stem[i0 * 2 + channel] * (1f - fraction) +
                        stem[i1 * 2 + channel] * fraction
                    block.samples[outIndex + channel] = original + (separated - original) * smooth
                }
            }
        }
        stemFrameCursor += block.frameCount
        currentRemoval = smooth
    }

    // ── Media3 BaseAudioProcessor Interface (16-bit PCM fallback) ───────────

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val frameCount = inputBuffer.remaining() / 4 // stereo 16-bit = 4 bytes/frame
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * 4)

        val targetRemoval = removalPercentage
        if (targetRemoval <= 0.001f && currentRemoval <= 0.001f) {
            currentRemoval = 0f
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f
        var smooth = currentRemoval

        repeat(frameCount) {
            smooth += rampCoeff * (targetRemoval - smooth)

            val left = inputBuffer.short.toFloat() * invScale
            val right = inputBuffer.short.toFloat() * invScale

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f

            val cBass = runCrossover(mid, bassFilters)
            val aboveBass = runCrossover(mid, aboveBassFilters)
            val cVocalBand = runCrossover(aboveBass, vocalFilters)
            val cAir = runCrossover(aboveBass, airFilters)
            val cOut = cBass + cVocalBand * (1f - smooth) + cAir
            val sOut = side

            val processedLeft = cOut + sOut
            val processedRight = cOut - sOut

            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(processedLeft))
            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(processedRight))
        }

        currentRemoval = smooth
        outputBuffer.flip()
    }

    override fun onFlush() {
        resetFilterState()
    }

    override fun onReset() {
        currentRemoval = 0f
        removalPercentage = 0f
        sampleRate = 0
        channelCount = 0
        instrumentalStem = null
        stemSampleRate = 0
        stemStartSeconds = 0.0
        stemFrameCursor = 0L
        resetFilterState()
    }

    private class Biquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float,
    ) {
        private var x1 = 0f
        private var x2 = 0f
        private var y1 = 0f
        private var y2 = 0f

        fun process(input: Float): Float {
            val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = output
            return output
        }

        fun reset() {
            x1 = 0f
            x2 = 0f
            y1 = 0f
            y2 = 0f
        }
    }

    private fun runCrossover(input: Float, filters: Array<Biquad>): Float {
        var output = input
        for (filter in filters) output = filter.process(output)
        return output
    }

    /** Two cascaded Butterworth sections form a fourth-order Linkwitz-Riley crossover. */
    private fun linkwitzRiley(cutoffHz: Float, rate: Int, highPass: Boolean): Array<Biquad> {
        val frequency = cutoffHz.coerceIn(1f, rate * 0.45f)
        val w0 = 2.0 * Math.PI * frequency / rate
        val cosW0 = cos(w0).toFloat()
        val sinW0 = sin(w0).toFloat()

        return Array(LINKWITZ_RILEY_Q.size) { index ->
            val alpha = sinW0 / (2f * LINKWITZ_RILEY_Q[index])
            val a0 = 1f + alpha
            val a1 = -2f * cosW0
            val a2 = 1f - alpha
            val b0: Float
            val b1: Float
            val b2: Float
            if (highPass) {
                b0 = (1f + cosW0) / 2f
                b1 = -(1f + cosW0)
                b2 = b0
            } else {
                b0 = (1f - cosW0) / 2f
                b1 = 1f - cosW0
                b2 = b0
            }
            Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        }
    }

    private fun resetFilterState() {
        bassFilters.forEach(Biquad::reset)
        aboveBassFilters.forEach(Biquad::reset)
        vocalFilters.forEach(Biquad::reset)
        airFilters.forEach(Biquad::reset)
    }
}
