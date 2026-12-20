package com.music.bitchord.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * The filter a track rides through a Automix transition: a low-pass that can
 * close over the outgoing track, and a high-pass that can lift the low end out
 * of one side of a blend.
 *
 * ## The filter
 *
 * A topology-preserving (trapezoidal-integrator) state-variable filter, two
 * second-order sections cascaded to a 24 dB/octave Butterworth response.
 */
@UnstableApi
class TransitionFilterProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetLowPassHz: Float = OPEN_HZ

    @Volatile
    private var targetHighPassHz: Float = OFF_HZ

    private var channelCount = 0
    private var sampleRate = 0

    private var currentLowPassHz = OPEN_HZ
    private var currentHighPassHz = OFF_HZ

    /** Two integrator states per second-order section, per channel. */
    private var lowState = FloatArray(0)
    private var highState = FloatArray(0)

    private val lowA1 = FloatArray(STAGES)
    private val lowA2 = FloatArray(STAGES)
    private val lowA3 = FloatArray(STAGES)
    private val highA1 = FloatArray(STAGES)
    private val highA2 = FloatArray(STAGES)
    private val highA3 = FloatArray(STAGES)
    private val highK = FloatArray(STAGES)

    /** Whether the integrators hold anything since they were last cleared. */
    private var filterStateDirty = false

    /**
     * How far ahead of the speaker this filter is running, in media
     * microseconds; written by the sink, 0 when it has nothing to say.
     *
     * The filter runs where audio is *written*, not where it is heard, and on a
     * float route the output buffer behind it holds about four seconds — Media3
     * sizes it for 8x playback once the AudioTrack is doing the speed. A cutoff
     * set now is therefore heard seconds from now, while a fader set now is
     * heard at once. [CrossfadeController] reads this to aim each filter at the
     * point in the blend its audio will actually be played.
     */
    @Volatile
    var leadUs: Long = 0L

    /**
     * This sink's side of the Automix loop mix. Carried here, on the processor
     * that already trades roles with its player at every handoff, so the
     * controller reaches the right sink by the same route as the filters.
     */
    val loop = com.music.bitchord.playback.loopmix.LoopMixPort()

    // ---- Echo out ------------------------------------------------------------
    //
    // A feedback delay after the filters, for Advanced Automix's echo out: the
    // outgoing track's last beat keeps repeating, darker and thinner each
    // time, after its dry signal is gone. Everything here is idle — not one
    // sample touched — until [setEcho] engages it, and the ring is only ever
    // allocated at the size a transition actually asks for.

    /** Written by the controller; read once per block on the audio thread. */
    @Volatile private var echoEngaged = false
    @Volatile private var echoTargetSend = 0f
    @Volatile private var echoTargetDry = 1f
    @Volatile private var echoTargetFeedback = ECHO_FEEDBACK
    @Volatile private var echoSeconds = 0f

    /** Bumped for every new echo; the audio thread clears its ring when it sees a new one. */
    @Volatile private var echoGeneration = 0

    /** A ring allocated off the audio thread, waiting to be adopted by it. */
    @Volatile private var pendingEchoRing: FloatArray? = null

    /** The format as last configured, readable from the controller's thread for sizing the ring. */
    @Volatile private var echoFormatRate = 0
    @Volatile private var echoFormatChannels = 0

    private var echoRing = FloatArray(0)
    private var echoSeenGeneration = 0
    private var echoDelayFrames = 0
    private var echoPosition = 0
    private var echoSend = 0f
    private var echoDry = 1f
    private var echoFeedback = ECHO_FEEDBACK
    private var echoLow = FloatArray(0)
    private var echoHigh = FloatArray(0)
    private var echoLowCoefficient = 0f

    /** The echo loop's low-pass corner, settable from the rack's `FX_DELAY_LP_CUTOFF`. */
    @Volatile private var echoLowCutoffTarget = ECHO_LOW_PASS_HZ
    private var echoLowCutoffApplied = -1f

    /** Tempo used to turn the remixfx delay rate into seconds. */
    @Volatile private var beatsPerMinute = 120f
    private var echoHighCoefficient = 0f

    // ---- Rack effects --------------------------------------------------------
    //
    // Octave's style catalog automates a small FX rack per side. These fields
    // hold the effects BitChord can render without a full mixer. Every effect
    // is idle until a rack program turns it on, and none of them allocate in
    // the audio loop: buffers are built in the setters, which run on the
    // controller thread.

    @Volatile private var gaterOn = false
    @Volatile private var gaterRate = 1f
    @Volatile private var gaterDepth = 1f
    @Volatile private var gaterPulse = 0.5f
    @Volatile private var gaterNoiseLevel = 0f
    @Volatile private var gaterNoiseCutoff = 1_000f
    private var gaterPhase = 0.0
    private var gaterGain = 1f
    private var gaterNoiseState = 0f
    private var noiseSeed = 0x1234567

    @Volatile private var repeaterOn = false
    @Volatile private var repeaterRate = 1f
    @Volatile private var repeaterMix = 1f
    private var repeaterBuffer = FloatArray(0)
    private var repeaterLength = 0
    private var repeaterRead = -1
    private var repeaterWrite = 0

    @Volatile private var flangerOn = false
    @Volatile private var flangerRate = 1f
    @Volatile private var flangerMix = 0.5f
    @Volatile private var flangerFeedback = 0.3f
    @Volatile private var flangerDepth = 0.5f
    @Volatile private var flangerCenter = 0.5f
    private var flangerBuffer = FloatArray(0)
    private var flangerLength = 0
    private var flangerPosition = 0
    private var flangerPhase = 0.0

    @Volatile private var phaserOn = false
    @Volatile private var phaserRate = 1f
    @Volatile private var phaserFeedback = 0.3f
    @Volatile private var phaserMix = 0.5f
    private var phaserState = FloatArray(0)
    private var phaserFeedbackState = FloatArray(0)
    private var phaserPhase = 0.0

    /** When set, the flanger, phaser and gater LFOs restart together on the rising edge. */
    @Volatile private var lfoPhaseSync = false
    private var lfoPhaseSyncApplied = false

    @Volatile private var reverbOn = false
    @Volatile private var reverbTime = 0.5f
    @Volatile private var reverbSend = 0.5f
    @Volatile private var reverbDry = 1f
    @Volatile private var reverbWet = 0.5f
    @Volatile private var reverbDamping = 0.2f
    @Volatile private var reverbPreDelaySeconds = 0f
    private var reverbPreDelay = FloatArray(0)
    private var reverbPreDelayIndex = 0
    private var reverbComb = Array(0) { FloatArray(0) }
    private var reverbCombIndex = IntArray(0)
    private var reverbCombLow = FloatArray(0)
    private var reverbAllpass = Array(0) { FloatArray(0) }
    private var reverbAllpassIndex = IntArray(0)

    /**
     * Aims the filter. [lowPassHz] at or above [OPEN_HZ] and [highPassHz] at or
     * below [OFF_HZ] mean "not filtering", which is the state this returns to
     * between transitions.
     */
    fun setCutoffs(lowPassHz: Float, highPassHz: Float) {
        targetLowPassHz = lowPassHz.coerceIn(MIN_HZ, OPEN_HZ)
        targetHighPassHz = highPassHz.coerceIn(OFF_HZ, MAX_HIGH_PASS_HZ)
    }

    /** Parks both filters. Glided, not snapped. */
    fun open() = setCutoffs(OPEN_HZ, OFF_HZ)

    /** Whether the feedback delay is currently adding wet signal. */
    val isEchoing: Boolean get() = echoEngaged

    val isFiltering: Boolean
        get() = targetLowPassHz < OPEN_HZ || targetHighPassHz > OFF_HZ ||
            currentLowPassHz < OPEN_HZ - SETTLED_HZ || currentHighPassHz > OFF_HZ + SETTLED_HZ

    /**
     * Engages the echo out, or moves it: [delaySeconds] between repeats, [send]
     * how much of the signal is fed into the delay, [dry] how much of it is
     * passed through. Both glide across the next block rather than stepping.
     *
     * A new [delaySeconds] starts a new echo. The ring for it is allocated
     * here, on the caller's thread, and only when the one already held is too
     * small — so the audio thread never allocates, and a phone that never
     * hears an echo out never holds one.
     */
    fun setEcho(delaySeconds: Float, send: Float, dry: Float, feedback: Float = ECHO_FEEDBACK) {
        if (delaySeconds != echoSeconds || !echoEngaged) {
            val frames = (delaySeconds.coerceIn(0f, MAX_ECHO_SECONDS) * echoFormatRate).toInt()
            val needed = frames * echoFormatChannels
            if (needed > echoRing.size) pendingEchoRing = FloatArray(needed)
            echoSeconds = delaySeconds
            echoGeneration++
        }
        echoTargetSend = send.coerceIn(0f, 1f)
        echoTargetDry = dry.coerceIn(0f, 1f)
        echoTargetFeedback = feedback.coerceIn(0f, 0.95f)
        echoEngaged = true
    }

    /**
     * Drops the echo and puts the dry signal back. For the end of a
     * transition, when the track it belonged to is gone or going: a tail
     * still ringing is cut, not faded.
     */
    fun parkEcho() {
        echoEngaged = false
        echoTargetSend = 0f
        echoTargetDry = 1f
    }

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        val requiredSize = channelCount * STAGES * 2
        if (lowState.size != requiredSize) {
            lowState = FloatArray(requiredSize)
            highState = FloatArray(requiredSize)
        }
        currentLowPassHz = targetLowPassHz
        currentHighPassHz = targetHighPassHz
        if (echoLow.size != channelCount) {
            echoLow = FloatArray(channelCount)
            echoHigh = FloatArray(channelCount)
        }
        echoLowCoefficient = onePole(echoLowCutoffTarget, sampleRate)
        echoLowCutoffApplied = echoLowCutoffTarget
        echoHighCoefficient = onePole(ECHO_HIGH_PASS_HZ, sampleRate)
        // A new format invalidates the ring's length in frames.
        echoFormatRate = sampleRate
        echoFormatChannels = channelCount
        echoSeenGeneration = echoGeneration - 1
        // Buffers are built here, off the audio thread, so the effects never
        // allocate while processing.
        if (repeaterOn) ensureRepeater()
        if (flangerOn) ensureFlanger()
        if (phaserOn) ensurePhaser()
        if (reverbOn) ensureReverb()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        val frameCount = block.frameCount
        if (frameCount == 0 || channelCount < 1 || sampleRate <= 0) return
        // LFO_PHASE_SYNC: restart every modulator together on the rising edge.
        if (lfoPhaseSync) {
            if (!lfoPhaseSyncApplied) {
                flangerPhase = 0.0
                phaserPhase = 0.0
                gaterPhase = 0.0
                lfoPhaseSyncApplied = true
            }
        } else {
            lfoPhaseSyncApplied = false
        }

        filter(block, frameCount)
        if (echoEngaged) echo(block, frameCount)
        repeater(block, frameCount)
        flanger(block, frameCount)
        phaser(block, frameCount)
        reverb(block, frameCount)
        gater(block, frameCount)
    }

    private fun filter(block: AudioBlock, frameCount: Int) {
        val targetLow = targetLowPassHz
        val targetHigh = targetHighPassHz
        val parked = targetLow >= OPEN_HZ && targetHigh <= OFF_HZ &&
            currentLowPassHz >= OPEN_HZ - SETTLED_HZ && currentHighPassHz <= OFF_HZ + SETTLED_HZ
        if (parked) {
            clearStateIfNeeded()
            return
        }
        filterStateDirty = true

        var remaining = frameCount
        var frameOffset = 0
        while (remaining > 0) {
            val subBlock = min(remaining, GLIDE_FRAMES)
            currentLowPassHz = glide(currentLowPassHz, targetLow)
            currentHighPassHz = glide(currentHighPassHz, targetHigh)
            val lowOn = currentLowPassHz < OPEN_HZ - SETTLED_HZ
            val highOn = currentHighPassHz > OFF_HZ + SETTLED_HZ
            if (lowOn) updateLowCoefficients()
            if (highOn) updateHighCoefficients()

            for (f in 0 until subBlock) {
                val baseIdx = (frameOffset + f) * channelCount
                for (channel in 0 until channelCount) {
                    var sample = block.samples[baseIdx + channel]
                    if (lowOn) sample = lowPass(channel, sample)
                    if (highOn) sample = highPass(channel, sample)
                    // Headroom preserved: no clamping to [-1.0f, +1.0f]
                    block.samples[baseIdx + channel] = sample
                }
            }
            frameOffset += subBlock
            remaining -= subBlock
        }
    }

    /**
     * 16-bit PCM only.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) {
            Log.w(
                TAG,
                "Transition filtering inactive: encoding=${inputAudioFormat.encoding} " +
                    "channels=${inputAudioFormat.channelCount} is not 16-bit PCM",
            )
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        lowState.fill(0f)
        highState.fill(0f)
        currentLowPassHz = targetLowPassHz
        currentHighPassHz = targetHighPassHz
        // Whatever the ring holds is from before the seek; start it clean.
        echoSeenGeneration = echoGeneration - 1
        repeaterBuffer.fill(0f)
        repeaterRead = -1
        repeaterWrite = 0
        flangerBuffer.fill(0f)
        flangerPosition = 0
        phaserState.fill(0f)
        phaserFeedbackState.fill(0f)
        for (buffer in reverbComb) buffer.fill(0f)
        for (buffer in reverbAllpass) buffer.fill(0f)
        reverbCombLow.fill(0f)
        reverbPreDelay.fill(0f)
        reverbPreDelayIndex = 0
        gaterPhase = 0.0
        flangerPhase = 0.0
        phaserPhase = 0.0
    }

    override fun onReset() {
        parkEcho()
        echoSeenGeneration = echoGeneration - 1
        targetLowPassHz = OPEN_HZ
        targetHighPassHz = OFF_HZ
        lowState = FloatArray(0)
        highState = FloatArray(0)
        gaterOn = false
        gaterGain = 1f
        repeaterOn = false
        repeaterBuffer = FloatArray(0)
        repeaterLength = 0
        flangerOn = false
        flangerBuffer = FloatArray(0)
        flangerLength = 0
        phaserOn = false
        phaserState = FloatArray(0)
        reverbOn = false
        reverbComb = Array(0) { FloatArray(0) }
        reverbAllpass = Array(0) { FloatArray(0) }
        reverbPreDelay = FloatArray(0)
        reverbPreDelayIndex = 0
        lfoPhaseSync = false
        lfoPhaseSyncApplied = false
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val bytesPerFrame = BYTES_PER_SAMPLE * channelCount
        if (bytesPerFrame == 0) return
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * bytesPerFrame)

        val targetLow = targetLowPassHz
        val targetHigh = targetHighPassHz
        val parked = targetLow >= OPEN_HZ && targetHigh <= OFF_HZ &&
            currentLowPassHz >= OPEN_HZ - SETTLED_HZ && currentHighPassHz <= OFF_HZ + SETTLED_HZ
        if (parked) {
            clearStateIfNeeded()
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }
        filterStateDirty = true

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f
        var remaining = frameCount
        while (remaining > 0) {
            val subBlock = min(remaining, GLIDE_FRAMES)
            currentLowPassHz = glide(currentLowPassHz, targetLow)
            currentHighPassHz = glide(currentHighPassHz, targetHigh)
            val lowOn = currentLowPassHz < OPEN_HZ - SETTLED_HZ
            val highOn = currentHighPassHz > OFF_HZ + SETTLED_HZ
            if (lowOn) updateLowCoefficients()
            if (highOn) updateHighCoefficients()

            repeat(subBlock) {
                for (channel in 0 until channelCount) {
                    var sample = inputBuffer.short.toFloat() * invScale
                    if (lowOn) sample = lowPass(channel, sample)
                    if (highOn) sample = highPass(channel, sample)
                    outputBuffer.putShort(PcmBoundary.clamp16FromFloat(sample))
                }
            }
            remaining -= subBlock
        }
        outputBuffer.flip()
    }

    /**
     * Forgets the integrators once the filter parks.
     *
     * Parking skips the filter without running it, so whatever the integrators
     * held when the last transition ended would otherwise sit there until the
     * next one — minutes later — and be the first thing that transition's
     * filter output: a step of stale signal at the head of the blend, heard as
     * a click. Zeroed state is a filter at rest, which is what an unused one is.
     */
    private fun clearStateIfNeeded() {
        if (!filterStateDirty) return
        lowState.fill(0f)
        highState.fill(0f)
        filterStateDirty = false
    }

    // ---- Echo ----------------------------------------------------------------

    /**
     * Runs the echo over [block] in place: the input goes out at [echoDry] and
     * into the ring at [echoSend], and what comes back round is added at
     * [ECHO_WET] and fed in again at [ECHO_FEEDBACK] through a one-pole
     * low-pass and high-pass. Those two are what make each repeat darker and
     * thinner than the last — a tape echo, not a copy machine — and keep the
     * low end from piling up in the loop.
     *
     * One read, one write and two one-pole filters per sample, with the send
     * and dry gains ramped linearly across the block so a 30ms control tick is
     * never heard as a step.
     */
    private fun echo(block: AudioBlock, frameCount: Int) {
        if (echoSeenGeneration != echoGeneration) startEcho()
        val channels = channelCount
        val delay = echoDelayFrames
        val ring = echoRing
        val samples = block.samples
        if (echoLowCutoffApplied != echoLowCutoffTarget) {
            echoLowCoefficient = onePole(echoLowCutoffTarget, sampleRate)
            echoLowCutoffApplied = echoLowCutoffTarget
        }
        val targetSend = echoTargetSend
        val targetDry = echoTargetDry
        val targetFeedback = echoTargetFeedback
        val sendStep = (targetSend - echoSend) / frameCount
        val dryStep = (targetDry - echoDry) / frameCount
        val feedbackStep = (targetFeedback - echoFeedback) / frameCount
        var send = echoSend
        var dry = echoDry
        var feedback = echoFeedback
        if (delay <= 0) {
            // No ring to run: honour the dry gain alone, so the track still leaves.
            for (f in 0 until frameCount) {
                dry += dryStep
                val base = f * channels
                for (c in 0 until channels) samples[base + c] *= dry
            }
            echoSend = targetSend
            echoDry = targetDry
            echoFeedback = targetFeedback
            return
        }
        val lowCoefficient = echoLowCoefficient
        val highCoefficient = echoHighCoefficient
        val low = echoLow
        val high = echoHigh
        var position = echoPosition
        for (f in 0 until frameCount) {
            send += sendStep
            dry += dryStep
            feedback += feedbackStep
            val base = f * channels
            val ringBase = position * channels
            for (c in 0 until channels) {
                val input = samples[base + c]
                val delayed = ring[ringBase + c]
                val darker = low[c] + lowCoefficient * (delayed - low[c])
                low[c] = darker
                val rumble = high[c] + highCoefficient * (darker - high[c])
                high[c] = rumble
                ring[ringBase + c] = input * send + (darker - rumble) * feedback
                samples[base + c] = input * dry + delayed * ECHO_WET
            }
            if (++position == delay) position = 0
        }
        echoPosition = position
        echoSend = targetSend
        echoDry = targetDry
        echoFeedback = targetFeedback
    }

    /** A new echo, on the audio thread: adopt any ring waiting for it and clear what it will use. */
    private fun startEcho() {
        echoSeenGeneration = echoGeneration
        pendingEchoRing?.let {
            echoRing = it
            pendingEchoRing = null
        }
        val channels = channelCount.coerceAtLeast(1)
        echoDelayFrames = (echoSeconds * sampleRate).toInt().coerceIn(0, echoRing.size / channels)
        echoRing.fill(0f, 0, echoDelayFrames * channels)
        echoLow.fill(0f)
        echoHigh.fill(0f)
        echoPosition = 0
        echoSend = 0f
        echoDry = 1f
    }

    // ---- Rack effects --------------------------------------------------------

    /**
     * Applies one Octave rack program (parameter name to value) to this sink.
     *
     * Only keys the program actually contains are touched, so an effect the
     * style never mentions keeps whatever it had. Where BitChord's effect has
     * no equivalent control the value is ignored rather than guessed at.
     */
    fun applyRack(values: Map<String, Double>) {
        fun on(key: String) = (values[key] ?: 0.0) > 0.5

        if (values.containsKey("GATER_ON")) {
            setGater(
                on = on("GATER_ON"),
                rate = (values["GATER_RATE"] ?: 1.0).toFloat(),
                depth = (values["GATER_DEPTH"] ?: 1.0).toFloat(),
                pulseWidth = (values["GATER_PW"] ?: 0.5).toFloat(),
            )
        }
        values["GATER_NOISE_LEVEL"]?.let { gaterNoiseLevel = it.coerceIn(0.0, 1.0).toFloat() }
        values["GATER_NOISE_CUTOFF"]?.let { gaterNoiseCutoff = it.coerceIn(50.0, 10_000.0).toFloat() }
        values["LFO_PHASE_SYNC"]?.let { lfoPhaseSync = it > 0.5 }
        if (values.containsKey("REPEATER_ON")) {
            setRepeater(
                on = on("REPEATER_ON"),
                rate = (values["REPEATER_RATE"] ?: 1.0).toFloat(),
                mix = (values["REPEATER_MIX"] ?: 1.0).toFloat(),
            )
        }
        if (values.containsKey("FLANGER_ON")) {
            setFlanger(
                on = on("FLANGER_ON"),
                rate = (values["FLANGER_RATE"] ?: 1.0).toFloat(),
                mix = (values["FLANGER_MIX"] ?: 0.5).toFloat(),
                feedback = (values["FLANGER_FEEDBACK"] ?: 0.3).toFloat(),
                depth = (values["FLANGER_DEPTH"] ?: 0.5).toFloat(),
                center = (values["FLANGER_CENTER"] ?: 0.5).toFloat(),
            )
        }
        if (values.containsKey("PHASER_ON")) {
            setPhaser(
                on = on("PHASER_ON"),
                rate = (values["PHASER_RATE"] ?: 1.0).toFloat(),
                feedback = (values["PHASER_FEEDBACK"] ?: 0.3).toFloat(),
                mix = (values["PHASER_MIX"] ?: 0.5).toFloat(),
            )
        }
        // The reverb network's own controls, independent of its on switch.
        values["FX_REVERB_HF_DECAY"]?.let {
            reverbDamping = ((1.0 - (it / 6.0).coerceIn(0.0, 1.0)) * 0.5).toFloat()
        }
        values["FX_REVERB_LF_DECAY"]?.let {
            reverbTime = max(reverbTime, (it / 5.0).coerceIn(0.0, 1.0).toFloat())
        }
        values["FX_REVERB_MIN_DELAY"]?.let {
            reverbPreDelaySeconds = it.coerceIn(0.0, MAX_REVERB_PRE_DELAY.toDouble()).toFloat()
            ensureReverbPreDelay()
        }
        if (values.containsKey("REVERB_ON")) {
            // FX_REVERB_DRY_WET is a percentage; when present it scales the
            // send-mixer reverb's dry and wet legs.
            val dryWet = values["FX_REVERB_DRY_WET"]?.let { (it / 100.0).coerceIn(0.0, 1.0) }
            setReverb(
                on = on("REVERB_ON"),
                time = (values["REVERB_TIME"] ?: 0.5).toFloat(),
                send = (values["REVERB_SEND"] ?: 0.5).toFloat(),
                dry = ((values["REVERB_DRY"] ?: 1.0) * (dryWet?.let { 1.0 - it } ?: 1.0)).toFloat(),
                wet = ((values["REVERB_WET"] ?: 0.5) * (dryWet ?: 1.0)).toFloat(),
            )
        }
        if (values.containsKey("BEATS_PER_MINUTE")) {
            beatsPerMinute = (values["BEATS_PER_MINUTE"] ?: 120.0).coerceIn(20.0, 300.0).toFloat()
        }
        if (values.containsKey("FX_DELAY_LP_CUTOFF")) {
            echoLowCutoffTarget = (values["FX_DELAY_LP_CUTOFF"] ?: ECHO_LOW_PASS_HZ.toDouble())
                .coerceIn(200.0, 20_000.0).toFloat()
        }
        if (values.containsKey("FX_DELAY_TIME")) {
            val wet = (values["FX_MIXER_WET"] ?: 0.0) * (values["SEND_MIXER_GAIN"] ?: 1.0)
            // FX_DELAY_DRY_WET (0..1) pulls the dry leg down as the echo is
            // asked to dominate.
            val dryWet = values["FX_DELAY_DRY_WET"]?.coerceIn(0.0, 1.0) ?: 0.0
            setEcho(
                delaySeconds = (values["FX_DELAY_TIME"] ?: 0.0).toFloat(),
                send = wet.coerceIn(0.0, 1.0).toFloat(),
                dry = ((values["FX_MIXER_DRY"] ?: 1.0).coerceIn(0.0, 1.0) * (1.0 - dryWet)).toFloat(),
                feedback = ((values["FX_DELAY_FEEDBACK"] ?: 40.0) / 100.0)
                    .coerceIn(0.0, 0.95).toFloat(),
            )
        }
        // The remixfx delay rack: its rate is a division of one beat, so the
        // tempo map in the same program sets the delay time.
        if (values.keys.any { it in REMIX_DELAY_KEYS }) {
            val level = (values["DELAY_LEVEL"] ?: 0.0).coerceIn(0.0, 1.0)
            if (on("DELAY_ON") && level > 0.001) {
                val rate = (values["DELAY_RATE"] ?: 10.0).coerceAtLeast(0.25)
                val seconds = ((60.0 / beatsPerMinute) / rate).coerceIn(0.02, MAX_ECHO_SECONDS.toDouble())
                setEcho(
                    delaySeconds = seconds.toFloat(),
                    send = level.toFloat(),
                    dry = 1f,
                    feedback = (values["DELAY_FEEDBACK"] ?: 0.4).coerceIn(0.0, 0.95).toFloat(),
                )
            }
        }
        // LFO_PHASE_SYNC is not implemented: the flanger, phaser and gater
        // LFOs are free-running, and the processor has no shared musical clock
        // to reset them against.
    }

    private fun setGater(on: Boolean, rate: Float, depth: Float, pulseWidth: Float) {
        gaterOn = on
        gaterRate = rate.coerceIn(0.05f, 30f)
        gaterDepth = depth.coerceIn(0f, 1f)
        gaterPulse = pulseWidth.coerceIn(0.05f, 0.95f)
    }

    private fun setRepeater(on: Boolean, rate: Float, mix: Float) {
        repeaterOn = on
        repeaterRate = rate.coerceIn(0.25f, 8f)
        repeaterMix = mix.coerceIn(0f, 1f)
        if (on) ensureRepeater()
    }

    private fun ensureRepeater() {
        if (sampleRate <= 0 || channelCount <= 0) return
        val length = (sampleRate / repeaterRate).toInt().coerceIn(MIN_REPEATER_FRAMES, sampleRate * 2)
        if (length == repeaterLength && repeaterBuffer.isNotEmpty()) return
        repeaterBuffer = FloatArray(length * channelCount)
        repeaterLength = length
        repeaterRead = -1
        repeaterWrite = 0
    }

    private fun setFlanger(on: Boolean, rate: Float, mix: Float, feedback: Float, depth: Float, center: Float) {
        flangerOn = on
        flangerRate = rate.coerceIn(0.05f, 10f)
        flangerMix = mix.coerceIn(0f, 1f)
        flangerFeedback = feedback.coerceIn(0f, 0.9f)
        flangerDepth = depth.coerceIn(0f, 1f)
        flangerCenter = center.coerceIn(0f, 1f)
        if (on) ensureFlanger()
    }

    private fun ensureFlanger() {
        if (sampleRate <= 0 || channelCount <= 0) return
        val length = (sampleRate * 0.03f).toInt().coerceAtLeast(64)
        if (length == flangerLength && flangerBuffer.isNotEmpty()) return
        flangerBuffer = FloatArray(length * channelCount)
        flangerLength = length
        flangerPosition = 0
    }

    private fun setPhaser(on: Boolean, rate: Float, feedback: Float, mix: Float) {
        phaserOn = on
        phaserRate = rate.coerceIn(0.05f, 10f)
        phaserFeedback = feedback.coerceIn(0f, 0.9f)
        phaserMix = mix.coerceIn(0f, 1f)
        if (on) ensurePhaser()
    }

    private fun ensurePhaser() {
        if (channelCount <= 0) return
        val needed = channelCount * PHASER_STAGES * 2
        if (phaserState.size != needed) {
            phaserState = FloatArray(needed)
            phaserFeedbackState = FloatArray(channelCount)
        }
    }

    private fun setReverb(on: Boolean, time: Float, send: Float, dry: Float, wet: Float) {
        reverbOn = on
        reverbTime = time.coerceIn(0f, 1f)
        reverbSend = send.coerceIn(0f, 2f)
        reverbDry = dry.coerceIn(0f, 1f)
        reverbWet = wet.coerceIn(0f, 2f)
        if (on) ensureReverb()
    }

    private fun ensureReverb() {
        if (sampleRate <= 0 || channelCount <= 0) return
        val scale = sampleRate / 44_100.0
        if (reverbComb.size != channelCount * COMB_COUNT || reverbComb[0].isEmpty()) {
            reverbComb = Array(channelCount * COMB_COUNT) { index ->
                FloatArray(((COMB_TUNING[index % COMB_COUNT] + (index / COMB_COUNT) * COMB_SPREAD) * scale).toInt())
            }
            reverbCombIndex = IntArray(channelCount * COMB_COUNT)
            reverbCombLow = FloatArray(channelCount * COMB_COUNT)
            reverbAllpass = Array(channelCount * ALLPASS_COUNT) { index ->
                FloatArray(((ALLPASS_TUNING[index % ALLPASS_COUNT] + (index / ALLPASS_COUNT) * COMB_SPREAD) * scale).toInt())
            }
            reverbAllpassIndex = IntArray(channelCount * ALLPASS_COUNT)
        }
        ensureReverbPreDelay()
    }

    private fun ensureReverbPreDelay() {
        if (sampleRate <= 0 || channelCount <= 0) return
        val frames = (reverbPreDelaySeconds * sampleRate).toInt().coerceIn(0, (sampleRate * MAX_REVERB_PRE_DELAY).toInt())
        val needed = frames * channelCount
        if (needed != reverbPreDelay.size) {
            reverbPreDelay = FloatArray(needed)
            reverbPreDelayIndex = 0
        }
    }

    private fun gater(block: AudioBlock, frameCount: Int) {
        if (!gaterOn && gaterGain >= 0.999f && gaterNoiseLevel <= 0f) return
        val step = (gaterRate / sampleRate).toDouble()
        val channels = channelCount
        val noiseCoefficient = if (sampleRate > 0) onePole(gaterNoiseCutoff, sampleRate) else 0f
        for (frame in 0 until frameCount) {
            val open = if (gaterOn && gaterPhase < gaterPulse) 1f else 0f
            val target = 1f - gaterDepth * (1f - open)
            gaterGain += 0.02f * (target - gaterGain)
            gaterPhase += step
            if (gaterPhase >= 1.0) gaterPhase -= 1.0

            // A deterministic white noise, low-passed, mixed in behind the gate.
            noiseSeed = noiseSeed * 1_664_525 + 1_013_904_223
            val white = ((noiseSeed ushr 8) and 0xFFFF) / 32_768f - 1f
            gaterNoiseState += noiseCoefficient * (white - gaterNoiseState)
            val noise = gaterNoiseState * gaterNoiseLevel

            val base = frame * channels
            for (channel in 0 until channels) {
                block.samples[base + channel] = (block.samples[base + channel] + noise) * gaterGain
            }
        }
    }

    private fun repeater(block: AudioBlock, frameCount: Int) {
        if (!repeaterOn || repeaterLength <= 0) return
        val channels = channelCount
        val buffer = repeaterBuffer
        val mix = repeaterMix
        for (frame in 0 until frameCount) {
            val base = frame * channels
            if (repeaterRead >= 0) {
                // Repeating the captured chunk.
                for (channel in 0 until channels) {
                    val input = block.samples[base + channel]
                    val wet = buffer[repeaterRead * channels + channel]
                    block.samples[base + channel] = input * (1f - mix) + wet * mix
                }
                repeaterRead++
                if (repeaterRead >= repeaterLength) {
                    repeaterRead = -1
                    repeaterWrite = 0
                }
            } else {
                // Capturing the next chunk; it plays through as it is stored.
                for (channel in 0 until channels) {
                    buffer[repeaterWrite * channels + channel] = block.samples[base + channel]
                }
                repeaterWrite++
                if (repeaterWrite >= repeaterLength) {
                    repeaterRead = 0
                    repeaterWrite = 0
                }
            }
        }
    }

    private fun flanger(block: AudioBlock, frameCount: Int) {
        if (!flangerOn || flangerLength <= 0) return
        val channels = channelCount
        val step = (flangerRate / sampleRate).toDouble()
        val baseDelayMs = 2.0 + flangerCenter * 6.0
        val depthMs = flangerDepth * 5.0
        for (frame in 0 until frameCount) {
            val lfo = 0.5 + 0.5 * kotlin.math.sin(2.0 * Math.PI * flangerPhase)
            val delay = ((baseDelayMs + depthMs * lfo) * sampleRate / 1000.0).toInt()
                .coerceIn(1, flangerLength - 1)
            var read = flangerPosition - delay
            if (read < 0) read += flangerLength
            val base = frame * channels
            for (channel in 0 until channels) {
                val writeIndex = flangerPosition * channels + channel
                val readIndex = read * channels + channel
                val input = block.samples[base + channel]
                val delayed = flangerBuffer[readIndex]
                flangerBuffer[writeIndex] = input + delayed * flangerFeedback
                block.samples[base + channel] = input * (1f - flangerMix) + delayed * flangerMix
            }
            flangerPosition++
            if (flangerPosition >= flangerLength) flangerPosition = 0
            flangerPhase += step
            if (flangerPhase >= 1.0) flangerPhase -= 1.0
        }
    }

    private fun phaser(block: AudioBlock, frameCount: Int) {
        if (!phaserOn || phaserState.isEmpty()) return
        val channels = channelCount
        val step = (phaserRate / sampleRate).toDouble()
        for (frame in 0 until frameCount) {
            val lfo = 0.5 + 0.5 * kotlin.math.sin(2.0 * Math.PI * phaserPhase)
            // Stay well below Nyquist: the all-pass coefficient goes unstable
            // as the corner approaches it.
            val frequency = (300.0 + 1500.0 * lfo).coerceAtMost(sampleRate * 0.4)
            val tangent = kotlin.math.tan(Math.PI * frequency / sampleRate)
            val coefficient = ((1.0 - tangent) / (1.0 + tangent))
                .coerceIn(-0.95, 0.95).toFloat()
            val base = frame * channels
            for (channel in 0 until channels) {
                var value = block.samples[base + channel] +
                    phaserFeedbackState[channel] * phaserFeedback
                val input = value
                for (stage in 0 until PHASER_STAGES) {
                    val index = (channel * PHASER_STAGES + stage) * 2
                    val previousIn = phaserState[index]
                    val previousOut = phaserState[index + 1]
                    val output = coefficient * value + previousIn - coefficient * previousOut
                    phaserState[index] = value
                    phaserState[index + 1] = output
                    value = output
                }
                phaserFeedbackState[channel] = value
                block.samples[base + channel] = input * (1f - phaserMix) + value * phaserMix
            }
            phaserPhase += step
            if (phaserPhase >= 1.0) phaserPhase -= 1.0
        }
    }

    private fun reverb(block: AudioBlock, frameCount: Int) {
        if (!reverbOn || reverbComb.isEmpty()) return
        val channels = channelCount
        val feedback = 0.70f + 0.28f * reverbTime
        val damping = reverbDamping.coerceIn(0f, 0.95f)
        val preDelay = reverbPreDelay
        val preDelayFrames = if (channels > 0) preDelay.size / channels else 0
        for (frame in 0 until frameCount) {
            val base = frame * channels
            for (channel in 0 until channels) {
                val dry = block.samples[base + channel]
                // A pre-delay ring in front of the network, when the rack asks for one.
                val input = if (preDelayFrames > 0) {
                    val index = reverbPreDelayIndex * channels + channel
                    val delayed = preDelay[index]
                    preDelay[index] = dry
                    delayed
                } else {
                    dry
                }
                var wet = 0f
                for (comb in 0 until COMB_COUNT) {
                    val index = channel * COMB_COUNT + comb
                    val buffer = reverbComb[index]
                    val position = reverbCombIndex[index]
                    val delayed = buffer[position]
                    reverbCombLow[index] = delayed * (1f - damping) + reverbCombLow[index] * damping
                    buffer[position] = input * reverbSend + reverbCombLow[index] * feedback
                    reverbCombIndex[index] = (position + 1) % buffer.size
                    wet += delayed
                }
                var value = wet / COMB_COUNT
                for (allpass in 0 until ALLPASS_COUNT) {
                    val index = channel * ALLPASS_COUNT + allpass
                    val buffer = reverbAllpass[index]
                    val position = reverbAllpassIndex[index]
                    val buffered = buffer[position]
                    val output = -value + buffered
                    buffer[position] = value + buffered * 0.5f
                    reverbAllpassIndex[index] = (position + 1) % buffer.size
                    value = output
                }
                block.samples[base + channel] = dry * reverbDry + value * reverbWet
            }
            if (preDelayFrames > 0) {
                reverbPreDelayIndex = (reverbPreDelayIndex + 1) % preDelayFrames
            }
        }
    }

    // ---- Filter ------------------------------------------------------------

    private fun glide(current: Float, target: Float): Float {
        val from = ln(current.coerceAtLeast(MIN_HZ))
        val to = ln(target.coerceAtLeast(MIN_HZ))
        return exp(from + (to - from) * GLIDE_RATE)
    }

    private fun usableCutoff(hz: Float): Float =
        hz.coerceIn(MIN_HZ, sampleRate * MAX_CUTOFF_FRACTION)

    private fun updateLowCoefficients() {
        if (sampleRate <= 0) return
        val g = tan(Math.PI * usableCutoff(currentLowPassHz) / sampleRate).toFloat()
        for (stage in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[stage]
            val a1 = 1f / (1f + g * (g + k))
            lowA1[stage] = a1
            lowA2[stage] = g * a1
            lowA3[stage] = g * (g * a1)
        }
    }

    private fun updateHighCoefficients() {
        if (sampleRate <= 0) return
        val g = tan(Math.PI * usableCutoff(currentHighPassHz) / sampleRate).toFloat()
        for (stage in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[stage]
            val a1 = 1f / (1f + g * (g + k))
            highA1[stage] = a1
            highA2[stage] = g * a1
            highA3[stage] = g * (g * a1)
            highK[stage] = k
        }
    }

    private fun lowPass(channel: Int, input: Float): Float {
        var value = input
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = lowState[i]
            val ic2 = lowState[i + 1]
            val v3 = value - ic2
            val v1 = lowA1[stage] * ic1 + lowA2[stage] * v3
            val v2 = ic2 + lowA2[stage] * ic1 + lowA3[stage] * v3
            lowState[i] = 2f * v1 - ic1
            lowState[i + 1] = 2f * v2 - ic2
            value = v2
        }
        return value
    }

    private fun highPass(channel: Int, input: Float): Float {
        var value = input
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = highState[i]
            val ic2 = highState[i + 1]
            val v3 = value - ic2
            val v1 = highA1[stage] * ic1 + highA2[stage] * v3
            val v2 = ic2 + highA2[stage] * ic1 + highA3[stage] * v3
            highState[i] = 2f * v1 - ic1
            highState[i + 1] = 2f * v2 - ic2
            value -= highK[stage] * v1 + v2
        }
        return value
    }

    companion object {
        private const val TAG = "BitChordTransitionFilter"

        /** A low-pass at or above this is doing nothing audible, so it counts as off. */
        const val OPEN_HZ = 20_000f

        /** A high-pass at or below this is doing nothing audible, so it counts as off. */
        const val OFF_HZ = 20f

        /** Nothing musical wants the low end lifted above this, and a typo shouldn't be able to. */
        const val MAX_HIGH_PASS_HZ = 2_000f

        private const val MIN_HZ = 10f
        private const val BYTES_PER_SAMPLE = 2

        /** Two cascaded second-order sections: 24 dB/octave, the usual DJ-filter slope. */
        private const val STAGES = 2

        /** Section Qs for a maximally flat (Butterworth) fourth-order response. */
        private val BUTTERWORTH_Q = floatArrayOf(0.54120f, 1.30656f)

        /** Frames between coefficient updates. ~1.5 ms at 44.1 kHz. */
        private const val GLIDE_FRAMES = 64

        /** Per-sub-block glide fraction. ~30 ms time constant, just under one fade tick. */
        private const val GLIDE_RATE = 0.05f

        /** How close to a parked value counts as parked, so a glide terminates. */
        private const val SETTLED_HZ = 1f

        /** Keeps `tan` away from its pole at Nyquist. */
        private const val MAX_CUTOFF_FRACTION = 0.45f

        /**
         * Echo feedback: each repeat at 40% of the one before, so
         * [com.music.bitchord.playback.smart.ECHO_REPEATS] of them take it to
         * about -40 dB — the tail the planner reserves room for. Kept short on
         * purpose: a long run of repeats over the incoming song was heard as
         * the outgoing one glitching.
         */
        private const val ECHO_FEEDBACK = 0.4f

        /** How loud the repeats come back against the dry signal they echo. */
        private const val ECHO_WET = 0.5f

        /** Corners of the loop's one-pole filters: each repeat loses air above and rumble below. */
        private const val ECHO_LOW_PASS_HZ = 3_500f
        private const val ECHO_HIGH_PASS_HZ = 250f

        /** Mirrors [com.music.bitchord.playback.smart.MAX_ECHO_SECONDS]; bounds the ring. */
        private const val MAX_ECHO_SECONDS = 1f

        /** Shortest repeater chunk, in frames, so a high rate cannot allocate a one-sample loop. */
        private const val MIN_REPEATER_FRAMES = 256

        /** The remixfx delay program's parameters, which share the echo ring. */
        private val REMIX_DELAY_KEYS = setOf("DELAY_ON", "DELAY_RATE", "DELAY_LEVEL", "DELAY_FEEDBACK")

        /** The longest reverb pre-delay kept, in seconds; bounds the ring. */
        private const val MAX_REVERB_PRE_DELAY = 0.25f

        /** All-pass stages in the phaser. */
        private const val PHASER_STAGES = 4

        /** Freeverb-style reverb: parallel combs into series all-passes. */
        private const val COMB_COUNT = 8
        private const val ALLPASS_COUNT = 4
        private const val COMB_SPREAD = 23
        private val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        private val ALLPASS_TUNING = intArrayOf(556, 441, 341, 225)

        /** The coefficient of a one-pole smoother with its corner at [hz]. */
        private fun onePole(hz: Float, sampleRate: Int): Float =
            if (sampleRate <= 0) 0f else (1.0 - exp(-2.0 * Math.PI * hz / sampleRate)).toFloat()
    }
}

