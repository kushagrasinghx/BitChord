package com.music.wavr.desktop.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Wavr's desktop playback speed, pitch preserved. Speed here is a playback-rate control,
 * not a musical tool, so WSOLA — drop or duplicate short windows, crossfaded where the
 * join falls — which a pop song tolerates inaudibly. Carried over from
 * BitChord-Desktop-Revived (GPL-3.0), DesktopAudioSpeed.kt: chunk-based lookahead, a
 * 128-sample overlap, a 4 ms search, state that rides out a tempo change mid-block, and
 * per-channel position maps so a stereo pair never tears.
 */
internal class AudioSpeed {

    @Volatile
    private var tempo = 1.0

    fun setTempo(value: Float) {
        tempo = value.toDouble().coerceIn(0.25, 4.0)
    }

    private var channels = 0
    private var sampleRate = 0

    /** Decoded input not yet emitted. */
    private var input = FloatArray(0)

    /** Stretched output not yet handed out. */
    private var output = FloatArray(0)

    private var inputOffset = 0
    private var outputOffset = 0
    private var inputLength = 0
    private var outputLength = 0

    /** The tempo whose window the last block ended mid-carry for. */
    private var carryTempo = 1.0

    /** `nextIn[ch]` = where channel ch's stretcher continues, in samples of its own map. */
    private var nextIn = IntArray(0)

    /** `windowEnd[ch]` = output-sample end of the last window placed, in the output map. */
    private var windowEnd = IntArray(0)

    /** Buffered source position of inputOffset, in full-rate source samples. */
    private var sourcePosition = 0L

    /** Buffered full-rate output position of outputOffset. */
    private var outputPosition = 0L

    fun setLayout(channels: Int, sampleRate: Int) {
        if (channels == this.channels && sampleRate == this.sampleRate) return
        this.channels = channels.coerceAtLeast(1)
        this.sampleRate = sampleRate
        nextIn = IntArray(this.channels)
        windowEnd = IntArray(this.channels)
        reset()
    }

    /** Forgets every buffered position and half-finished window, for a seek or a fresh source. */
    fun reset() {
        inputOffset = 0
        inputLength = 0
        outputOffset = 0
        outputLength = 0
        carryTempo = 1.0
        sourcePosition = 0L
        outputPosition = 0L
        nextIn.fill(0)
        windowEnd.fill(0)
    }

    /** Takes [count] samples into the stretcher, or feeds a wire when tempo is 1. */
    fun process(block: FloatArray, count: Int) {
        if (count <= 0) return
        if (tempo != carryTempo) finishCarry()
        if (tempo == 1.0) {
            if (inputLength > 0 || outputLength > 0) reset()
            return
        }
        val needed = inputOffset + inputLength + count
        if (input.size < needed) input = input.copyOf(needed * 2)
        System.arraycopy(block, 0, input, inputOffset + inputLength, count)
        inputLength += count

        while (true) {
            val first = nextIn.min()
            val extra = neededForExtra()
            if (inputLength < first + extra) break
            val placed = stretch(extra)
            if (placed <= 0) break
        }
    }

    /** Drains stretched audio into [target]. Returns the samples written, 0 when dry. */
    fun drain(target: FloatArray, capacity: Int): Int {
        if (outputLength <= 0 || capacity <= 0) return 0
        if (target.size < capacity) {
            throw IllegalArgumentException("Audio speed target has ${target.size} samples, needs $capacity")
        }
        val take = min(capacity, outputLength)
        System.arraycopy(output, outputOffset, target, 0, take)
        outputOffset += take
        outputLength -= take
        outputPosition += take
        if (outputLength == 0) outputOffset = 0
        return take
    }

    /** Stretched samples waiting to be heard. */
    fun pending(): Int = outputLength

    /** Buffered source position of outputOffset, in source-time microseconds. */
    fun positionUs(): Long {
        val sr = sampleRate
        if (sr <= 0 || channels <= 0) return 0L
        val fullRate = outputPosition + outputOffset
        return fullRate * 1_000_000L / (sr * channels)
    }

    // ---- Stretching --------------------------------------------------------

    /**
     * A tempo change mid-window would carry a window whose own overlap is wrong, so the
     * state for the old tempo is given the input it needs and its carry finished at the
     * old tempo. The audio output glides; only the state boundaries differ.
     */
    private fun finishCarry() {
        if (tempo == 1.0 || carryTempo == 1.0 || inputLength == 0) return
        val switchTo = tempo
        tempo = carryTempo
        while (true) {
            val first = nextIn.min()
            val extra = neededForExtra()
            val available = inputLength - first
            if (available >= extra) {
                if (stretch(extra) <= 0) break
            } else if (available > 0) {
                if (stretch(available) <= 0) break
            } else {
                break
            }
        }
        tempo = switchTo
        carryTempo = switchTo
    }

    private fun neededForExtra(): Int = (channels * sampleRate * WAVE_CHUNK_S * carryTempo).toInt()

    /** Per-channel position maps: input starts at 0, output at `nextIn[ch] / tempo`. */
    private fun outputOffsetOf(channel: Int): Int = (nextIn[channel] / carryTempo).toInt()

