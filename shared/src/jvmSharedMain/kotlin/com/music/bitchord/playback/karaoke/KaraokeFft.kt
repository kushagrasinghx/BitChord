package com.music.bitchord.playback.karaoke

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * In-place radix-2 FFT of [SIZE] points, for Karaoke's stem separator and its cut. The
 * inverse is scaled by 1/N. Not thread-safe only in the sense that the caller owns the
 * arrays; the tables are shared and read-only.
 */
internal object KaraokeFft {
    const val SIZE = 4096

    private val COS = FloatArray(SIZE / 2) { cos(2 * PI * it / SIZE).toFloat() }
    private val SIN = FloatArray(SIZE / 2) { sin(2 * PI * it / SIZE).toFloat() }
    private val REVERSED = IntArray(SIZE).also { table ->
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            table[i] = j
        }
    }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        for (i in 0 until SIZE) {
            val j = REVERSED[i]
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        val sign = if (inverse) 1f else -1f
        var length = 2
        while (length <= SIZE) {
            val half = length / 2
            val stride = SIZE / length
            var start = 0
            while (start < SIZE) {
                for (k in 0 until half) {
                    val wr = COS[k * stride]
                    val wi = sign * SIN[k * stride]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += length
            }
            length = length shl 1
        }
        if (inverse) for (i in 0 until SIZE) {
            re[i] /= SIZE
            im[i] /= SIZE
        }
    }
}
