package com.music.wavr.desktop.audio

import com.music.wavr.desktop.CrashLog
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine

/**
 * The speakers, via Java Sound's SourceDataLine on the system default device.
 * Reduced from BitChord-Desktop-Revived (GPL-3.0), DesktopAudioSink.kt: the native
 * WASAPI/PulseAudio paths and device picker are not ported (they need a JNI library
 * wavr does not build); the format-negotiation ladder is kept, so an endpoint that
 * refuses float or the source rate still gets a working line.
 *
 * Known limitation, from the original: Java Sound's DirectSound bridge can claim a
 * USB endpoint accepts ordinary PCM and then render silence when the Windows mix
 * format is unusually high (384 kHz / 32-bit float). Rare; logged if writes stall.
 */
internal class JavaSoundSink {

    private var line: SourceDataLine? = null

    /** Reused conversion buffer; only the playback thread touches it. */
    private var staging = ByteArray(0)

    /** Playback gain, applied to the samples rather than to a mixer control. This is the crossfade ramp point. */
    @Volatile
    var gain: Float = 1f

    /** The format the line accepted, valid once [open] has succeeded. */
    var format: PcmFormat = PcmFormat(44_100, 2, 4, isFloat = true)
        private set

    val isOpen: Boolean get() = line != null

    val deviceName: String?
        get() = runCatching { AudioSystem.getMixer(null).mixerInfo?.name?.takeIf(String::isNotBlank) }.getOrNull()

    /** Opens the best line the default mixer will give for [requested]. */
    fun open(requested: PcmFormat): Result<PcmFormat> = runCatching {
        // Only formats at the source's own rate: the decoder always emits the stream's
        // native sample rate and there is no rate converter in this backend, so an
        // accepted-but-different rate would play back at the wrong speed and pitch.
        // A machine that refuses the rate outright fails here and the mpv path takes over.
        val ladder = buildList {
            add(requested)
            if (requested.isFloat) add(requested.copy(bytesPerSample = 2, isFloat = false))
            if (requested.channels != 2) add(requested.copy(channels = 2, bytesPerSample = 2, isFloat = false))
        }
        val accepted = ladder.firstOrNull { AudioSystem.isLineSupported(infoFor(it)) }
            ?: error("no audio line for any supported format")
        val opened = AudioSystem.getLine(infoFor(accepted)) as SourceDataLine
        try {
            // Roughly a fifth of a second in the device's hands.
            opened.open(accepted.toAudioFormat(), accepted.byteRate / 5)
            opened.start()
        } catch (failure: Throwable) {
            runCatching { opened.close() }
            throw failure
        }
        val previous = line
        line = opened
        format = accepted
        closeLine(previous)
        CrashLog.log(
            "ffmpeg output opened: ${deviceName ?: "system default"} · " +
                "${accepted.sampleRate} Hz · ${accepted.channels} ch · " +
                (if (accepted.isFloat) "32-bit float" else "${accepted.bytesPerSample * 8}-bit PCM"),
        )
        accepted
    }

    /** Writes [count] interleaved samples, blocking until the device takes them. */
    fun write(samples: FloatArray, count: Int): Int {
        val target = line ?: return 0
        if (count <= 0) return 0
        val wanted = count * format.bytesPerSample
        return target.write(convert(samples, count), 0, wanted)
    }

    /** Floats to whatever the device accepted, scaled by [gain]. */
    private fun convert(samples: FloatArray, count: Int): ByteArray {
        val current = format
        val bytes = count * current.bytesPerSample
        if (staging.size < bytes) staging = ByteArray(bytes)
        packPcm(samples, count, gain, current, staging)
        return staging
    }

    /** Frames the device has actually rendered — the honest playback position. */
    fun framesPlayed(): Long = line?.longFramePosition ?: 0L

    fun pause() {
        line?.stop()
    }

    fun resume() {
        line?.start()
    }

    /** Throws away what is queued, so a seek is heard at once. */
    fun flush() {
        line?.flush()
    }

    /** Waits for the queue to finish, so the end of a track is not clipped. */
    fun drain() {
        runCatching { line?.drain() }
    }

    fun close() {
        val target = line ?: return
        line = null
        closeLine(target)
    }

    private fun closeLine(target: SourceDataLine?) {
        runCatching {
            target?.stop()
            target?.flush()
            target?.close()
        }
    }

    private fun infoFor(candidate: PcmFormat) =
        DataLine.Info(SourceDataLine::class.java, candidate.toAudioFormat())
}
