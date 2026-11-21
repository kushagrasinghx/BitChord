package com.music.bitchord.desktop

import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.FloatControl
import javax.sound.sampled.SourceDataLine

/** The speakers, and the negotiation to reach them. */
internal class DesktopAudioSink {

    private var line: SourceDataLine? = null

    /** True while the Windows shared-mode sink owns the output instead of Java Sound. */
    private var windowsOutput = false

    private var windowsBufferBytes = 0

    /** The selection for which [line] was opened, including the blank system-default choice. */
    private var openedForSelection: String? = null

    /** Reused conversion buffer; only the playback thread touches it. */
    private var staging = ByteArray(0)

    /** Kept short: enough to distinguish real samples from a pipeline producing silence. */
    private var diagnosticBlocks = 0

    /** Secondary output workers for multi-device playback (up to 2 secondary devices). */
    private val secondaryWorkers = ConcurrentHashMap<String, SecondaryAudioWorker>()

    /** The format the mixer accepted, valid once [open] has succeeded. */
    var format: DesktopPcmFormat = DesktopPcmFormat(44_100, 2, 2)
        private set

    /** Playback gain, applied to the samples rather than to a mixer control. */
    @Volatile
    var gain: Float = 1f

    val isOpen: Boolean get() = windowsOutput || line != null

    /** Whether the live line already belongs to the choice currently shown in the player. */
    fun isUsingSelection(id: String): Boolean = isOpen && openedForSelection == id

    /** Opens the best line the mixer will give for [requested]. */
    fun open(requested: DesktopPcmFormat): Result<DesktopPcmFormat> = runCatching {
        val selectedDevice = DesktopAudioDevices.selected.value
        if (DesktopPlatform.isWindows) {
            val native = DesktopWindowsAudio.open(selectedDevice, requested)
            if (native.isSuccess) {
                val previous = line
                line = null
                windowsOutput = true
                windowsBufferBytes = native.getOrThrow()
                openedOn = null
                openedForSelection = selectedDevice
                format = requested
                diagnosticBlocks = 0
                closeLine(previous)
                reconcileSecondaryWorkers(requested)
                DesktopTrackLog.log(
                    "audio output opened: ${deviceName ?: "Windows system default"} · " +
                        "${requested.sampleRate} Hz · ${requested.channels} ch · WASAPI shared",
                )
                return@runCatching requested
            }
            DesktopTrackLog.log("WASAPI output unavailable; trying Java Sound: ${native.exceptionOrNull()?.message}")
        }

        if (windowsOutput) {
            DesktopWindowsAudio.close()
            windowsOutput = false
            windowsBufferBytes = 0
        }
        val ladder = buildList {
            add(requested)
            if (requested.isFloat) add(requested.copy(bytesPerSample = 2, isFloat = false))
            for (rate in intArrayOf(48_000, 44_100)) {
                if (rate != requested.sampleRate) {
                    add(requested.copy(sampleRate = rate))
                    add(requested.copy(sampleRate = rate, bytesPerSample = 2, isFloat = false))
                }
            }
            if (requested.channels != 2) add(requested.copy(channels = 2, bytesPerSample = 2, isFloat = false))
        }

        val mixer = DesktopAudioDevices.mixerFor(selectedDevice)
        val supports: (DesktopPcmFormat) -> Boolean = { candidate ->
            if (mixer == null) {
                AudioSystem.isLineSupported(infoFor(candidate))
            } else {
                runCatching { mixer.isLineSupported(infoFor(candidate)) }.getOrDefault(false)
            }
        }
        val accepted = ladder.firstOrNull(supports)
            ?: error("no audio line for any supported format")

        val opened = if (mixer == null) {
            AudioSystem.getLine(infoFor(accepted)) as SourceDataLine
        } else {
            mixer.getLine(infoFor(accepted)) as SourceDataLine
        }
        try {
            opened.open(accepted.toAudioFormat(), accepted.byteRate / 5)
            runCatching {
                if (opened.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                    val ctrl = opened.getControl(FloatControl.Type.MASTER_GAIN) as? FloatControl
                    ctrl?.let { it.value = 0.0f.coerceIn(it.minimum, it.maximum) }
                }
            }
            opened.start()
        } catch (failure: Throwable) {
            runCatching { opened.close() }
            throw failure
        }

        val previous = line
        line = opened
        openedOn = mixer?.mixerInfo?.name
        openedForSelection = selectedDevice
        format = accepted
        diagnosticBlocks = 0
        closeLine(previous)
        reconcileSecondaryWorkers(accepted)
        DesktopTrackLog.log(
            "audio output opened: ${deviceName ?: "system default"} · " +
                "${accepted.sampleRate} Hz · ${accepted.channels} ch · " +
                (if (accepted.isFloat) "32-bit float" else "${accepted.bytesPerSample * 8}-bit PCM"),
        )
        accepted
    }