/**
 * The two filters a transition rides: one over the track arriving, one over the
 * track leaving.
 *
 * An interface rather than the processors themselves so [CrossfadeController]
 * stays testable without an audio sink, and so it never has to know that
 * "incoming" and "outgoing" are two different ExoPlayers whose roles swap at the
 * lap.
 */
interface TransitionFilters {
    /** The track fading up — the session player, once the lap has handed the queue over. */
    fun incoming(lowPassHz: Float, highPassHz: Float)

    /** The track fading out — the ghost player. */
    fun outgoing(lowPassHz: Float, highPassHz: Float)

    /**
     * How far ahead of the speaker each side's filter is running, in that
     * track's media milliseconds — see [TransitionFilterProcessor.leadUs].
     * Zero, the default, means "applied as it is heard".
     */
    fun incomingLeadMs(): Long = 0L
    fun outgoingLeadMs(): Long = 0L

    /** Echo out on each side's sink — see [TransitionFilterProcessor.setEcho]. */
    fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit
    fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit

    /**
     * Applies an Octave rack program to each side's sink — see
     * [TransitionFilterProcessor.applyRack].
     */
    fun incomingRack(values: Map<String, Double>) = Unit
    fun outgoingRack(values: Map<String, Double>) = Unit

    /** Drops any echo on either sink. Called whenever a transition ends, however it ended. */
    fun parkEchoes() = Unit

    /** Parks both. Called whenever a transition ends, however it ended. */
    fun open() {
        incoming(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
        outgoing(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
    }

    /** For callers with no audio sink to filter — tests, and the default wiring. */
    object None : TransitionFilters {
        override fun incoming(lowPassHz: Float, highPassHz: Float) = Unit
        override fun outgoing(lowPassHz: Float, highPassHz: Float) = Unit
    }
}
