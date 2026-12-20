package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.data.settings.SpatialMode
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Cheap stand-in for "spatial audio": widens the mid/side image and mixes in
 * a short, low-passed cross-feed between channels — the same trick most
 * consumer virtual-surround plugins use. O(1) per sample, no FFT or
 * convolution, so it costs nothing worth measuring on a phone CPU.
 *
 * Exists because the platform [android.media.audiofx.Virtualizer] produced no
 * audible difference on the reference device — likely swallowed by the OEM's
 * own audio effect chain — so this runs inside ExoPlayer's own audio
 * processor pipeline instead, where nothing else can intercept it.
 *
 * [SpatialMode.EIGHT_D] instead rotates the stereo pair around the listener:
 * each channel becomes a source thirty degrees either side of a slowly
 * turning azimuth, rendered to both ears with equal-power gains, a fractional
 * delay on the far ear and a lowpass that deepens behind the head. Bass stays
 * centred and a light Schroeder reverb keeps the rotation from sounding dry.
 * The rotation phase is integrated in state shared by every instance, so the
 * two crossfade players turn in lockstep and changing the rotation speed
 * mid-track bends the rate without jumping the azimuth.
 */
@UnstableApi
class SpatialAudioProcessor(
    private val phaseClock: ((Double) -> Double)? = null,
) : BaseAudioProcessor() {

    @Volatile
    var mode: SpatialMode = SpatialMode.OFF

    /** Seconds for one full 8D rotation. */
    @Volatile
    var eightDRotationSeconds: Double = DEFAULT_ROTATION_SECONDS
        set(value) {
            field = value.coerceIn(MIN_ROTATION_SECONDS, MAX_ROTATION_SECONDS)
        }

    /** 8D depth from 0 (dry) to 1 (deepest); 0.7 is the original tuning. */
    @Volatile
    var eightDIntensity: Float = DEFAULT_INTENSITY
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    var enabled: Boolean
        get() = mode != SpatialMode.OFF
        set(value) {
            mode = if (value) {
                if (mode == SpatialMode.OFF) SpatialMode.WIDE else mode
            } else {
                SpatialMode.OFF
            }
        }

    /** How much wider the stereo image gets. 1.0 = untouched. */
    private val widthGain = 2.5f

    /** Makeup attenuation after widening, so the wider side energy doesn't clip. */
    private val outputGain = 0.82f

    /** How much of the delayed, low-passed opposite channel gets mixed back in. */
    private val crossfeedGain = 0.2f

    /** One-pole lowpass factor applied to the cross-fed signal — dulls it, like a far ear would. */
    private val lowpassCoeff = 0.3f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    private var delayLeft = FloatArray(0)
    private var delayRight = FloatArray(0)
    private var delayIndex = 0
    private var lowpassLeft = 0f
    private var lowpassRight = 0f
    private val limiter = PeakLimiter()

    private var bassCoeffs = FloatArray(5)
    private var highCoeffs = FloatArray(5)
    private val bassState = FloatArray(8)
    private val highLeftState = FloatArray(8)
    private val highRightState = FloatArray(8)
    private var maxDelaySamples = 0f
    private var leftRing = FloatArray(0)
    private var rightRing = FloatArray(0)
    private var ringIndex = 0
    private val earLowpass = FloatArray(4)
    private var rotatedLeft = 0f
    private var rotatedRight = 0f
    private var smoothedIntensity = DEFAULT_INTENSITY
    private var intensityPrimed = false
    private var outputLeft = 0f
    private var outputRight = 0f
    private var combBuffer = emptyArray<FloatArray>()
    private var combIndex = IntArray(0)
    private var combLp = FloatArray(0)
    private var allpassBuffer = emptyArray<FloatArray>()
    private var allpassIndex = IntArray(0)

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        limiter.configure(sampleRate)
        if (channelCount != 2 || sampleRate <= 0) {
            delayLeft = FloatArray(0)
            delayRight = FloatArray(0)
            delayIndex = 0
            lowpassLeft = 0f
            lowpassRight = 0f
            leftRing = FloatArray(0)
            rightRing = FloatArray(0)
            ringIndex = 0
            combBuffer = emptyArray()
            combIndex = IntArray(0)
            combLp = FloatArray(0)
            allpassBuffer = emptyArray()
            allpassIndex = IntArray(0)
            return
        }
        val delaySamples = (sampleRate * DELAY_MS / 1000f)
            .roundToInt()
            .coerceAtLeast(1)
        if (delayLeft.size != delaySamples) {
            delayLeft = FloatArray(delaySamples)
            delayRight = FloatArray(delaySamples)
        }
        val w = 2.0 * PI * BASS_HZ / sampleRate
        val alpha = sin(w) / (2.0 * 0.7071067811865476)
        val cosW = cos(w)
        val a0 = 1.0 + alpha
        bassCoeffs = floatArrayOf(
            ((1.0 - cosW) / 2.0 / a0).toFloat(),
            ((1.0 - cosW) / a0).toFloat(),
            ((1.0 - cosW) / 2.0 / a0).toFloat(),
            (-2.0 * cosW / a0).toFloat(),
            ((1.0 - alpha) / a0).toFloat(),
        )
        highCoeffs = floatArrayOf(
            ((1.0 + cosW) / 2.0 / a0).toFloat(),
            (-(1.0 + cosW) / a0).toFloat(),
            ((1.0 + cosW) / 2.0 / a0).toFloat(),
            (-2.0 * cosW / a0).toFloat(),
            ((1.0 - alpha) / a0).toFloat(),
        )
        maxDelaySamples = sampleRate * MAX_DELAY_MS / 1000f
        val ringSize = maxDelaySamples.roundToInt() + 2
        if (leftRing.size != ringSize) {
            leftRing = FloatArray(ringSize)
            rightRing = FloatArray(ringSize)
        }
        val scale = sampleRate / 44100f
        combBuffer = Array(8) { idx ->
            val base = COMB_BASE[idx % 4] + if (idx >= 4) COMB_OFFSET else 0
            FloatArray((base * scale).roundToInt().coerceAtLeast(1))
        }
        combIndex = IntArray(8)
        combLp = FloatArray(8)
        allpassBuffer = Array(4) { idx ->
            val base = ALLPASS_BASE[idx % 2] + if (idx >= 2) COMB_OFFSET else 0
            FloatArray((base * scale).roundToInt().coerceAtLeast(1))
        }
        allpassIndex = IntArray(4)
        onFlush()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        if (!enabled || block.frameCount == 0) return
        if (block.channelCount != 2) return // Spatial widening only applies to stereo

        if (mode == SpatialMode.EIGHT_D) {
            if (leftRing.isEmpty()) return
            val rotationSeconds = eightDRotationSeconds
            var phase = currentPhase(rotationSeconds)
            val phaseStep = 1.0 / (sampleRate * rotationSeconds)
            var idx = 0
            val totalSamples = block.frameCount * 2
            while (idx < totalSamples) {
                processEightD(block.samples[idx], block.samples[idx + 1], phase)
                block.samples[idx] = outputLeft
                block.samples[idx + 1] = outputRight
                phase += phaseStep
                idx += 2
            }
            return
        }

        val delaySize = delayLeft.size
        if (delaySize == 0) return

        val totalSamples = block.frameCount * 2
        var idx = 0
        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight

        while (idx < totalSamples) {
            val left = block.samples[idx]
            val right = block.samples[idx + 1]

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            // Headroom is preserved: no clamping to [-1.0f, +1.0f]
            block.samples[idx] = widenedLeft * outputGain
            block.samples[idx + 1] = widenedRight * outputGain
            idx += 2
        }

        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR
    }

    private fun runBiquadPair(coeffs: FloatArray, state: FloatArray, input: Float): Float {
        var signal = input
        for (stage in 0 until 2) {
            val base = stage * 4
            val output = coeffs[0] * signal + coeffs[1] * state[base] + coeffs[2] * state[base + 1] -
                coeffs[3] * state[base + 2] - coeffs[4] * state[base + 3]
            state[base + 1] = state[base]
            state[base] = signal
            state[base + 3] = state[base + 2]
            state[base + 2] = output
            signal = output
        }
        return signal
    }

    private fun processEightD(left: Float, right: Float, phase: Double) {
        // Smoothed so dragging the intensity slider bends the depth instead
        // of stepping it audibly from sample to sample.
        if (!intensityPrimed) {
            smoothedIntensity = eightDIntensity
            intensityPrimed = true
        } else {
            smoothedIntensity += INTENSITY_SMOOTHING * (eightDIntensity - smoothedIntensity)
        }
        val intensity = smoothedIntensity
        // 0.7 is the original fixed tuning; above it everything that makes
        // the rotation feel deep keeps growing instead of just getting wider.
        val depth = intensity / DEFAULT_INTENSITY
        val mix = depth.coerceAtMost(1f)

        val mid = (left + right) * 0.5f
        val bass = runBiquadPair(bassCoeffs, bassState, mid)

        leftRing[ringIndex] = runBiquadPair(highCoeffs, highLeftState, left)
        rightRing[ringIndex] = runBiquadPair(highCoeffs, highRightState, right)

        val angle = phase * 2.0 * PI
        val sinAngle = sin(angle)
        val cosAngle = cos(angle)
        rotatedLeft = 0f
        rotatedRight = 0f
        renderSource(
            leftRing,
            0,
            sinAngle * COS_THIRTY - cosAngle * SIN_THIRTY,
            cosAngle * COS_THIRTY + sinAngle * SIN_THIRTY,
            depth,
            intensity,
        )
        renderSource(
            rightRing,
            1,
            sinAngle * COS_THIRTY + cosAngle * SIN_THIRTY,
            cosAngle * COS_THIRTY - sinAngle * SIN_THIRTY,
            depth,
            intensity,
        )
        ringIndex = (ringIndex + 1) % leftRing.size

        val feedback = (COMB_FEEDBACK_MIN + COMB_FEEDBACK_SPAN * intensity).coerceAtMost(0.82f)
        val wet = REVERB_WET * depth
        val wetLeft = (bass + rotatedLeft + reverb(0, rotatedLeft, feedback) * wet) * EIGHT_D_GAIN
        val wetRight = (bass + rotatedRight + reverb(1, rotatedRight, feedback) * wet) * EIGHT_D_GAIN
        outputLeft = left * (1f - mix) + wetLeft * mix
        outputRight = right * (1f - mix) + wetRight * mix
    }

    private fun currentPhase(rotationSeconds: Double): Double =
        phaseClock?.invoke(rotationSeconds) ?: sharedRotationPhase.phase(rotationSeconds)

    private fun renderSource(
        ring: FloatArray,
        sourceIndex: Int,
        sourceSin: Double,
        sourceCos: Double,
        depth: Float,
        intensity: Float,
    ) {
        // Below the default intensity the image narrows towards the centre;
        // above it the pan is already full width, so the extra depth comes
        // from distance instead: in front is closer and louder, behind is
        // farther, quieter and duller.
        val pan = (sourceSin.toFloat() * depth.coerceAtMost(1f)).coerceIn(-1f, 1f)
        val behind = maxOf(0f, -sourceCos.toFloat())
        val distance = 1f + DISTANCE_DEPTH * intensity * sourceCos.toFloat()
        val attenuation = (1f - 0.25f * depth * behind) * distance
        val leftGain = cos((pan + 1f) * (PI / 4).toFloat()) * attenuation
        val rightGain = sin((pan + 1f) * (PI / 4).toFloat()) * attenuation
        val behindDulling = (0.7f * depth).coerceAtMost(0.9f)
        val leftCoeff = ((1f - 0.75f * maxOf(0f, pan)) * (1f - behindDulling * behind)).coerceAtLeast(0.03f)
        val rightCoeff = ((1f - 0.75f * maxOf(0f, -pan)) * (1f - behindDulling * behind)).coerceAtLeast(0.03f)

        val leftEarIndex = sourceIndex * 2
        val rightEarIndex = sourceIndex * 2 + 1
        earLowpass[leftEarIndex] += leftCoeff * (readRing(ring, maxOf(0f, pan) * maxDelaySamples) - earLowpass[leftEarIndex])
        earLowpass[rightEarIndex] += rightCoeff * (readRing(ring, maxOf(0f, -pan) * maxDelaySamples) - earLowpass[rightEarIndex])
        rotatedLeft += earLowpass[leftEarIndex] * leftGain
        rotatedRight += earLowpass[rightEarIndex] * rightGain
    }

    private fun readRing(ring: FloatArray, delay: Float): Float {
        val size = ring.size
        val position = ringIndex - delay
        val floorIndex = floor(position.toDouble()).toInt()
        val fraction = position - floorIndex
        val first = ring[((floorIndex % size) + size) % size]
        val second = ring[(((floorIndex + 1) % size) + size) % size]
        return first + (second - first) * fraction
    }

    private fun reverb(channel: Int, input: Float, feedback: Float): Float {
        var sum = 0f
        for (c in 0 until 4) {
            val idx = channel * 4 + c
            val buffer = combBuffer[idx]
            val output = buffer[combIndex[idx]]
            combLp[idx] += COMB_DAMPING * (output - combLp[idx])
            buffer[combIndex[idx]] = input + combLp[idx] * feedback
            combIndex[idx] = (combIndex[idx] + 1) % buffer.size
            sum += output
        }
        var result = sum * 0.25f
        for (a in 0 until 2) {
            val idx = channel * 2 + a
            val buffer = allpassBuffer[idx]
            val stored = buffer[allpassIndex[idx]]
            val output = -result + stored
            buffer[allpassIndex[idx]] = result + stored * ALLPASS_GAIN
            allpassIndex[idx] = (allpassIndex[idx] + 1) % buffer.size
            result = output
        }
        return result
    }

    /**
     * Stereo 16-bit only: the widening is written in terms of a left and a
     * right sample, and there is no mid/side of a mono voice note or of a 5.1
     * mix to widen.
     *
     * Bowing out with [AudioProcessor.AudioFormat.NOT_SET] rather than an
     * [AudioProcessor.UnhandledAudioFormatException] is what keeps those
     * tracks playable at all.
     * [DefaultAudioSink][androidx.media3.exoplayer.audio.DefaultAudioSink]
     * configures every processor in its chain whether or not the effect is
     * switched on, and a throw from any
     * of them fails the whole sink — the renderer dies with
     * "MediaCodecAudioRenderer error" before a sample is written. NOT_SET
     * means "inactive for this format" and the chain routes around this
     * processor instead.
     *
     * Nothing from YouTube is anything but stereo, so this only ever showed
     * itself on files from the device: every mono or multichannel track in the
     * local library failed to play while downloads were fine.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        bassState.fill(0f)
        highLeftState.fill(0f)
        highRightState.fill(0f)
        leftRing.fill(0f)
        rightRing.fill(0f)
        ringIndex = 0
        earLowpass.fill(0f)
        combBuffer.forEach { it.fill(0f) }
        combIndex.fill(0)
        combLp.fill(0f)
        allpassBuffer.forEach { it.fill(0f) }
        allpassIndex.fill(0)
        intensityPrimed = false
        limiter.reset()
    }

    override fun onReset() {
        delayLeft = FloatArray(0)
        delayRight = FloatArray(0)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        leftRing = FloatArray(0)
        rightRing = FloatArray(0)
        ringIndex = 0
        combBuffer = emptyArray()
        combIndex = IntArray(0)
        combLp = FloatArray(0)
        allpassBuffer = emptyArray()
        allpassIndex = IntArray(0)
        channelCount = 0
        sampleRate = 0
        limiter.reset()
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val frameCount = inputBuffer.remaining() / BYTES_PER_FRAME
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * BYTES_PER_FRAME)

        if (!enabled) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f

        if (mode == SpatialMode.EIGHT_D) {
            if (leftRing.isEmpty()) {
                outputBuffer.put(inputBuffer)
                outputBuffer.flip()
                return
            }
            val rotationSeconds = eightDRotationSeconds
            var phase = currentPhase(rotationSeconds)
            val phaseStep = 1.0 / (sampleRate * rotationSeconds)
            repeat(frameCount) {
                val left = inputBuffer.short.toFloat() * invScale
                val right = inputBuffer.short.toFloat() * invScale
                processEightD(left, right, phase)
                phase += phaseStep
                val peak = maxOf(abs(outputLeft), abs(outputRight))
                val limiterGain = limiter.gainFor(peak)
                outputBuffer.putShort(PcmBoundary.clamp16FromFloat(outputLeft * limiterGain))
                outputBuffer.putShort(PcmBoundary.clamp16FromFloat(outputRight * limiterGain))
            }
            outputBuffer.flip()
            return
        }

        val delaySize = delayLeft.size
        if (delaySize == 0) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight

        repeat(frameCount) {
            val left = inputBuffer.short.toFloat() * invScale
            val right = inputBuffer.short.toFloat() * invScale

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            val scaledLeft = widenedLeft * outputGain
            val scaledRight = widenedRight * outputGain
            val peak = maxOf(abs(scaledLeft), abs(scaledRight))
            val limiterGain = limiter.gainFor(peak)

            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(scaledLeft * limiterGain))
            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(scaledRight * limiterGain))
        }
        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR

        outputBuffer.flip()
    }

    private companion object {
        const val BYTES_PER_FRAME = 4 // stereo, 16-bit
        const val DELAY_MS = 15
        const val MIN_ROTATION_SECONDS = 4.0
        const val MAX_ROTATION_SECONDS = 20.0
        const val DEFAULT_ROTATION_SECONDS = 10.0
        const val DEFAULT_INTENSITY = 0.7f
        const val INTENSITY_SMOOTHING = 0.001f
        const val DISTANCE_DEPTH = 0.16f
        const val MAX_DELAY_MS = 0.65f
        const val BASS_HZ = 150.0
        const val EIGHT_D_GAIN = 0.75f
        const val REVERB_WET = 0.15f
        const val COMB_FEEDBACK_MIN = 0.45f
        const val COMB_FEEDBACK_SPAN = 0.33f
        const val COMB_DAMPING = 0.35f
        const val ALLPASS_GAIN = 0.5f
        const val SIN_THIRTY = 0.5
        const val COS_THIRTY = 0.8660254037844387
        val COMB_BASE = intArrayOf(1116, 1188, 1277, 1356)
        const val COMB_OFFSET = 23
        val ALLPASS_BASE = intArrayOf(556, 441)

        val sharedRotationPhase = EightDRotationPhase()
    }
}

/**
 * Rotation phase integrated over time at whatever speed is current, shared
 * by both crossfade processors. Integrating, rather than deriving the phase
 * from an absolute clock divided by the period, is what lets the speed
 * change mid-track without the azimuth jumping to wherever the new period
 * would have put it. The first caller after a gap advances the phase; a
 * second caller in the same instant (the other crossfade player) sees almost
 * no elapsed time and gets the same phase, so the pair never advances twice.
 * A long gap means playback was paused or buffering, so the phase holds
 * still instead of leaping on resume.
 */
internal class EightDRotationPhase(
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var phase = 0.0
    private var lastNano = 0L

    @Synchronized
    fun phase(rotationSeconds: Double): Double {
        val now = nanoTime()
        if (lastNano == 0L) {
            lastNano = now
            return phase
        }
        val elapsedSeconds = (now - lastNano) / 1_000_000_000.0
        lastNano = now
        if (elapsedSeconds in 0.0..MAX_GAP_SECONDS) {
            phase = (phase + elapsedSeconds / rotationSeconds) % 1.0
        }
        return phase
    }

    private companion object {
        const val MAX_GAP_SECONDS = 0.5
    }
}
