package com.music.bitchord.data

import android.content.Context
import androidx.startup.Initializer
import com.music.bitchord.data.settings.TvSettings
import com.music.bitchord.playback.PlaybackServiceHooks
import com.music.bitchord.ui.player.CanvasPlaybackLimits
import com.music.bitchord.ui.tv.DeviceType
import com.music.bitchord.ui.tv.audio.Ac3Encoder
import com.music.bitchord.ui.tv.audio.Ac3TranscodeSink
import com.music.bitchord.ui.tv.audio.TvAc3CodecPolicy
import kotlinx.coroutines.flow.combine

/**
 * Runs once at process start, before any activity or the playback service, so
 * the TV-only hooks into the shared code are in place whichever of them gets
 * there first. Registered in the TV manifest.
 */
class TvStartup : Initializer<Unit> {
    override fun create(context: Context) {
        TvSettings.init(context)
        TvUsbMusic.install()
        PlaybackServiceHooks.wrapAudioSink = { _, baseSink ->
            Ac3TranscodeSink(baseSink)
        }
        PlaybackServiceHooks.preferFfmpegAudioMime = { mimeType ->
            TvAc3CodecPolicy.shouldPreferFfmpegDecoder(mimeType, TvSettings.tvAc3TranscodeMode.value) &&
                Ac3Encoder.ensureLoaded()
        }
        PlaybackServiceHooks.outputReconfigFlow = combine(
            TvSettings.tvAc3TranscodeMode,
            TvSettings.tvAc3UpmixMode,
        ) { mode, upmix -> mode to upmix }
        // A looping canvas clip at 24 fps is plenty behind the player and spares the TV GPU.
        if (DeviceType.isTv(context)) CanvasPlaybackLimits.maxFrameRate = 24
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
