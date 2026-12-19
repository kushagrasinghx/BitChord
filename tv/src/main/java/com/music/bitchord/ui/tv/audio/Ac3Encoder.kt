package com.music.bitchord.ui.tv.audio

import android.util.Log
import androidx.media3.common.C

/**
 * JNI wrapper around the minimal static FFmpeg AC-3 fixed-point encoder +
 * libswresample (`libac3enc.so`, built from `tv/src/main/cpp/ac3enc_jni.c` +
 * `tools/build_ffmpeg_ac3_tv.sh`).
 *
 * Ported from DreamPlayer's AC-3 transcoding implementation for BitChord TV so
 * multichannel Dolby Digital Plus / Atmos (`E-AC-3` / `E-AC-3 JOC`) and
 * multi-channel PCM streams transcode to 5.1 AC-3 (640 kbps) instead of
 * playing downmixed in stereo.
 */
object Ac3Encoder {
    private const val TAG = "Ac3Encoder"
    private var libLoaded = false

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (libLoaded) return true
        return try {
            System.loadLibrary("ac3enc")
            libLoaded = true
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "libac3enc not available on this ABI: ${e.message}")
            false
        }
    }

    external fun nativeOpen(
        inSampleRate: Int,
        inChannels: Int,
        inEncoding: Int,
        outSampleRate: Int,
        outChannels: Int,
        bitRate: Int,
    ): Long

    external fun nativeOpenWithUpmix(
        inSampleRate: Int,
        inChannels: Int,
        inEncoding: Int,
        outSampleRate: Int,
        outChannels: Int,
        bitRate: Int,
        upmixMode: Int,
    ): Long

    external fun nativeEncode(handle: Long, pcm: ByteArray, samplesPerChannel: Int): ByteArray?

    external fun nativeFlush(handle: Long)

    external fun nativeDrain(handle: Long): ByteArray?

    external fun nativeSetGains(
        handle: Long,
        frontGain: Float,
        centerGain: Float,
        surroundGain: Float,
        lfeGain: Float,
    )

    external fun nativeClose(handle: Long)

    /** AC-3 bitrate: 640 kbps for multichannel (5.1 ceiling), 320 kbps for stereo/mono. */
    fun bitRateFor(channels: Int): Int = if (channels > 2) 640_000 else 320_000

    /** Bytes per PCM sample for encodings supported by [Ac3TranscodeSink], or 0 if unsupported. */
    fun pcmBytesPerSample(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    /**
     * AC-3 only allows 32 / 44.1 / 48 kHz. Prefer the native rate when valid
     * with a 48 kHz fallback; all other rates (e.g. 24/88.2/96/192 kHz)
     * resample cleanly to 48 kHz via libswresample.
     */
    fun candidateAc3SampleRates(inputSampleRate: Int): List<Int> = when (inputSampleRate) {
        32_000, 44_100 -> listOf(inputSampleRate, 48_000)
        else -> listOf(48_000)
    }
}

/**
 * IEC 61937 burst packing for one raw AC-3 frame (per IEC 61937-1 and Kodi's
 * `CAEPackIEC61937::PackAC3`):
 *
 *   Pa = 0xF872, Pb = 0x4E1F  (sync words)
 *   Pc = 0x0001 | (bsmod << 8) (AC-3 data type + bitstream mode from frame byte 5)
 *   Pd = frame size in BITS
 *
 * Pure function so it can be unit-tested on the JVM.
 */
fun packAc3Iec61937(frame: ByteArray): ByteArray {
    val bsmod = if (frame.size > 5) frame[5].toInt() and 0x7 else 0
    val type = 0x0001 or (bsmod shl 8)
    val bits = frame.size * 8
    val padded = frame.size + (frame.size and 1)
    val out = ByteArray(8 + padded)
    // Header as native little-endian uint16_t (matching Android AudioTrack IEC61937)
    out[0] = 0x72.toByte() // Pa low
    out[1] = 0xF8.toByte() // Pa high
    out[2] = 0x1F.toByte() // Pb low
    out[3] = 0x4E.toByte() // Pb high
    out[4] = type.toByte()
    out[5] = (type shr 8).toByte()
    out[6] = bits.toByte()
    out[7] = (bits shr 8).toByte()
    var i = 0
    while (i + 1 < frame.size) {
        out[8 + i] = frame[i + 1]
        out[9 + i] = frame[i]
        i += 2
    }
    if (i < frame.size) {
        out[8 + i] = frame[i]
    }
    return out
}
