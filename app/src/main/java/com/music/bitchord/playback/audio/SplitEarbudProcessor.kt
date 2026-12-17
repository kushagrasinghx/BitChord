package com.music.bitchord.playback.audio

import kotlin.math.exp

/**
 * Last-stage Float32 processor for **Split Earbud Mode**.
 *
 * When active (`LEFT_ONLY` or `RIGHT_ONLY`), downmixes the audio block to mono
 * (`sum / channelCount`), applies a smoothed per-channel gain, writes the
 * result strictly to the target ear (`0` = Left, `1` = Right), and writes
 * exact digital silence (`0.0f`) to every other channel.
 *
 * When [mode] is [Mode.OFF], [process] returns immediately without reading or
 * modifying any sample, preserving bit-exactness across the rest of [DspChain].
 */
class SplitEarbudProcessor : FloatAudioProcessor {

    enum class Mode {
        OFF,
        LEFT_ONLY,
        RIGHT_ONLY,
    }

    @Volatile
    var mode: Mode = Mode.OFF
        set(value) {
            if (field != value) {
                field = value
                snapGain = true
            }
        }

    /** Software gain applied to this ear channel (`0.0..1.0`). */
    @Volatile
    var gain: Float = 1.0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    val isActive: Boolean
        get() = mode != Mode.OFF

    private var sampleRate: Int = 0
    private var channelCount: Int = 0
    private var currentGain: Float = 1.0f
    private var glideCoeff: Float = 1.0f

    @Volatile
    private var snapGain: Boolean = true

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        glideCoeff = if (sampleRate > 0) {
            (1.0 - exp(-1.0 / (GLIDE_SECONDS * sampleRate))).toFloat()
        } else {
            1.0f
        }
        snapGain = true
    }

    override fun process(block: AudioBlock) {
        val currentMode = mode
        if (currentMode == Mode.OFF) return
        val frames = block.frameCount
        val channels = block.channelCount
        if (frames <= 0 || channels <= 0) return

        val target = gain
        var g = if (snapGain) {
            snapGain = false
            target
        } else {
            currentGain
        }
        val coef = glideCoeff
        val samples = block.samples

        if (channels == 1) {
            for (f in 0 until frames) {
                g += (target - g) * coef
                samples[f] *= g
            }
            currentGain = g
            return
        }

        if (channels == 2) {
            if (currentMode == Mode.LEFT_ONLY) {
                for (f in 0 until frames) {
                    g += (target - g) * coef
                    val idx = f * 2
                    val mono = (samples[idx] + samples[idx + 1]) * 0.5f * g
                    samples[idx] = mono
                    samples[idx + 1] = 0f
                }
            } else {
                for (f in 0 until frames) {
                    g += (target - g) * coef
                    val idx = f * 2
                    val mono = (samples[idx] + samples[idx + 1]) * 0.5f * g
                    samples[idx] = 0f
                    samples[idx + 1] = mono
                }
            }
            currentGain = g
            return
        }

        // Multichannel (e.g. 5.1 / 7.1): sum all channels equally into the target ear.
        val invChannels = 1.0f / channels.toFloat()
        val targetChannel = if (currentMode == Mode.LEFT_ONLY) 0 else 1
        for (f in 0 until frames) {
            g += (target - g) * coef
            val base = f * channels
            var sum = 0f
            for (c in 0 until channels) {
                sum += samples[base + c]
                samples[base + c] = 0f
            }
            samples[base + targetChannel] = sum * invChannels * g
        }
        currentGain = g
    }

    override fun flush() {
        snapGain = true
    }

    override fun reset() {
        snapGain = true
        currentGain = gain
    }

    private companion object {
        private const val GLIDE_SECONDS = 0.010
    }
}
