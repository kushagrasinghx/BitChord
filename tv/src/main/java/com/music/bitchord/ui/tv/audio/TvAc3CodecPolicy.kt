package com.music.bitchord.ui.tv.audio

import androidx.media3.common.MimeTypes
import com.music.bitchord.data.settings.TvAc3TranscodeMode
import com.music.bitchord.data.settings.TvAc3UpmixMode

/**
 * Pure codec/sink policy for BitChord TV's DreamPlayer-style AC-3 transcoding.
 * Kept Android-free so every rule can be verified with JVM unit tests.
 */
object TvAc3CodecPolicy {

    /**
     * Compressed surround formats that should be decoded via FFmpeg instead of a
     * vendor MediaCodec when AC-3 transcoding is active.
     *
     * Routing `audio/eac3` and `audio/eac3-joc` to FFmpeg guarantees the full
     * 5.1 (6-channel) bed is decoded intact instead of being downmixed to 2.0
     * stereo by a vendor Dolby MediaCodec decoder.
     */
    fun shouldPreferFfmpegDecoder(mimeType: String?, mode: TvAc3TranscodeMode): Boolean = when (mode) {
        TvAc3TranscodeMode.OFF -> false
        TvAc3TranscodeMode.ON -> mimeType == MimeTypes.AUDIO_E_AC3 ||
            mimeType == MimeTypes.AUDIO_E_AC3_JOC ||
            mimeType == MimeTypes.AUDIO_TRUEHD
    }

    /**
     * Whether a compressed bitstream format may pass straight through to the
     * delegate [DefaultAudioSink] instead of being decoded to PCM and encoded to AC-3.
     *
     * When [TvAc3TranscodeMode.OFF], all compressed surround formats (including
     * `E-AC-3` / Dolby Atmos) are allowed to pass through if the receiver supports them.
     * When [TvAc3TranscodeMode.ON], native `AC-3`, `DTS`, and `DTS-HD` pass through
     * untouched while `E-AC-3` / `E-AC-3 JOC` / `TrueHD` decode and transcode to 5.1 AC-3.
     */
    fun passthroughAllowedWithTranscode(mimeType: String?, mode: TvAc3TranscodeMode): Boolean = when (mode) {
        TvAc3TranscodeMode.OFF -> isCompressedSurroundMime(mimeType)
        TvAc3TranscodeMode.ON -> mimeType == MimeTypes.AUDIO_AC3 ||
            mimeType == MimeTypes.AUDIO_DTS ||
            mimeType == MimeTypes.AUDIO_DTS_HD
    }

    fun isCompressedSurroundMime(mimeType: String?): Boolean = when (mimeType) {
        MimeTypes.AUDIO_AC3,
        MimeTypes.AUDIO_E_AC3,
        MimeTypes.AUDIO_E_AC3_JOC,
        MimeTypes.AUDIO_DTS,
        MimeTypes.AUDIO_DTS_HD,
        MimeTypes.AUDIO_TRUEHD -> true
        else -> false
    }

    /**
     * Whether raw linear PCM should be encoded to AC-3 by [Ac3TranscodeSink].
     *
     * When [TvAc3TranscodeMode.OFF], PCM is never transcoded (even if an upmix mode
     * is saved). When [TvAc3TranscodeMode.ON]:
     * - Multichannel streams (`channelCount > 2`, e.g. 5.1 E-AC-3 / Dolby Atmos) are
     *   encoded to 5.1 AC-3 (`640 kbps`) without upmixing.
     * - Stereo / mono streams (`channelCount <= 2`) stay untouched stereo PCM when
     *   [upmixMode] is [TvAc3UpmixMode.OFF], and upmix to 5.1 AC-3 (`640 kbps`) when
     *   an upmix mode is selected.
     */
    fun shouldTranscodePcm(
        sampleMimeType: String?,
        channelCount: Int,
        sampleRate: Int,
        pcmEncoding: Int,
        mode: TvAc3TranscodeMode,
        upmixMode: TvAc3UpmixMode = TvAc3UpmixMode.OFF,
    ): Boolean {
        if (mode == TvAc3TranscodeMode.OFF) return false
        if (sampleRate <= 0 || channelCount <= 0) return false
        if (sampleMimeType != MimeTypes.AUDIO_RAW) return false
        if (Ac3Encoder.pcmBytesPerSample(pcmEncoding) <= 0) return false
        return channelCount > 2 || upmixMode != TvAc3UpmixMode.OFF
    }

    /**
     * Effective upmix mode actually applied to a stream: only mono/stereo (`<= 2 ch`)
     * streams are upmixed; native surround (`> 2 ch`, such as 5.1 E-AC-3 / AC-3)
     * always resolves to [TvAc3UpmixMode.OFF].
     */
    fun effectiveUpmixMode(
        inputChannels: Int,
        upmixMode: TvAc3UpmixMode = TvAc3UpmixMode.OFF,
    ): TvAc3UpmixMode = if (inputChannels <= 2) upmixMode else TvAc3UpmixMode.OFF

    /**
     * Target AC-3 channel count: multichannel streams cap at 5.1 (`6ch`), and
     * mono/stereo streams expand to 5.1 (`6ch`) when [upmixMode] is enabled.
     */
    fun outputChannelCount(
        inputChannels: Int,
        upmixMode: TvAc3UpmixMode = TvAc3UpmixMode.OFF,
    ): Int {
        val ch = inputChannels.coerceAtLeast(1)
        return if (effectiveUpmixMode(ch, upmixMode) != TvAc3UpmixMode.OFF) {
            6
        } else {
            ch.coerceAtMost(6)
        }
    }
}
