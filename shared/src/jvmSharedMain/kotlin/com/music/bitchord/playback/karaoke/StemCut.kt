package com.music.bitchord.playback.karaoke

import com.music.bitchord.playback.karaoke.StemSeparator.Companion.BINS
import com.music.bitchord.playback.karaoke.StemSeparator.Companion.STEMS
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * Karaoke's mixer: sets drums, bass, other and vocals to their own levels in a stream of
 * interleaved PCM, frame by frame, from each stem's share of every bin ([StemSeparator]).
 * Each bin keeps `Σ level · share / Σ share` of itself, so at every level 1 it keeps all of
 * itself, and a stem at 0 takes away the part of each bin the model gave it.
 *
 * A periodic Hann of [FFT] samples every [HOP], frame `f` centred on sample `f * HOP`, the
 * grid the shares are on. Resynthesis windows again and overlap-adds; four Hann² a
 * quarter-frame apart sum to exactly 1.5, which is divided out.
 *
 * Output is the input [LATENCY] samples later. Wherever the last four frames were all left
 * untouched (no shares yet, or every level at 1) the output is that delayed input itself
 * rather than its resynthesis, so Karaoke at 100% is the original audio bit for bit.
 */
class StemCut(private val channels: Int = 2) {
    /** The sliders, in [StemSeparator]'s stem order: 1 as recorded, 0 gone. */
    val levels = FloatArray(STEMS) { 1f }

    /** The levels actually in use, gliding toward [levels] a frame at a time. */
    val applied = FloatArray(STEMS) { 1f }

    private var position = 0L
    private var filled = 0
    private var cutFrames = 0
    private val history = Array(channels) { FloatArray(FFT) }
    private val sum = Array(channels) { FloatArray(FFT) }
    private val ready = Array(channels) { FloatArray(HOP) }
    private val re = FloatArray(FFT)
    private val im = FloatArray(FFT)
    private val shares = FloatArray(STEMS * BINS)

    /** Forgets everything; the next sample in is track sample [startSample] (after a seek). */
    fun reset(startSample: Long = 0) {
        position = startSample
        filled = 0
        cutFrames = 0
        levels.copyInto(applied)
        for (c in 0 until channels) {
            history[c].fill(0f)
            sum[c].fill(0f)
            ready[c].fill(0f)
        }
    }

    /**
     * Processes [frames] interleaved frames from [input] into [output]. [sharesAt] fills one
     * channel's shares, [STEMS] runs of [BINS] each in 0..1, for the frame centred on a track
     * sample, or returns false when it has none for it yet; that frame then passes untouched.
     */
    fun process(
        input: FloatArray,
        frames: Int,
        output: FloatArray,
        sharesAt: (centreSample: Long, channel: Int, into: FloatArray) -> Boolean,
    ) {
        for (i in 0 until frames) {
            for (c in 0 until channels) {
                history[c][FFT - HOP + filled] = input[i * channels + c]
                output[i * channels + c] = ready[c][filled]
            }
            if (++filled == HOP) {
                filled = 0
                position += HOP
                frame(sharesAt)
            }
        }
    }

    private fun frame(sharesAt: (Long, Int, FloatArray) -> Boolean) {
        var untouched = true
        for (s in 0 until STEMS) {
            val step = levels[s] - applied[s]
            applied[s] = if (abs(step) < SETTLED) levels[s] else applied[s] + step * GLIDE
            if (applied[s] != 1f) untouched = false
        }
        val centre = position - FFT / 2
        var cut = false
        for (c in 0 until channels) {
            val x = history[c]
            val acc = sum[c]
            if (!untouched && sharesAt(centre, c, shares)) {
                cut = true
                for (t in 0 until FFT) {
                    re[t] = x[t] * WINDOW[t]
                    im[t] = 0f
                }
                KaraokeFft.transform(re, im, inverse = false)
                for (k in 0 until BINS) {
                    var kept = 0f
                    var total = 0f
                    for (s in 0 until STEMS) {
                        val share = shares[s * BINS + k]
                        kept += applied[s] * share
                        total += share
                    }
                    val keep = if (total > 0f) kept / total else 1f
                    re[k] *= keep
                    im[k] *= keep
                }
                for (k in 1 until FFT / 2) {
                    re[FFT - k] = re[k]
                    im[FFT - k] = -im[k]
                }
                KaraokeFft.transform(re, im, inverse = true)
                for (t in 0 until FFT) acc[t] += re[t] * WINDOW[t] / OVERLAP
            } else {
                for (t in 0 until FFT) acc[t] += x[t] * WINDOW[t] * WINDOW[t] / OVERLAP
            }
        }
        if (cut) cutFrames = FFT / HOP
        for (c in 0 until channels) {
            // The block leaving now is covered by this frame and the three before it.
            (if (cutFrames > 0) sum[c] else history[c]).copyInto(ready[c], 0, 0, HOP)
            sum[c].copyInto(sum[c], 0, HOP, FFT)
            sum[c].fill(0f, FFT - HOP, FFT)
            history[c].copyInto(history[c], 0, HOP, FFT)
        }
        if (cutFrames > 0) cutFrames--
    }

    companion object {
        const val FFT = StemSeparator.FFT
        const val HOP = StemSeparator.HOP

        /** Samples between a sample going in and the same sample coming out. */
        const val LATENCY = FFT

        private const val OVERLAP = 1.5f
        private const val GLIDE = 0.5f
        private const val SETTLED = 0.01f

        private val WINDOW = FloatArray(FFT) { (0.5 - 0.5 * cos(2 * PI * it / FFT)).toFloat() }
    }
}