    /** Places one input chunk per channel, stretched by the current tempo. */
    private fun stretch(extra: Int): Int {
        val sr = sampleRate
        val ch = channels
        if (sr <= 0 || ch <= 0 || extra <= 0) return 0
        val currentTempo = carryTempo

        // Position maps are per channel: at 1.12× the channels land on different source
        // frames, and borrowing one map for both would shear a stereo pair every chunk.
        var maxOutEnd = 0
        for (channel in 0 until ch) {
            val outputOffset = outputOffsetOf(channel)
            if (nextIn[channel] == 0 && outputOffset >= inputLength) {
                windowEnd[channel] = 0
                continue
            }
            windowEnd[channel] = maxOf(outputOffset, windowEnd[channel])
            maxOutEnd = maxOf(maxOutEnd, windowEnd[channel] + (extra / currentTempo).toInt())
        }
        if (maxOutEnd <= 0) return 0

        val needed = outputOffset + outputLength + maxOutEnd
        if (output.size < needed) output = output.copyOf(needed * 2)
        val waveStart = outputOffset + outputLength

        val overlap = (128 / currentTempo).toInt().coerceAtLeast(1)
        val range = (sr * WAVE_SEARCH_S).toInt().coerceAtLeast(1)
        val wave = FloatArray(extra / ch)
        val ramp = FloatArray(overlap / ch) { 1f - 0.5f * (1f + cos(PI * it * ch / overlap)).toFloat() }

        for (channel in 0 until ch) {
            val outputOffset = outputOffsetOf(channel)
            var inStart = 0
            var writeAt = waveStart + outputOffset
            while (windowEnd[channel] > 0) {
                inStart = nextIn[channel]
                // Extra is the lookahead the loop above already proved is buffered.
                val copyCount = min(extra, inputLength - inStart)
                if (copyCount <= 0) break

                var distance = 0
                if (inStart > 0) {
                    distance = bestDistance(inStart - inputOffset, channel, copyCount, range)
                }
                if (copyCount < extra && inStart + copyCount == inputLength) {
                    copyChunk(inStart, copyCount, channel, distance, overlap, wave, output, writeAt, ramp)
                } else {
                    copyChunk(inStart, extra, channel, distance, overlap, wave, output, writeAt, ramp)
                }

                val outEnd = waveStart + ((inStart + copyCount) / currentTempo).toInt()
                windowEnd[channel] = outEnd
                nextIn[channel] = inStart + ((copyCount - overlap) / currentTempo).toInt()
                writeAt = waveStart + ((nextIn[channel] + overlap) / currentTempo).toInt()
                if (writeAt >= waveStart + maxOutEnd) break
            }
        }

        inputOffset += nextIn.min()
        inputLength -= nextIn.min()
        sourcePosition += nextIn.min().toLong()
        outputLength += maxOutEnd
        nextIn = IntArray(nextIn.size) { nextIn[it] - nextIn.min() }
        windowEnd = IntArray(windowEnd.size) { maxOf(windowEnd[it] - maxOutEnd, 0) }
        return maxOutEnd
    }

    /**
     * Places [chunk] samples for one channel: [distance] without overlap, then the
     * overlap crossfaded against what is already there, then the rest verbatim.
     */
    private fun copyChunk(
        start: Int,
        count: Int,
        channel: Int,
        distance: Int,
        overlap: Int,
        wave: FloatArray,
        target: FloatArray,
        targetOffset: Int,
        ramp: FloatArray,
    ) {
        val ch = channels
        var step = count + distance
        if (step > inputLength - (inputOffset + start)) step = inputLength - (inputOffset + start)
        val overlapEnd = step - overlap
        var to = targetOffset
        val from = inputOffset + start

        for (i in 0 until overlapEnd step ch) {
            target[to] = input[from + i + channel]
            to += ch
        }
        for (i in overlapEnd until step step ch) {
            wave[i - overlapEnd] = input[from + i + channel]
        }
        if (overlapEnd >= 0) {
            val factor = 1f / (1f + overlap / ch)
            var rampAt = 0
            for (i in overlapEnd until step step ch) {
                val incoming = input[from + i - overlap + channel]
                target[to] = target[to] * (factor + ramp[rampAt]) + incoming * (factor + 1f - ramp[rampAt])
                to += ch
                rampAt++
            }
        }
        for (i in 0 until count - step step ch) {
            target[to] = wave[i]
            to += ch
        }
    }

    /**
     * Where in the last few milliseconds the new window's start best matches the audio
     * already written — plain sum of squared differences. The search window is 4 ms,
     * enough for pop's lowest periodicity; the hop is whole frames so the pair stays locked.
     */
    private fun bestDistance(start: Int, channel: Int, count: Int, range: Int): Int {
        val ch = channels
        var best = 0
        var bestCost = Double.MAX_VALUE
        var i = start - range
        val last = start - min(count, range)
        while (i >= last && i >= 0) {
            var sum = 0.0
            var cursor = 0
            val base = inputOffset + start + channel
            val against = inputOffset + i + channel
            while (cursor < count) {
                val d = (input[base + cursor] - input[against + cursor]).toDouble()
                sum += d * d
                cursor += ch
            }
            val cost = sqrt(sum)
            if (cost < bestCost) {
                best = i - start
                bestCost = cost
            }
            i -= ch
        }
        return best
    }

    private companion object {
        /** 200 ms of input per stretch, scaled by tempo. */
        private const val WAVE_CHUNK_S = 0.2

        /** How far back a window looks for its best match. */
        private const val WAVE_SEARCH_S = 0.004
    }
}