    private fun reconcileSecondaryWorkers(fmt: DesktopPcmFormat) {
        val currentSecondary = DesktopAudioDevices.secondarySelected.value
        val primaryDevice = DesktopAudioDevices.selected.value
        secondaryWorkers.values.forEach { it.close() }
        secondaryWorkers.clear()
        for (id in currentSecondary) {
            if (id != primaryDevice) {
                secondaryWorkers[id] = SecondaryAudioWorker(id, fmt)
            }
        }
    }

    /**
     * What the samples are actually being written to.
     */
    val deviceName: String?
        get() = runCatching {
            if (windowsOutput) {
                DesktopWindowsAudio.deviceName()
            } else {
                line?.let { openedOn ?: AudioSystem.getMixer(null).mixerInfo?.name?.takeIf(String::isNotBlank) }
            }
        }.getOrNull()

    /** The mixer this line was actually opened on, when it was not the system default. */
    private var openedOn: String? = null

    /** How much audio the device is holding, in bytes; 0 before the line is open. */
    val bufferBytes: Int
        get() = if (windowsOutput) windowsBufferBytes else runCatching { line?.bufferSize ?: 0 }.getOrDefault(0)

    /** Writes [count] interleaved samples, blocking until the device takes them. */
    fun write(samples: FloatArray, count: Int): Int {
        if (windowsOutput) {
            val written = DesktopWindowsAudio.write(samples, count, gain)
            diagnose(samples, count, written)
            writeToSecondary(samples, count)
            return written
        }
        val target = line ?: return 0
        if (count <= 0) return 0
        val bytes = convert(samples, count)
        val written = target.write(bytes, 0, count * format.bytesPerSample)
        diagnose(samples, count, written)
        writeToSecondary(samples, count)
        return written
    }

    /** Asynchronously routes identical decoded samples to any active secondary audio devices. */
    private fun writeToSecondary(samples: FloatArray, count: Int) {
        if (count <= 0) return
        val currentSecondary = DesktopAudioDevices.secondarySelected.value
        val primaryDevice = DesktopAudioDevices.selected.value

        // Remove workers for unselected devices
        val activeIds = secondaryWorkers.keys.toSet()
        for (id in activeIds) {
            if (id !in currentSecondary || id == primaryDevice) {
                secondaryWorkers.remove(id)?.close()
            }
        }

        // Start workers for newly added secondary devices
        for (id in currentSecondary) {
            if (id != primaryDevice && !secondaryWorkers.containsKey(id)) {
                secondaryWorkers[id] = SecondaryAudioWorker(id, format)
            }
        }

        // Push samples to each secondary worker's ring-buffer
        for ((_, worker) in secondaryWorkers) {
            worker.submit(samples, count, gain)
        }
    }

    private fun diagnose(samples: FloatArray, count: Int, written: Int) {
        if (diagnosticBlocks < DIAGNOSTIC_BLOCK_LIMIT) {
            diagnosticBlocks++
            val peak = (0 until minOf(count, samples.size)).maxOfOrNull { kotlin.math.abs(samples[it]) } ?: 0f
            if (peak > AUDIBLE_SIGNAL_FLOOR || diagnosticBlocks == DIAGNOSTIC_BLOCK_LIMIT) {
                DesktopTrackLog.log(
                    "audio output signal: peak=${"%.4f".format(java.util.Locale.ROOT, peak)} " +
                        "gain=${"%.2f".format(java.util.Locale.ROOT, gain)} wrote=$written bytes",
                )
                diagnosticBlocks = DIAGNOSTIC_BLOCK_LIMIT
            }
        }
    }

