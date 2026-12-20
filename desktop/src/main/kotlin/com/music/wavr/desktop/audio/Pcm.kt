package com.music.wavr.desktop.audio

import javax.sound.sampled.AudioFormat

/**
 * What a buffer of decoded audio looks like on its way to the speakers.
 * Ported from BitChord-Desktop-Revived (GPL-3.0), DesktopAudioDecoder.kt's DesktopPcmFormat.
 */
internal data class PcmFormat(
    val sampleRate: Int,
    val channels: Int,
    val bytesPerSample: Int,
    val isFloat: Boolean = false,
) {
    val frameBytes: Int get() = channels * bytesPerSample

    /** Bytes per second, which is what turns a buffer length into a duration. */
    val byteRate: Int get() = sampleRate * frameBytes
}

/** PCM conversion for the Java Sound sink, gain applied at pack time (the crossfade's volume point). */
internal fun packPcm(samples: FloatArray, count: Int, volume: Float, format: PcmFormat, out: ByteArray) {
    when {
        format.isFloat -> for (index in 0 until count) {
            writeIntLe(out, index * 4, (samples[index] * volume).toRawBits())
        }
        format.bytesPerSample == 4 -> for (index in 0 until count) {
            val scaled = (samples[index] * volume).coerceIn(-1f, 1f)
            writeIntLe(out, index * 4, (scaled * Int.MAX_VALUE).toInt())
        }
        else -> for (index in 0 until count) {
            val scaled = (samples[index] * volume).coerceIn(-1f, 1f)
            val value = (scaled * 32_767f).toInt()
            val at = index * 2
            out[at] = value.toByte()
            out[at + 1] = (value shr 8).toByte()
        }
    }
}

private fun writeIntLe(out: ByteArray, at: Int, value: Int) {
    out[at] = value.toByte()
    out[at + 1] = (value shr 8).toByte()
    out[at + 2] = (value shr 16).toByte()
    out[at + 3] = (value shr 24).toByte()
}

/** The same format in JavaSound's vocabulary. */
internal fun PcmFormat.toAudioFormat(): AudioFormat = AudioFormat(
    if (isFloat) AudioFormat.Encoding.PCM_FLOAT else AudioFormat.Encoding.PCM_SIGNED,
    sampleRate.toFloat(),
    bytesPerSample * 8,
    channels,
    frameBytes,
    sampleRate.toFloat(),
    false,
)
