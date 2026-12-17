package com.music.bitchord.playback.karaoke

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Bounded memory even for a long track. Each window renders five seconds plus
 * context on both sides. Adjacent predictions are crossfaded for 200 ms. */
internal class InstrumentalWriter(
    private val rate: Int,
    private val output: OutputStream,
    private val convert: (FloatArray) -> FloatArray,
    private val submit: (Array<FloatArray>) -> () -> Array<FloatArray>,
    private val progress: (Long) -> Unit,
) {
    private val step = rate * 5
    private val context = (rate * 0.4).roundToInt()
    private val size = (rate * 5.9).roundToInt()
    private var filled = context
    private val pcm = Array(2) { FloatArray(size) }
    private val tail = Array(2) { FloatArray(FADE) }
    private val bytes = ByteBuffer.allocate(4 * STEP).order(ByteOrder.LITTLE_ENDIAN)
    private var pending: (() -> Unit)? = null
    private var written = 0L

    fun push(left: FloatArray, right: FloatArray) {
        require(left.size == right.size)
        var offset = 0
        while (offset < left.size) {
            val n = minOf(size - filled, left.size - offset)
            left.copyInto(pcm[0], filled, offset, offset + n)
            right.copyInto(pcm[1], filled, offset, offset + n)
            offset += n
            filled += n
            if (filled == size) render(STEP)
        }
    }

    fun finish(): Long {
        while (filled > context) {
            val n = minOf(STEP, ((filled - context) * 44100.0 / rate).roundToInt())
            if (n <= 0) break
            for (c in pcm) c.fill(0f, filled)
            render(n)
        }
        pending?.invoke()
        pending = null
        return written
    }

    private fun render(n: Int) {
        val x = Array(2) { c ->
            val converted = convert(pcm[c])
            check(converted.size >= LEAD + STEP + FADE)
            converted.copyOf(MDX_SAMPLES)
        }
        val result = submit(x)
        pending?.invoke()
        pending = { commit(result(), n) }
        if (filled > step) for (channel in pcm) channel.copyInto(channel, 0, step, filled)
        filled = (filled - step).coerceAtLeast(0)
    }

    private fun commit(music: Array<FloatArray>, n: Int) {
        val out = bytes.asShortBuffer()
        for (i in 0 until n) {
            for (c in 0..1) {
                val v = music[c][LEAD + i]
                val mixed = if (written == 0L || i >= FADE) v
                    else tail[c][i] + (v - tail[c][i]) * (i.toFloat() / FADE)
                out.put((mixed * COMPENSATION * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        output.write(bytes.array(), 0, n * 4)
        written += n
        progress(written)
        if (n == STEP) for (c in 0..1) music[c].copyInto(tail[c], 0, LEAD + STEP, LEAD + STEP + FADE)
    }

    private companion object {
        const val COMPENSATION = 1.010f // Inst HQ 5
        const val LEAD = 17640
        const val STEP = Instrumental.BLOCK
        const val FADE = 8820
    }
}