    /** Floats to whatever the device accepted, scaled by [gain]. */
    private fun convert(samples: FloatArray, count: Int): ByteArray {
        val current = format
        val volume = gain
        val bytes = count * current.bytesPerSample
        if (staging.size < bytes) staging = ByteArray(bytes)
        val out = staging

        when {
            current.isFloat -> for (index in 0 until count) {
                writeIntLe(out, index * 4, (samples[index] * volume).toRawBits())
            }
            current.bytesPerSample == 4 -> for (index in 0 until count) {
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
        return out
    }

    private fun writeIntLe(buffer: ByteArray, at: Int, value: Int) {
        buffer[at] = value.toByte()
        buffer[at + 1] = (value shr 8).toByte()
        buffer[at + 2] = (value shr 16).toByte()
        buffer[at + 3] = (value shr 24).toByte()
    }

    /** Frames the device has actually rendered — the honest playback position. */
    fun framesPlayed(): Long =
        if (windowsOutput) DesktopWindowsAudio.framesPlayed() else line?.longFramePosition ?: 0L

    fun pause() {
        if (windowsOutput) DesktopWindowsAudio.pause() else line?.stop()
        secondaryWorkers.values.forEach { it.pause() }
    }

    fun resume() {
        if (windowsOutput) DesktopWindowsAudio.resume() else line?.start()
        secondaryWorkers.values.forEach { it.resume() }
    }

    /** Throws away what is queued, so a seek is heard at once. */
    fun flush() {
        if (windowsOutput) DesktopWindowsAudio.flush() else line?.flush()
        secondaryWorkers.values.forEach { it.flush() }
    }

    /** Waits for the queue to finish, so the end of a track is not clipped. */
    fun drain() {
        if (windowsOutput) DesktopWindowsAudio.drain() else runCatching { line?.drain() }
        secondaryWorkers.values.forEach { it.drain() }
    }

    fun close() {
        secondaryWorkers.values.forEach { it.close() }
        secondaryWorkers.clear()
        if (windowsOutput) {
            DesktopWindowsAudio.close()
            windowsOutput = false
            windowsBufferBytes = 0
            openedOn = null
            openedForSelection = null
            diagnosticBlocks = 0
            return
        }
        val target = line ?: return
        line = null
        openedOn = null
        openedForSelection = null
        diagnosticBlocks = 0
        closeLine(target)
    }

    private fun closeLine(target: SourceDataLine?) {
        if (target == null) return
        runCatching {
            target.stop()
            target.flush()
            target.close()
        }
    }

    private fun infoFor(candidate: DesktopPcmFormat) =
        DataLine.Info(SourceDataLine::class.java, candidate.toAudioFormat())

    private companion object {
        const val DIAGNOSTIC_BLOCK_LIMIT = 50
        const val AUDIBLE_SIGNAL_FLOOR = 0.001f
    }
}

/**
 * Dedicated background worker for a secondary audio output device.
 * Operates with an asynchronous ring buffer to prevent audio thread blocking or clock drift stalls,
 * with per-device gain scaling, delay compensation, and isolated fault recovery.
 */
private class SecondaryAudioWorker(
    val deviceId: String,
    val sourceFormat: DesktopPcmFormat,
) {
    @Volatile var isRunning = true
    @Volatile var isPaused = false
    private val lock = java.lang.Object()
    private var line: SourceDataLine? = null
    private var targetFormat: DesktopPcmFormat = sourceFormat

    // Ring buffer holding ~1.5 seconds of float samples
    private val bufferCapacity = maxOf(sourceFormat.sampleRate * sourceFormat.channels * 3 / 2, 4096)
    private val ringBuffer = FloatArray(bufferCapacity)
    private var writePos = 0
    private var readPos = 0
    private var availableSamples = 0
    private var accumulatedDelaySamples = 0

    private val thread: Thread

    init {
        DesktopAudioDevices.setDeviceStatus(deviceId, DeviceOutputStatus.CONNECTING)
        thread = Thread({ runWorker() }, "Hemu-SecondaryAudio-$deviceId").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    fun submit(samples: FloatArray, count: Int, masterGain: Float) {
        if (!isRunning || count <= 0) return
        val deviceVol = DesktopAudioDevices.getDeviceVolume(deviceId)
        val effectiveGain = masterGain * deviceVol

        synchronized(lock) {
            for (i in 0 until count) {
                if (availableSamples >= bufferCapacity) {
                    // Buffer overrun: discard oldest sample to prevent latency drift
                    readPos = (readPos + 1) % bufferCapacity
                    availableSamples--
                }
                ringBuffer[writePos] = samples[i] * effectiveGain
                writePos = (writePos + 1) % bufferCapacity
                availableSamples++
            }
            lock.notifyAll()
        }
    }

    private fun runWorker() {
        try {
            val mixer = DesktopAudioDevices.mixerFor(deviceId)
            val ladder = buildList {
                add(sourceFormat)
                if (sourceFormat.isFloat) add(sourceFormat.copy(bytesPerSample = 2, isFloat = false))
                for (rate in intArrayOf(48_000, 44_100)) {
                    if (rate != sourceFormat.sampleRate) {
                        add(sourceFormat.copy(sampleRate = rate))
                        add(sourceFormat.copy(sampleRate = rate, bytesPerSample = 2, isFloat = false))
                    }
                }
                if (sourceFormat.channels != 2) add(sourceFormat.copy(channels = 2, bytesPerSample = 2, isFloat = false))
            }
            val supports: (DesktopPcmFormat) -> Boolean = { candidate ->
                if (mixer == null) {
                    AudioSystem.isLineSupported(DataLine.Info(SourceDataLine::class.java, candidate.toAudioFormat()))
                } else {
                    runCatching { mixer.isLineSupported(DataLine.Info(SourceDataLine::class.java, candidate.toAudioFormat())) }.getOrDefault(false)
                }
            }
            val accepted = ladder.firstOrNull(supports)
                ?: error("no supported audio line for device $deviceId")

            val openedLine = if (mixer == null) {
                AudioSystem.getLine(DataLine.Info(SourceDataLine::class.java, accepted.toAudioFormat())) as SourceDataLine
            } else {
                mixer.getLine(DataLine.Info(SourceDataLine::class.java, accepted.toAudioFormat())) as SourceDataLine
            }

            openedLine.open(accepted.toAudioFormat(), accepted.byteRate / 5)
            runCatching {
                if (openedLine.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                    val ctrl = openedLine.getControl(FloatControl.Type.MASTER_GAIN) as? FloatControl
                    ctrl?.let { it.value = 0.0f.coerceIn(it.minimum, it.maximum) }
                }
            }
            openedLine.start()
            line = openedLine
            targetFormat = accepted
            DesktopAudioDevices.setDeviceStatus(deviceId, DeviceOutputStatus.ACTIVE)
            DesktopTrackLog.log("Secondary audio device active: $deviceId (${accepted.sampleRate} Hz, ${accepted.channels} ch)")

            val chunkFloats = 1024
            val localBuffer = FloatArray(chunkFloats)
            val byteBuffer = ByteArray(chunkFloats * accepted.bytesPerSample)

            while (isRunning) {
                if (isPaused) {
                    openedLine.stop()
                    synchronized(lock) {
                        while (isPaused && isRunning) {
                            lock.wait(200)
                        }
                    }
                    if (isRunning) openedLine.start()
                }

                val delayMs = DesktopAudioDevices.getDeviceDelay(deviceId)
                val requiredDelaySamples = (delayMs * sourceFormat.sampleRate * sourceFormat.channels / 1000).toInt()

                var samplesToRead = 0
                synchronized(lock) {
                    while (isRunning && !isPaused && availableSamples < (if (accumulatedDelaySamples < requiredDelaySamples) requiredDelaySamples else chunkFloats)) {
                        lock.wait(50)
                    }
                    if (!isRunning) return@synchronized
                    accumulatedDelaySamples = requiredDelaySamples
                    samplesToRead = minOf(chunkFloats, availableSamples)
                    for (i in 0 until samplesToRead) {
                        localBuffer[i] = ringBuffer[readPos]
                        readPos = (readPos + 1) % bufferCapacity
                        availableSamples--
                    }
                }

                if (samplesToRead > 0) {
                    val outputFloats: FloatArray
                    val outputCount: Int
                    if (targetFormat.sampleRate != sourceFormat.sampleRate) {
                        val ratio = targetFormat.sampleRate.toDouble() / sourceFormat.sampleRate.toDouble()
                        val resampledCount = (samplesToRead * ratio).toInt()
                        outputFloats = FloatArray(resampledCount)
                        val channels = sourceFormat.channels
                        val framesIn = samplesToRead / channels
                        val framesOut = resampledCount / channels
                        for (ch in 0 until channels) {
                            for (f in 0 until framesOut) {
                                val srcIndex = (f / ratio).toFloat()
                                val i0 = srcIndex.toInt().coerceIn(0, framesIn - 1)
                                val i1 = (i0 + 1).coerceIn(0, framesIn - 1)
                                val frac = srcIndex - i0
                                val s0 = localBuffer[i0 * channels + ch]
                                val s1 = localBuffer[i1 * channels + ch]
                                outputFloats[f * channels + ch] = s0 + frac * (s1 - s0)
                            }
                        }
                        outputCount = framesOut * channels
                    } else {
                        outputFloats = localBuffer
                        outputCount = samplesToRead
                    }

                    val outBytes = if (byteBuffer.size < outputCount * targetFormat.bytesPerSample) {
                        ByteArray(outputCount * targetFormat.bytesPerSample)
                    } else {
                        byteBuffer
                    }
                    writeSamplesToBytes(outputFloats, outputCount, targetFormat, outBytes)
                    openedLine.write(outBytes, 0, outputCount * targetFormat.bytesPerSample)
                }
            }
        } catch (e: Throwable) {
            DesktopTrackLog.log("Secondary audio line disconnected/error ($deviceId): ${e.message}")
            DesktopAudioDevices.setDeviceStatus(deviceId, DeviceOutputStatus.ERROR)
        } finally {
            closeLine()
        }
    }

    private fun writeSamplesToBytes(samples: FloatArray, count: Int, fmt: DesktopPcmFormat, out: ByteArray) {
        when {
            fmt.isFloat -> for (index in 0 until count) {
                val bits = samples[index].toRawBits()
                out[index * 4] = bits.toByte()
                out[index * 4 + 1] = (bits shr 8).toByte()
                out[index * 4 + 2] = (bits shr 16).toByte()
                out[index * 4 + 3] = (bits shr 24).toByte()
            }
            fmt.bytesPerSample == 4 -> for (index in 0 until count) {
                val scaled = samples[index].coerceIn(-1f, 1f)
                val value = (scaled * Int.MAX_VALUE).toInt()
                out[index * 4] = value.toByte()
                out[index * 4 + 1] = (value shr 8).toByte()
                out[index * 4 + 2] = (value shr 16).toByte()
                out[index * 4 + 3] = (value shr 24).toByte()
            }
            else -> for (index in 0 until count) {
                val scaled = samples[index].coerceIn(-1f, 1f)
                val value = (scaled * 32_767f).toInt()
                val at = index * 2
                out[at] = value.toByte()
                out[at + 1] = (value shr 8).toByte()
            }
        }
    }

    fun pause() {
        isPaused = true
    }

    fun resume() {
        isPaused = false
        synchronized(lock) { lock.notifyAll() }
    }

    fun flush() {
        synchronized(lock) {
            writePos = 0
            readPos = 0
            availableSamples = 0
            accumulatedDelaySamples = 0
            lock.notifyAll()
        }
        runCatching { line?.flush() }
    }

    fun drain() {
        runCatching { line?.drain() }
    }

    fun close() {
        isRunning = false
        synchronized(lock) { lock.notifyAll() }
        closeLine()
    }

    private fun closeLine() {
        val l = line
        line = null
        if (l != null) {
            runCatching {
                l.stop()
                l.flush()
                l.close()
            }
        }
        DesktopAudioDevices.setDeviceStatus(deviceId, DeviceOutputStatus.DISCONNECTED)
    }
}

/** The same format in JavaSound's vocabulary. */
internal fun DesktopPcmFormat.toAudioFormat(): AudioFormat = AudioFormat(
    if (isFloat) AudioFormat.Encoding.PCM_FLOAT else AudioFormat.Encoding.PCM_SIGNED,
    sampleRate.toFloat(),
    bytesPerSample * 8,
    channels,
    frameBytes,
    sampleRate.toFloat(),
    false,
)
