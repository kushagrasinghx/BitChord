package com.music.bitchord.playback.audio

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.music.bitchord.BuildConfig
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.loopmix.LoopMixPort
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Precision audio sink intercepting decoder PCM buffers before Media3's internal
 * processing pipeline can bypass BitChord's custom DSP chain.
 *
 * Architecture:
 * - In Precision Mode (for all supported linear PCM sources):
 *   decoder PCM -> PcmBoundary.decode -> AudioBlock (Float32) -> DspChain (Spatial -> EQ -> Transition)
 *   -> PcmBoundary.encode -> delegate [DefaultAudioSink].
 *   Internal DSP precision and AudioTrack output precision are independent:
 *   - Float-capable route ([enableFloatOutput] is true and the delegate opens float natively):
 *     encodes to Float32 PCM -> delegate [DefaultAudioSink] (configured for Float32).
 *   - PCM16-only route ([enableFloatOutput] is false or unsupported by route/hardware):
 *     encodes to PCM16 -> delegate [DefaultAudioSink] (configured for PCM16).
 *
 *   Downstream, custom processors are excluded from [DefaultAudioSink]'s internal processor chain,
 *   guaranteeing ZERO duplicate processing, while SilenceSkipping and Sonic processors remain functional.
 *
 * - In Fallback/Legacy Mode (for non-linear PCM sources — a passthrough or offload
 *   bitstream): decoder buffers pass straight through to [DefaultAudioSink]. Nothing
 *   here can process a compressed stream, and nothing here pretends to.
 *
 * ## Output encoding
 *
 * [DefaultAudioSink] has exactly two linear-PCM output encodings: float, and 16-bit.
 * Its `configure` puts `ToInt16PcmAudioProcessor` in the chain for every input
 * encoding whenever float output is off, and `ToFloatPcmAudioProcessor` when it is
 * on. There is no 24-bit or 32-bit AudioTrack path through it, so asking for one
 * gets a silent downconvert rather than what was asked for — which is why
 * [resolveTargetEncoding] only ever answers float or 16-bit, however high-res the
 * route claims to be.
 *
 * Float is checked with [AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY] rather than
 * `supportsFormat`, which is too weak to be a gate: with float output disabled,
 * `getFormatSupport` rewrites a float format to 16-bit and still answers
 * SUPPORTED_WITH_TRANSCODING, so `supportsFormat` says "yes" about a track it is
 * going to downconvert.
 *
 * Threading & Buffer Contract:
 * - Steady-state execution avoids heap allocations by reusing an audio-thread-owned [AudioBlock]
 *   and a native-order [outputByteBuffer].
 * - Partial delegate consumption is fully supported: when [delegate] returns false, the exact same
 *   [outputByteBuffer] instance is retained and drained on subsequent ticks before accepting new input.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PrecisionAudioSink(
    private val delegate: AudioSink,
    val dspChain: DspChain,
    private val enableFloatOutput: Boolean,
    private val preferredOutputEncodingProvider: ((Format) -> PcmEncoding?)? = null,
    /**
     * Whether this sink is the one the listener can currently hear.
     *
     * A crossfade keeps two players alive, each with its own sink, both writing
     * into the process-wide [AudioOutputStatus]. Without this the idle one wins
     * the race regularly — its `reset` publishes "not exact" over the audible
     * player's verdict, and its `configure` publishes the *next* track's format
     * as though it were the playing one. Telemetry is therefore the audible
     * sink's to write; the spare stays quiet.
     */
    private val isAudible: () -> Boolean = { true },
) : ForwardingAudioSink(delegate) {

    /** Whether the precision Float32 DSP path is currently active for the configured format. */
    var isPrecisionActive: Boolean = false
        private set

    /** The PCM encoding format of the incoming decoder buffers when precision mode is active. */
    var inputPcmEncoding: PcmEncoding? = null
        private set

    /** The target PCM encoding format written to [delegate] when precision mode is active. */
    var targetOutputEncoding: PcmEncoding? = null
        private set

    /** The format passed to the most recent [configure] invocation. */
    var activeFormat: Format? = null
        private set

    private var processCounter: Long = 0L

    /** Sample rate of the configured format, for timestamping split sub-blocks. */
    private var configuredSampleRate: Int = 0

    /** Decoder channel count (may be 1 while [audioBlock] is expanded to 2 for Split Earbud Mode). */
    private var configuredInputChannelCount: Int = 0

    private var audioBlock: AudioBlock = AudioBlock(
        channelCount = AudioBlock.DEFAULT_CHANNELS,
        capacityFrames = DEFAULT_CAPACITY_FRAMES,
    )

    private var outputByteBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    private var pendingPresentationTimeUs: Long = C.TIME_UNSET
    private var pendingAccessUnitCount: Int = 0

    /**
     * Frames already emitted from the decoder buffer currently being drained,
     * and the timestamp that identifies it.
     *
     * Kept across calls rather than per call because backpressure splits one
     * buffer over several: when the delegate refuses a sub-block, the renderer
     * hands the same partially-consumed buffer back with its *original*
     * presentation time, and a per-call counter would restart at zero and
     * re-issue a timestamp already used.
     */
    private var timestampedInputTimeUs: Long = C.TIME_UNSET
    private var framesEmittedForInput: Long = 0L

    /**
     * Whether audio has flowed since the last flush — which is what tells a
     * gapless track boundary apart from a skip. Both reach [setOutputStreamOffsetUs],
     * but only a boundary arrives mid-stream, and only there is the chain's
     * "next track" the one actually starting.
     */
    private var streaming = false

    /**
     * End of the last block the DSP chain processed, in the renderer's
     * timebase — the same one [getCurrentPositionUs] answers in, so the gap
     * between the two is how far ahead of the speaker the chain is running.
     */
    private var processedEndUs: Long = C.TIME_UNSET

    // ---- The Automix loop mix (see [LoopMixPort]) -----------------------------------------

    private val loop: LoopMixPort get() = dspChain.transition.loop

    /** The port generation this sink's loop state belongs to. */
    private var loopGeneration = -1

    /** Outgoing: writing the renderer's mix and no longer consuming the song. */
    private var loopGenerating = false
    private var loopNextFrame = 0L
    private var loopNextUs = 0L

    /** Outgoing: the renderer has been fed at least once (its decks keep state from then on). */
    private var loopRendering = false

    /** Incoming: a block has been processed since it was armed. */
    private var loopInStarted = false

    /**
     * What the delegate's timeline is ahead of the track's by, µs: silence
     * inserted adds to it, frames dropped take from it. Handed to the delegate
     * so its clock runs on without a jump, and taken back off every position
     * reported, so the player still sees the true track position.
     */
    private var delegateOffsetUs = 0L

    private val loopScratch = FloatArray(AudioBlock.DEFAULT_CAPACITY_FRAMES * 2)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        activeFormat = format

        if (shouldActivatePrecision(format)) {
            val encoding = mapToPcmEncoding(format.pcmEncoding)
            if (encoding != null) {
                val sampleRate = format.sampleRate
                val inputChannels = format.channelCount
                val expandMonoToStereo = inputChannels == 1 && dspChain.splitEarbud.isActive
                val channelCount = if (expandMonoToStereo) 2 else inputChannels

                // 1. Configure the Float32 DSP chain
                dspChain.configure(sampleRate, channelCount)

                // 2. Ensure internal buffers are sized for max frames and channel count
                ensureBuffers(channelCount)
                configuredSampleRate = sampleRate
                configuredInputChannelCount = inputChannels

                // 3. Determine target output encoding
                val floatFormat = format.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                    .setChannelCount(channelCount)
                    .build()
                val pcm16Format = format.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_16BIT)
                    .setChannelCount(channelCount)
                    .build()

                val targetEncoding = resolveTargetEncoding(
                    preferred = preferredOutputEncodingProvider?.invoke(format),
                    floatFormat = floatFormat,
                )

                // 4. Configure delegate DefaultAudioSink
                val delegateFormat = format.buildUpon()
                    .setPcmEncoding(targetEncoding.toMedia3PcmEncoding())
                    .setChannelCount(channelCount)
                    .build()

                val delegateConfig = AudioSink.AudioSinkConfig.Builder(delegateFormat)
                    .setPreferredBufferSizeOverride(audioSinkConfig.preferredBufferSizeOverride)
                    .setOutputChannelMapping(if (expandMonoToStereo) null else audioSinkConfig.outputChannelMapping)
                    .setTimeline(audioSinkConfig.timeline)
                    .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                    .build()

                try {
                    delegate.configure(delegateConfig)
                    inputPcmEncoding = encoding
                    targetOutputEncoding = targetEncoding
                    isPrecisionActive = true
                    publishLoopFormat(sampleRate, channelCount, true)
                    publishTelemetry(encoding, targetEncoding)
                    logConfig(
                        precisionActive = true,
                        inputEncoding = encoding.name,
                        sampleRate = sampleRate,
                        channelCount = channelCount,
                        targetOutputEncoding = targetEncoding.name,
                        enableFloatOutput = enableFloatOutput,
                        delegateEncoding = delegateFormat.pcmEncoding,
                    )
                    return
                } catch (e: Exception) {
                    // If the Float32 delegate config failed, try PCM16 before aborting precision
                    if (targetEncoding != PcmEncoding.PCM_16BIT) {
                        try {
                            val fallbackPcm16Config = AudioSink.AudioSinkConfig.Builder(pcm16Format)
                                .setPreferredBufferSizeOverride(audioSinkConfig.preferredBufferSizeOverride)
                                .setOutputChannelMapping(audioSinkConfig.outputChannelMapping)
                                .setTimeline(audioSinkConfig.timeline)
                                .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                                .build()
                            delegate.configure(fallbackPcm16Config)
                            inputPcmEncoding = encoding
                            targetOutputEncoding = PcmEncoding.PCM_16BIT
                            isPrecisionActive = true
                            publishLoopFormat(sampleRate, channelCount, true)
                            publishTelemetry(encoding, PcmEncoding.PCM_16BIT)
                            logConfig(
                                precisionActive = true,
                                inputEncoding = encoding.name,
                                sampleRate = sampleRate,
                                channelCount = channelCount,
                                targetOutputEncoding = PcmEncoding.PCM_16BIT.name,
                                enableFloatOutput = enableFloatOutput,
                                delegateEncoding = pcm16Format.pcmEncoding,
                            )
                            return
                        } catch (e2: Exception) {
                            // Delegate configuration failed completely; fall back safely
                        }
                    }
                    isPrecisionActive = false
                    inputPcmEncoding = null
                    targetOutputEncoding = null
                }
            }
        }

        // Fallback / legacy mode: forward configuration unchanged. A passthrough
        // or offload bitstream reaches here, in which case nothing of ours is
        // altering samples — but nothing of ours can vouch for them either, and
        // no DSP stage can run on a stream that was never decoded to PCM.
        isPrecisionActive = false
        inputPcmEncoding = null
        targetOutputEncoding = null
        configuredSampleRate = 0
        configuredInputChannelCount = 0
        publishLoopFormat(0, 0, false)
        if (isAudible()) {
            AudioOutputStatus.publishOutputExactness(
                exact = false,
                detail = "${encodingLabel(format.pcmEncoding)} is not linear PCM",
            )
            AudioOutputStatus.publishDsp(
                decoderOutputEncoding = null,
                dspFormat = "Legacy PCM",
                dspAvailable = false,
            )
        }
        delegate.configure(audioSinkConfig)
        logConfig(
            precisionActive = false,
            inputEncoding = format.pcmEncoding.toString(),
            sampleRate = format.sampleRate,
            channelCount = format.channelCount,
            targetOutputEncoding = "NONE",
            enableFloatOutput = enableFloatOutput,
            delegateEncoding = format.pcmEncoding,
        )
    }

    override fun handleBuffer(
        inputBuffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (!isPrecisionActive) {
            return delegate.handleBuffer(inputBuffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val inEncoding = inputPcmEncoding ?: return delegate.handleBuffer(
            inputBuffer,
            presentationTimeUs,
            encodedAccessUnitCount,
        )
        val outEncoding = targetOutputEncoding ?: return delegate.handleBuffer(
            inputBuffer,
            presentationTimeUs,
            encodedAccessUnitCount,
        )

        val channelCount = configuredInputChannelCount.takeIf { it > 0 } ?: audioBlock.channelCount
        val bytesPerFrame = inEncoding.bytesPerFrame(channelCount)
        if (bytesPerFrame <= 0) return true
        streaming = true

        val port = loop
        if (port.generation != loopGeneration) adoptLoopGeneration(port)
        val outArm = port.outArm
        if (outArm != null && loopGenerating) return generateLoop(outArm, outEncoding)
        val inArm = port.inArm

        // 1. Drain pending output from previous cycle if delegate had backpressure
        if (outputByteBuffer.hasRemaining()) {
            val consumed = delegate.handleBuffer(
                outputByteBuffer,
                pendingPresentationTimeUs,
                pendingAccessUnitCount,
            )
            if (!consumed || outputByteBuffer.hasRemaining()) {
                // Delegate still busy; backpressure to renderer
                return false
            }
        }

        // 2. Output buffer is drained; process available input in blocks.
        //    A decoder buffer larger than the block capacity is split, and each
        //    sub-block carries its own timestamp: handing the delegate the same
        //    presentation time for every piece makes its expected-position check
        //    drift by one block each time, and past 200ms of accumulated drift it
        //    raises UnexpectedDiscontinuityException and resyncs the clock.
        if (presentationTimeUs != timestampedInputTimeUs) {
            timestampedInputTimeUs = presentationTimeUs
            framesEmittedForInput = 0L
        }
        while (inputBuffer.remaining() >= bytesPerFrame) {
            if (inArm != null) {
                // Lining up with the deck, while this player is still silent:
                // frames dropped, or silence written in their place.
                val shift = port.pendingShift.get()
                if (shift != 0L && canShift(inArm, presentationTimeUs)) {
                    if (shift > 0) {
                        val drop = minOf(shift, (inputBuffer.remaining() / bytesPerFrame).toLong())
                        inputBuffer.position(inputBuffer.position() + (drop * bytesPerFrame).toInt())
                        framesEmittedForInput += drop
                        delegateOffsetUs -= Util.sampleCountToDurationUs(drop, configuredSampleRate)
                        port.pendingShift.addAndGet(-drop)
                        continue
                    } else {
                        val insert = minOf(-shift, audioBlock.capacityFrames.toLong()).toInt()
                        if (!writeSilence(insert, advanceTimestamp(presentationTimeUs, framesEmittedForInput), outEncoding)) {
                            return false
                        }
                        port.pendingShift.addAndGet(insert.toLong())
                        if (outputByteBuffer.hasRemaining()) return false
                        continue
                    }
                }
            }
            val availableFrames = inputBuffer.remaining() / bytesPerFrame
            if (availableFrames <= 0) break

            val framesToRead = minOf(availableFrames, audioBlock.capacityFrames)
            val decodedFrames = if (channelCount == 1 && audioBlock.channelCount == 2) {
                PcmBoundary.decodeMonoToStereo(
                    inputBuffer = inputBuffer,
                    encoding = inEncoding,
                    destinationBlock = audioBlock,
                    maxFrames = framesToRead,
                )
            } else {
                PcmBoundary.decode(
                    inputBuffer = inputBuffer,
                    encoding = inEncoding,
                    destinationBlock = audioBlock,
                    maxFrames = framesToRead,
                )
            }
            if (decodedFrames <= 0) break

            if (BuildConfig.DEBUG) {
                processCounter++
                if (processCounter == 1L || processCounter % 500L == 0L) {
                    try {
                        val count = processCounter
                        val active = isPrecisionActive
                        val inEnc = inEncoding.name
                        val outEnc = outEncoding.name
                        val frames = decodedFrames
                        Log.d(
                            TAG,
                            "handleBuffer() #$count precisionActive=$active inEnc=$inEnc outEnc=$outEnc frames=$frames",
                        )
                    } catch (_: Throwable) {
                    }
                }
            }

            val loopBlockUs = advanceTimestamp(presentationTimeUs, framesEmittedForInput)
            var tookOverHere = false
            if (outArm != null) {
                tookOverHere = spliceLoop(outArm, loopBlockUs, decodedFrames)
            } else if (inArm != null) {
                silenceUntilHandover(inArm, loopBlockUs, decodedFrames)
            }

            // Process normalized Float32 samples through custom DSP chain
            dspChain.karaoke.blockTrackUs =
                if (loopBlockUs == C.TIME_UNSET) C.TIME_UNSET else loopBlockUs - loop.streamOffsetUs
            dspChain.process(audioBlock)

            // Encode processed samples to target PCM output buffer (Float32 or PCM16)
            outputByteBuffer.clear()
            PcmBoundary.encode(
                sourceBlock = audioBlock,
                encoding = outEncoding,
                outputBuffer = outputByteBuffer,
                dither = outEncoding == PcmEncoding.PCM_16BIT && inEncoding != PcmEncoding.PCM_16BIT,
            )
            outputByteBuffer.flip()

            val blockTimeUs = advanceTimestamp(presentationTimeUs, framesEmittedForInput)
            if (blockTimeUs != C.TIME_UNSET && configuredSampleRate > 0) {
                processedEndUs = blockTimeUs + Util.sampleCountToDurationUs(decodedFrames.toLong(), configuredSampleRate)
            }
            // The access-unit count describes the whole decoder buffer, so it is
            // reported once, on the first piece of it.
            val blockAccessUnits = if (framesEmittedForInput == 0L) encodedAccessUnitCount else 0
            pendingPresentationTimeUs = blockTimeUs
            pendingAccessUnitCount = blockAccessUnits
            framesEmittedForInput += decodedFrames

            if (blockTimeUs != C.TIME_UNSET) pendingPresentationTimeUs = blockTimeUs + delegateOffsetUs
            if (inArm != null && blockTimeUs != C.TIME_UNSET) {
                loop.processedUs = blockTimeUs - loop.streamOffsetUs +
                    Util.sampleCountToDurationUs(decodedFrames.toLong(), configuredSampleRate)
            }
            if (tookOverHere) {
                // From here the mix is what plays: the rest of the song's input
                // stays where it is, and the renderer's blocks follow on.
                loopGenerating = true
                loopNextUs = blockTimeUs + Util.sampleCountToDurationUs(decodedFrames.toLong(), configuredSampleRate)
                loop.tookOver = true
            }

            val consumed = delegate.handleBuffer(
                outputByteBuffer,
                pendingPresentationTimeUs,
                blockAccessUnits,
            )

            if (!consumed || outputByteBuffer.hasRemaining()) {
                // Delegate could not accept all output frames in this cycle
                return false
            }
            if (tookOverHere) return false
        }

        // Drop any incomplete trailing frame bytes so we don't stall
        if (inputBuffer.remaining() in 1 until bytesPerFrame) {
            inputBuffer.position(inputBuffer.limit())
        }

        return !inputBuffer.hasRemaining() && !outputByteBuffer.hasRemaining()
    }

    /** [presentationTimeUs] moved on by [frames], or left alone when the rate is unknown. */
    private fun advanceTimestamp(presentationTimeUs: Long, frames: Long): Long {
        if (frames <= 0L || configuredSampleRate <= 0 || presentationTimeUs == C.TIME_UNSET) {
            return presentationTimeUs
        }
        return presentationTimeUs + Util.sampleCountToDurationUs(frames, configuredSampleRate)
    }

    /**
     * Called by the renderer as the output side moves onto the next stream —
     * after the outgoing track's last buffer, before the incoming one's first.
     * That is the one moment the DSP chain can switch per-track state on the
     * right sample, so a gapless boundary is passed on; a skip, which flushed
     * first, is not.
     */
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        if (streaming) dspChain.onStreamBoundary()
        loop.streamOffsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    /**
     * Passed straight through, noting on the way how far the DSP chain is
     * running ahead of it — see
     * [com.music.bitchord.playback.TransitionFilterProcessor.leadUs]. The
     * renderer polls this on every clock tick, so the lead stays current for
     * free.
     */
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val delegatePosition = super.getCurrentPositionUs(sourceEnded)
        if (delegatePosition == AudioSink.CURRENT_POSITION_NOT_SET) return delegatePosition
        // The delegate counts any silence the loop mix inserted, and none of the
        // frames it dropped; the player is told the track's own position.
        val position = delegatePosition - delegateOffsetUs
        val processed = processedEndUs
        if (processed != C.TIME_UNSET) {
            dspChain.transition.leadUs = (processed - position).coerceAtLeast(0L)
        }
        val port = loop
        if (port.outArm != null || port.inArm != null) {
            port.positionUs = position - port.streamOffsetUs
            port.positionNanos = System.nanoTime()
        }
        // Karaoke holds the audio back a fixed amount; the player is told what is heard.
        return position - dspChain.karaoke.latencyUs
    }

    // ---- The Automix loop mix ---------------------------------------------------------------

    private fun publishLoopFormat(sampleRate: Int, channelCount: Int, precision: Boolean) {
        loop.sampleRate = sampleRate
        loop.channelCount = channelCount
        loop.precision = precision
    }

    /** A new arm (or a disarm): whatever the sink was doing for the last one is dropped. */
    private fun adoptLoopGeneration(port: LoopMixPort) {
        loopGeneration = port.generation
        loopGenerating = false
        loopRendering = false
        loopInStarted = false
        port.tookOver = false
        port.interrupted = false
        port.resetSplice()
    }

    /**
     * The outgoing side, block by block until the loop start: renders the mix
     * from its decks' pre-roll on, and from 25 ms before mix frame 0 crosses the
     * song's own audio over to it. True once the block reaches frame 0.
     */
    private fun spliceLoop(arm: LoopMixPort.OutArm, blockUs: Long, frames: Int): Boolean {
        if (blockUs == C.TIME_UNSET || frames <= 0 || audioBlock.channelCount != 2) return false
        val trackUs = blockUs - loop.streamOffsetUs
        val start = Math.round((trackUs - arm.takeoverUs) * arm.sampleRate / 1_000_000.0)
        val end = start + frames
        if (end <= arm.firstFrame) return false
        if (!loopRendering && start > arm.firstFrame + frames) {
            // Armed too late to pre-roll the decks: no splice at all, rather than a cut.
            loop.interrupted = true
            return false
        }
        loopRendering = true
        arm.renderer.render(start, loopScratch, 0, frames)
        val handover = (HANDOVER_SECONDS * arm.sampleRate).toLong()
        val samples = audioBlock.samples
        val port = loop
        val capture = LoopMixPort.SPLICE_CAPTURE
        for (i in 0 until frames) {
            val frame = start + i
            if (frame >= -capture && frame < 0) {
                val at = (frame + capture).toInt()
                port.spliceSong[at] = (samples[2 * i] + samples[2 * i + 1]) * 0.5f
                port.spliceDeck[at] = (loopScratch[2 * i] + loopScratch[2 * i + 1]) * 0.5f
            }
            if (frame < -handover) continue
            val keep = if (frame < 0) (-frame).toFloat() / handover else 0f
            val l = 2 * i
            samples[l] = samples[l] * keep + loopScratch[l]
            samples[l + 1] = samples[l + 1] * keep + loopScratch[l + 1]
        }
        if (end >= 0) {
            loopNextFrame = end
            port.spliceCaptured = true
            return true
        }
        return false
    }

    /**
     * The outgoing side after the takeover: the renderer's mix, block after
     * block, for as long as the delegate takes it. The song's own input is
     * never consumed again (false, always), so the renderer keeps coming back.
     */
    private fun generateLoop(arm: LoopMixPort.OutArm, outEncoding: PcmEncoding): Boolean {
        if (outputByteBuffer.hasRemaining()) {
            val consumed = delegate.handleBuffer(outputByteBuffer, pendingPresentationTimeUs, 0)
            if (!consumed || outputByteBuffer.hasRemaining()) return false
        }
        repeat(MAX_GENERATED_BLOCKS) {
            val frames = minOf(GENERATED_FRAMES, audioBlock.capacityFrames)
            audioBlock.reset(frames)
            arm.renderer.render(loopNextFrame, audioBlock.samples, 0, frames)
            loopNextFrame += frames
            dspChain.process(audioBlock)
            outputByteBuffer.clear()
            PcmBoundary.encode(sourceBlock = audioBlock, encoding = outEncoding, outputBuffer = outputByteBuffer)
            outputByteBuffer.flip()
            val blockUs = loopNextUs
            loopNextUs += Util.sampleCountToDurationUs(frames.toLong(), configuredSampleRate)
            processedEndUs = loopNextUs
            pendingPresentationTimeUs = blockUs
            pendingAccessUnitCount = 0
            val consumed = delegate.handleBuffer(outputByteBuffer, blockUs, 0)
            if (!consumed || outputByteBuffer.hasRemaining()) return false
        }
        return false
    }

    /** The incoming side: nothing heard before the handover, then 25 ms up to full. */
    private fun silenceUntilHandover(arm: LoopMixPort.InArm, blockUs: Long, frames: Int) {
        if (blockUs == C.TIME_UNSET || frames <= 0) return
        loopInStarted = true
        val rate = configuredSampleRate
        val start = blockUs - loop.streamOffsetUs
        val handoverFrames = HANDOVER_SECONDS * rate
        // Frames from the handover to this block's start (negative: still before it).
        val past = (start - arm.handoverUs) * rate / 1_000_000.0
        if (past >= handoverFrames) return
        val channels = audioBlock.channelCount
        val samples = audioBlock.samples
        for (i in 0 until frames) {
            val into = past + i
            val gain = when {
                into <= 0 -> 0f
                into >= handoverFrames -> 1f
                else -> (into / handoverFrames).toFloat()
            }
            if (gain >= 1f) break
            val base = i * channels
            for (c in 0 until channels) samples[base + c] *= gain
        }
    }

    /** Shifts are applied only while this player is silent with time to spare. */
    private fun canShift(arm: LoopMixPort.InArm, presentationTimeUs: Long): Boolean {
        if (presentationTimeUs == C.TIME_UNSET) return false
        val trackUs = advanceTimestamp(presentationTimeUs, framesEmittedForInput) - loop.streamOffsetUs
        return trackUs < arm.handoverUs - SHIFT_MARGIN_US
    }

    /** [frames] of silence, timed as the next frames on the delegate's clock. */
    private fun writeSilence(frames: Int, trackBlockUs: Long, outEncoding: PcmEncoding): Boolean {
        if (outputByteBuffer.hasRemaining()) {
            val consumed = delegate.handleBuffer(outputByteBuffer, pendingPresentationTimeUs, 0)
            if (!consumed || outputByteBuffer.hasRemaining()) return false
        }
        audioBlock.reset(frames)
        audioBlock.samples.fill(0f, 0, frames * audioBlock.channelCount)
        outputByteBuffer.clear()
        PcmBoundary.encode(sourceBlock = audioBlock, encoding = outEncoding, outputBuffer = outputByteBuffer)
        outputByteBuffer.flip()
        val blockUs = trackBlockUs + delegateOffsetUs
        delegateOffsetUs += Util.sampleCountToDurationUs(frames.toLong(), configuredSampleRate)
        pendingPresentationTimeUs = blockUs
        pendingAccessUnitCount = 0
        // Accepted or not, the frames are the delegate's now (a partial write drains next call).
        delegate.handleBuffer(outputByteBuffer, blockUs, 0)
        return true
    }

    override fun flush() {
        processedEndUs = C.TIME_UNSET
        dspChain.transition.leadUs = 0L
        loopInterrupted()
        streaming = false
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        if (isPrecisionActive) {
            dspChain.flush()
        }
        delegate.flush()
    }

    override fun reset() {
        processedEndUs = C.TIME_UNSET
        dspChain.transition.leadUs = 0L
        loopInterrupted()
        streaming = false
        processCounter = 0L
        outputByteBuffer.clear()
        outputByteBuffer.flip()
        audioBlock.clear()
        pendingPresentationTimeUs = C.TIME_UNSET
        pendingAccessUnitCount = 0
        timestampedInputTimeUs = C.TIME_UNSET
        framesEmittedForInput = 0L
        if (isPrecisionActive) {
            dspChain.reset()
        }
        isPrecisionActive = false
        inputPcmEncoding = null
        targetOutputEncoding = null
        activeFormat = null
        configuredSampleRate = 0
        configuredInputChannelCount = 0
        if (isAudible()) {
            AudioOutputStatus.publishOutputExactness(exact = false, detail = null)
            AudioOutputStatus.publishDsp(
                decoderOutputEncoding = null,
                dspFormat = "Float32",
                dspAvailable = true,
            )
        }
        delegate.reset()
    }

    /**
     * A flush or a reset drops everything queued: a loop mix this sink had
     * started on is over (the controller reads [LoopMixPort.interrupted]).
     * One merely armed, with nothing processed yet, survives: the incoming
     * player's own start-up seek lands here.
     */
    private fun loopInterrupted() {
        val port = loop
        if ((port.outArm != null && loopRendering) || (port.inArm != null && loopInStarted)) {
            port.interrupted = true
        }
        loopGenerating = false
        loopRendering = false
        loopInStarted = false
        delegateOffsetUs = 0L
    }

    override fun handleDiscontinuity() {
        delegate.handleDiscontinuity()
    }

    override fun playToEndOfStream() {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            delegate.handleBuffer(outputByteBuffer, pendingPresentationTimeUs, pendingAccessUnitCount)
        }
        delegate.playToEndOfStream()
    }

    override fun isEnded(): Boolean {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            return false
        }
        return delegate.isEnded()
    }

    override fun hasPendingData(): Boolean {
        if (isPrecisionActive && outputByteBuffer.hasRemaining()) {
            return true
        }
        return delegate.hasPendingData()
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    /**
     * How well this sink can carry [format], which Media3 reads for more than a
     * yes/no: `MediaCodecAudioRenderer.getMediaFormat` asks about a PCM-float
     * format and requests float decoder output *only* when the answer is
     * [AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY].
     *
     * So answering SUPPORTED_DIRECTLY for float on a route that cannot open a
     * float track is not a harmless overstatement — it makes every decoder emit
     * float, including on the 16-bit speaker path. A 16-bit source then arrives
     * here as Float32 and is reported as converted-on-the-way-out, when in fact
     * the round trip through the float block recovers it exactly. The float
     * answer therefore tracks what [resolveTargetEncoding] will really do.
     */
    override fun getFormatSupport(format: Format): Int {
        if (shouldActivatePrecision(format)) {
            val targetChannels = if (format.channelCount == 1 && dspChain.splitEarbud.isActive) {
                2
            } else {
                format.channelCount
            }
            val pcm16Format = format.buildUpon()
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(targetChannels)
                .build()
            val floatFormat = format.buildUpon()
                .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                .setChannelCount(targetChannels)
                .build()
            val pcm16Playable =
                delegate.getFormatSupport(pcm16Format) != AudioSink.SINK_FORMAT_UNSUPPORTED
            val floatIsNative = floatIsNative(floatFormat)

            if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                return when {
                    floatIsNative -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    pcm16Playable -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                    else -> AudioSink.SINK_FORMAT_UNSUPPORTED
                }
            }
            if (floatIsNative || pcm16Playable) {
                // PrecisionAudioSink natively consumes every supported linear PCM input
                // encoding (Float32, PCM16, PCM24, PCM32) straight into its canonical
                // Float32 AudioBlock, without requiring Media3 to transcode first.
                return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            }
        }
        return delegate.getFormatSupport(format)
    }

    /**
     * Whether the delegate will open a genuine float AudioTrack for [floatFormat].
     *
     * [enableFloatOutput] is checked first because `getFormatSupport` alone cannot
     * answer it: with float output off the delegate rewrites the format to 16-bit
     * and reports SUPPORTED_WITH_TRANSCODING, which is a different claim than the
     * one being made here.
     */
    private fun floatIsNative(floatFormat: Format): Boolean =
        enableFloatOutput &&
            delegate.getFormatSupport(floatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY

    /**
     * The encoding handed to the delegate, which is only ever float or 16-bit.
     *
     * [OutputNegotiator] can name PCM_24BIT_PACKED when a route advertises packed
     * 24-bit, and that used to be passed straight through. It cannot be honoured:
     * [DefaultAudioSink] has no 24-bit AudioTrack path, so it quietly converted the
     * result again — to 16-bit whenever float output was off — leaving a needless
     * extra quantization in the middle and a route summary claiming 24 bits that
     * were never written. A preference for more than 16 bits is therefore read as
     * what it is, a request for float, and honoured only where float is real.
     */
    private fun resolveTargetEncoding(preferred: PcmEncoding?, floatFormat: Format): PcmEncoding {
        val wantsAbove16Bit = when (preferred) {
            PcmEncoding.PCM_16BIT -> return PcmEncoding.PCM_16BIT
            PcmEncoding.PCM_FLOAT, PcmEncoding.PCM_24BIT_PACKED, PcmEncoding.PCM_32BIT -> true
            null -> enableFloatOutput
        }
        return if (wantsAbove16Bit && floatIsNative(floatFormat)) {
            PcmEncoding.PCM_FLOAT
        } else {
            PcmEncoding.PCM_16BIT
        }
    }

    private fun shouldActivatePrecision(format: Format): Boolean {
        val sampleMimeType = format.sampleMimeType
        if (sampleMimeType != null && sampleMimeType != MimeTypes.AUDIO_RAW) return false
        if (!Util.isEncodingLinearPcm(format.pcmEncoding)) return false
        if (mapToPcmEncoding(format.pcmEncoding) == null) return false
        // Any channel layout the decoder produces, not just mono and stereo. A
        // Dolby (E-AC-3 JOC) stream decodes to 5.1, and capping this at two
        // channels was what silently dropped the whole DSP chain — equaliser
        // included — for every immersive track. Each stage handles an arbitrary
        // channel count already; the ones that are inherently stereo, like
        // spatial widening, bow out on their own.
        if (format.channelCount !in 1..MAX_CHANNELS) return false
        if (format.sampleRate <= 0) return false
        return true
    }

    private fun ensureBuffers(channelCount: Int) {
        if (audioBlock.channelCount != channelCount) {
            audioBlock = AudioBlock(channelCount = channelCount, capacityFrames = DEFAULT_CAPACITY_FRAMES)
        } else {
            audioBlock.reset(0)
        }

        val requiredCapacity = audioBlock.capacityFrames * channelCount * PcmEncoding.PCM_FLOAT.bytesPerSample
        if (outputByteBuffer.capacity() < requiredCapacity) {
            outputByteBuffer = ByteBuffer.allocateDirect(requiredCapacity).order(ByteOrder.nativeOrder())
        }
        outputByteBuffer.clear()
        outputByteBuffer.flip()
    }

    /**
     * Reports whether the decoder's samples survive the trip to AudioTrack.
     *
     * This is the *encoding* half of bit-exactness — whether anything is being
     * lost between [PcmBoundary] and the track. Whether the listener also has a
     * DSP stage switched on is a separate question, and the readout combines the
     * two; see `AudioPipelineDialog.bitExactVerdict`.
     *
     * The combinations that are genuinely lossless:
     *
     * - 16-bit source to a 16-bit track. [PcmBoundary] scales by 32768, a power
     *   of two, so the float round trip recovers every original integer.
     * - 24-bit source to a float track. Scaled by 8388608, likewise exact, and
     *   float32 has the 24 bits of significand to hold the result.
     * - A float source to a float track, which is a copy.
     *
     * Everything else is inexact, and there are two of those worth naming. A
     * hi-res source on a route that will not open a float track gets 16-bit,
     * because Media3 offers nothing between. And **32-bit integer PCM cannot be
     * delivered exactly at all** — float32 carries 24 bits of significand, so
     * eight bits go regardless of route, and no setting in this app can change
     * that while [DefaultAudioSink] is doing the writing.
     */
    private fun publishOutputExactness(source: PcmEncoding, target: PcmEncoding) {
        val exact = when (source) {
            PcmEncoding.PCM_16BIT -> target == PcmEncoding.PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> target == PcmEncoding.PCM_FLOAT
            PcmEncoding.PCM_FLOAT -> target == PcmEncoding.PCM_FLOAT
            // 24 bits of significand cannot hold 32.
            PcmEncoding.PCM_32BIT -> false
        }
        val sourceLabel = encodingLabel(mapFromPcmEncoding(source))
        val detail = when {
            exact -> "$sourceLabel → ${encodingLabel(mapFromPcmEncoding(target))}"
            source == PcmEncoding.PCM_32BIT ->
                "32-bit PCM exceeds what AudioTrack can carry; 8 bits lost"
            else -> "$sourceLabel → 16-bit; this route cannot open a float track"
        }
        AudioOutputStatus.publishOutputExactness(exact = exact, detail = detail)
    }

    private fun publishTelemetry(inEncoding: PcmEncoding, outEncoding: PcmEncoding) {
        if (!isAudible()) return
        publishOutputExactness(inEncoding, outEncoding)
        AudioOutputStatus.publishDsp(
            decoderOutputEncoding = encodingLabel(mapFromPcmEncoding(inEncoding)),
            dspFormat = "Float32",
            dspAvailable = true,
        )
    }

    private fun logConfig(
        precisionActive: Boolean,
        inputEncoding: String,
        sampleRate: Int,
        channelCount: Int,
        targetOutputEncoding: String,
        enableFloatOutput: Boolean,
        delegateEncoding: Int,
    ) {
        if (BuildConfig.DEBUG) {
            try {
                Log.d(
                    TAG,
                    "configure() precisionActive=$precisionActive inputEncoding=$inputEncoding sr=$sampleRate ch=$channelCount targetOutputEncoding=$targetOutputEncoding enableFloatOutput=$enableFloatOutput delegateEncoding=$delegateEncoding",
                )
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val TAG = "PrecisionAudioSink"
        const val DEFAULT_CAPACITY_FRAMES: Int = 4096

        /** Song <-> mix crossings: identical audio crossed this quickly is heard as one. */
        private const val HANDOVER_SECONDS = 0.025

        /** The loop mix's blocks, once it is all that plays, and how many go per call. */
        private const val GENERATED_FRAMES = 1024
        private const val MAX_GENERATED_BLOCKS = 16

        /** An alignment shift stops this far (processed) before the incoming player's handover. */
        private const val SHIFT_MARGIN_US = 300_000L

        /**
         * Widest channel layout the precision path will take on. Eight covers
         * 7.1, which is the most any decoder here produces; the cap exists so a
         * nonsense channel count cannot size a buffer without bound.
         */
        const val MAX_CHANNELS: Int = 8

        /** Human-readable name for a Media3 PCM encoding constant. */
        fun encodingLabel(pcmEncoding: Int): String = when (pcmEncoding) {
            C.ENCODING_PCM_16BIT -> "16-bit PCM"
            C.ENCODING_PCM_24BIT -> "24-bit PCM"
            C.ENCODING_PCM_32BIT -> "32-bit PCM"
            C.ENCODING_PCM_FLOAT -> "Float32"
            else -> "Non-PCM"
        }

        fun mapToPcmEncoding(pcmEncoding: Int): PcmEncoding? = when (pcmEncoding) {
            C.ENCODING_PCM_16BIT -> PcmEncoding.PCM_16BIT
            C.ENCODING_PCM_24BIT -> PcmEncoding.PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> PcmEncoding.PCM_32BIT
            C.ENCODING_PCM_FLOAT -> PcmEncoding.PCM_FLOAT
            else -> null
        }

        fun mapFromPcmEncoding(pcmEncoding: PcmEncoding): Int = when (pcmEncoding) {
            PcmEncoding.PCM_16BIT -> C.ENCODING_PCM_16BIT
            PcmEncoding.PCM_24BIT_PACKED -> C.ENCODING_PCM_24BIT
            PcmEncoding.PCM_32BIT -> C.ENCODING_PCM_32BIT
            PcmEncoding.PCM_FLOAT -> C.ENCODING_PCM_FLOAT
        }

        fun PcmEncoding.toMedia3PcmEncoding(): Int = mapFromPcmEncoding(this)
    }
}
