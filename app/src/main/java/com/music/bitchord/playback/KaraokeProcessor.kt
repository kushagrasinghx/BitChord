package com.music.bitchord.playback

import androidx.media3.common.C
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.karaoke.Instrumental

/** Mix the cached instrumental against the original on the sink's presentation clock.
 * No inference, FFT, work queue or additional latency on the playback thread. */
class KaraokeProcessor {
    @Volatile var enabled = false
    @Volatile var level = 1f
    @Volatile private var music: Instrumental? = null
    @Volatile var running = false
        private set
    var blockTrackUs = C.TIME_UNSET
    val latencyUs = 0L
    private var rate = 0
    private var channels = 0
    private var applied = -1f

    fun setMusic(track: Instrumental?) { music = track }

    fun configure(sampleRate: Int, channelCount: Int) {
        rate = sampleRate
        channels = channelCount
        flush()
    }

    fun process(block: AudioBlock) {
        val track = music
        running = enabled && channels == 2 && rate > 0 && blockTrackUs != C.TIME_UNSET
        if (!running || track == null) {
            applied = -1f
            return
        }
        val target = level.coerceIn(0f, 1f)
        if (applied < 0f) applied = target
        if (applied == 1f && target == 1f) return
        val step = 44100.0 / rate
        var position = (blockTrackUs - track.startUs) * 0.0441
        val delta = 100f / rate
        for (i in 0 until block.frameCount) {
            applied += (target - applied).coerceIn(-delta, delta)
            if (position >= 0 && position < track.frames) {
                val frame = position.toInt()
                val next = minOf(frame + 1, track.frames - 1)
                val fraction = (position - frame).toFloat()
                for (c in 0..1) {
                    val a = track.sample(frame, c)
                    val b = track.sample(next, c)
                    val backing = (a + fraction * (b - a)) / 32768f
                    val index = i * 2 + c
                    block.samples[index] = backing * (1f - applied) + block.samples[index] * applied
                }
            } else if (track.partial && position >= track.frames) {
                // A seek can outrun the control tick. Never leak the original vocals.
                block.samples[i * 2] = 0f
                block.samples[i * 2 + 1] = 0f
            }
            position += step
        }
    }

    fun onStreamBoundary() { music = null }
    fun flush() {
        blockTrackUs = C.TIME_UNSET
        applied = -1f
        running = false
    }
    fun reset() {
        rate = 0
        channels = 0
        flush()
    }
}
