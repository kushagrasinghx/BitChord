package com.music.bitchord.playback

import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.min

/** Offline UVR MDX-Net separation for cached stereo tracks. */
internal class KaraokeSeparator(
    modelPath: String,
    threads: Int,
) : AutoCloseable {
    data class Instrumental(val interleaved: FloatArray, val sampleRate: Int)

    private val handle = UvrMdxNative.create(modelPath, threads)
        .takeIf { it != 0L }
        ?: throw IllegalStateException("Could not initialize the UVR MDX separation model")
    private val outputRate = UvrMdxNative.outputSampleRate(handle)
        .takeIf { it > 0 }
        ?: run {
            UvrMdxNative.destroy(handle)
            throw IllegalStateException("UVR MDX returned an invalid output sample rate")
        }

    /**
     * Run MDX on bounded source windows read from a 16-bit interleaved stereo PCM [pcmFile].
     * Each window has a three-second context overlap; the accompaniment outputs are linearly
     * crossfaded to keep transitions between windows smooth without holding the decoded input in RAM.
     */
    suspend fun separateFile(
        pcmFile: File,
        totalInputFrames: Int,
        inputRate: Double,
        stemIndex: Int = 0,
        onProgress: (Float) -> Unit = {},
    ): Instrumental? {
        if (totalInputFrames <= 0 || inputRate <= 0.0 || !pcmFile.isFile) return null
        val rate = inputRate.toInt()
        val chunkSamples = (15.0 * inputRate).toInt().coerceAtLeast(1)
        val overlapSamples = (3.0 * inputRate).toInt().coerceAtLeast(1)
        val step = (chunkSamples - overlapSamples).coerceAtLeast(1)
        val totalFrames = ceil(outputFrames(totalInputFrames, inputRate, outputRate)).toInt()
        val output = FloatArray(totalFrames * 2)
        val chunks = ((totalInputFrames - 1) / step) + 1
        var done = 0
        var writtenEnd = 0
        var start = 0

        val chunkBytes = ByteArray(chunkSamples * 4)
        val leftChunk = FloatArray(chunkSamples)
        val rightChunk = FloatArray(chunkSamples)

        RandomAccessFile(pcmFile, "r").use { raf ->
            while (start < totalInputFrames) {
                coroutineContext.ensureActive()
                val end = min(totalInputFrames, start + chunkSamples)
                val count = end - start
                val bytesToRead = count * 4
                raf.seek(start.toLong() * 4L)
                raf.readFully(chunkBytes, 0, bytesToRead)

                val shorts = ByteBuffer.wrap(chunkBytes, 0, bytesToRead)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                for (i in 0 until count) {
                    leftChunk[i] = shorts.get() / 32768f
                    rightChunk[i] = shorts.get() / 32768f
                }

                val leftInput = if (count == chunkSamples) leftChunk else leftChunk.copyOf(count)
                val rightInput = if (count == chunkSamples) rightChunk else rightChunk.copyOf(count)
                val separated = UvrMdxNative.separate(
                    handle,
                    leftInput,
                    rightInput,
                    rate,
                    stemIndex,
                ) ?: return null

                val outputStart = (outputFrames(start, inputRate, outputRate)).toInt().coerceIn(0, totalFrames)
                val outputEnd = min(totalFrames, outputStart + separated.size / 2)
                val overlapStart = min(outputStart, writtenEnd)
                val overlapEnd = min(writtenEnd, outputEnd)
                val overlapFrames = overlapEnd - overlapStart

                for (frame in overlapStart until overlapEnd) {
                    val progress = if (overlapFrames <= 1) 1f else
                        (frame - overlapStart).toFloat() / (overlapFrames - 1)
                    val oldGain = 1f - progress
                    val newGain = progress
                    val target = frame * 2
                    val source = (frame - outputStart) * 2
                    output[target] = output[target] * oldGain + separated[source] * newGain
                    output[target + 1] = output[target + 1] * oldGain + separated[source + 1] * newGain
                }
                val copyFrom = maxOf(0, writtenEnd - outputStart)
                if (outputEnd > outputStart + copyFrom) {
                    separated.copyInto(
                        destination = output,
                        destinationOffset = (outputStart + copyFrom) * 2,
                        startIndex = copyFrom * 2,
                        endIndex = (outputEnd - outputStart) * 2,
                    )
                }
                writtenEnd = maxOf(writtenEnd, outputEnd)
                done++
                onProgress(done.toFloat() / chunks)
                if (end == totalInputFrames) break
                start += step
            }
        }
        return Instrumental(output, outputRate)
    }

    /**
     * Run MDX on bounded source windows. Each window has a three-second context overlap; the
     * accompaniment outputs are linearly crossfaded to keep transitions between windows smooth.
     */
    suspend fun separate(
        left: FloatArray,
        right: FloatArray,
        inputRate: Double,
        stemIndex: Int = 0,
        onProgress: (Float) -> Unit = {},
    ): Instrumental? {
        if (left.isEmpty() || left.size != right.size || inputRate <= 0.0) return null
        val rate = inputRate.toInt()
        val chunkSamples = (15.0 * inputRate).toInt().coerceAtLeast(1)
        val overlapSamples = (3.0 * inputRate).toInt().coerceAtLeast(1)
        val step = (chunkSamples - overlapSamples).coerceAtLeast(1)
        val totalFrames = ceil(outputFrames(left.size, inputRate, outputRate)).toInt()
        val output = FloatArray(totalFrames * 2)
        val chunks = ((left.size - 1) / step) + 1
        var done = 0
        var writtenEnd = 0
        var start = 0

        while (start < left.size) {
            coroutineContext.ensureActive()
            val end = min(left.size, start + chunkSamples)
            val separated = UvrMdxNative.separate(
                handle,
                left.copyOfRange(start, end),
                right.copyOfRange(start, end),
                rate,
                stemIndex,
            ) ?: return null
            val outputStart = (outputFrames(start, inputRate, outputRate)).toInt().coerceIn(0, totalFrames)
            val outputEnd = min(totalFrames, outputStart + separated.size / 2)
            val overlapStart = min(outputStart, writtenEnd)
            val overlapEnd = min(writtenEnd, outputEnd)
            val overlapFrames = overlapEnd - overlapStart

            for (frame in overlapStart until overlapEnd) {
                val progress = if (overlapFrames <= 1) 1f else
                    (frame - overlapStart).toFloat() / (overlapFrames - 1)
                val oldGain = 1f - progress
                val newGain = progress
                val target = frame * 2
                val source = (frame - outputStart) * 2
                output[target] = output[target] * oldGain + separated[source] * newGain
                output[target + 1] = output[target + 1] * oldGain + separated[source + 1] * newGain
            }
            val copyFrom = maxOf(0, writtenEnd - outputStart)
            if (outputEnd > outputStart + copyFrom) {
                separated.copyInto(
                    destination = output,
                    destinationOffset = (outputStart + copyFrom) * 2,
                    startIndex = copyFrom * 2,
                    endIndex = (outputEnd - outputStart) * 2,
                )
            }
            writtenEnd = maxOf(writtenEnd, outputEnd)
            done++
            onProgress(done.toFloat() / chunks)
            if (end == left.size) break
            start += step
        }
        return Instrumental(output, outputRate)
    }

    override fun close() = UvrMdxNative.destroy(handle)
}

internal fun outputFrames(inputFrames: Int, inputRate: Double, outputRate: Int): Double =
    inputFrames.toDouble() * outputRate / inputRate
