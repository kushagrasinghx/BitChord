package com.music.bitchord.playback.karaoke

import java.io.Closeable
import java.util.concurrent.CancellationException
import kotlin.math.cos
import kotlin.math.sin

internal enum class MdxMode { AUTO, GPU, GPU_FP16, NNAPI, CPU;
    companion object {
        val testOrder = listOf(CPU, GPU, GPU_FP16, NNAPI)
        fun saved(name: String?) = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

internal const val UNAVAILABLE = -1L
internal const val INVALID_AUDIO = -2L

internal fun fastest(times: Map<MdxMode, Long>): MdxMode =
    MdxMode.testOrder.filter { (times[it] ?: 0L) > 0L }.minByOrNull { times.getValue(it) } ?: MdxMode.CPU

// Profile node placement. Registration alone can succeed with every node still on CPU.
private val assignedProvider = Regex(""""provider"\s*:\s*"([^"]+)"""")
internal fun assignedTo(mode: MdxMode, lines: Sequence<String>): Boolean {
    val provider = when (mode) {
        MdxMode.GPU, MdxMode.GPU_FP16 -> "WebGpuExecutionProvider"
        MdxMode.NNAPI -> "NnapiExecutionProvider"
        else -> return false
    }
    return lines.any { line -> assignedProvider.findAll(line).any { it.groupValues[1].equals(provider, true) } }
}

internal interface InstrumentalEngine : Closeable {
    fun run(stereo: Array<FloatArray>, encoded: java.nio.FloatBuffer? = null): Array<FloatArray>
}

internal inline fun <T> tryBackend(action: () -> T, failed: (Throwable) -> T): T =
    try { action() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { failed(e) }
    catch (e: LinkageError) { failed(e) }

/** Retry the same PCM window once. No rewind, no duplicated samples or reset of the crossfade. */
internal class ResilientMdx(
    private var mode: MdxMode,
    private val open: (MdxMode) -> InstrumentalEngine,
    private val fallback: (MdxMode, Throwable) -> Unit,
) : InstrumentalEngine {
    private var engine: InstrumentalEngine? = null

    override fun run(stereo: Array<FloatArray>, encoded: java.nio.FloatBuffer?): Array<FloatArray> {
        fun infer() = (engine ?: open(mode).also { engine = it }).run(stereo, encoded)
        if (mode == MdxMode.CPU) return infer()
        return tryBackend({ infer() }) { error ->
            tryBackend({ close() }) { }
            fallback(mode, error)
            mode = MdxMode.CPU
            infer()
        }
    }

    override fun close() {
        val current = engine
        engine = null
        current?.close()
    }
}

/** Fixed stereo input with two different channels. One MDX window yields five usable seconds. */
internal fun benchmarkInput() = Array(2) { c ->
    FloatArray(MDX_SAMPLES) { i ->
        (0.25 * sin(i * 0.0747) + 0.1 * cos(i * 0.032 * (c + 1)) +
            0.12 * sin(0.13 * i + sin(i * 0.002) * 11)).toFloat()
    }
}

internal fun validAudio(result: Array<FloatArray>, reference: Array<FloatArray>?): Boolean {
    if (result.size != 2 || result.any { it.size != MDX_SAMPLES }) return false
    var energy = 0.0
    var error = 0.0
    for (c in 0..1) for (i in result[c].indices) {
        val v = result[c][i].toDouble()
        val expected = reference?.get(c)?.get(i)?.toDouble() ?: v
        energy += expected * expected
        error += (v - expected) * (v - expected)
    }
    // Reject silence, non-finite output and accelerated results over 5% relative RMS error.
    return energy.isFinite() && energy > 1e-6 && error <= 0.0025 * energy
}

internal fun benchmarkMdx(
    open: (MdxMode) -> InstrumentalEngine,
    checkpoint: (MdxMode, Int) -> Unit,
    report: (MdxMode, Long) -> Unit,
    onFailure: (MdxMode, Throwable) -> Unit,
    clock: () -> Long = System::nanoTime,
    ensureActive: () -> Unit = {},
): Map<MdxMode, Long> {
    val input = benchmarkInput()
    var reference: Array<FloatArray>? = null
    val times = mutableMapOf<MdxMode, Long>()
    for (mode in MdxMode.testOrder) {
        checkpoint(mode, 0)
        val time = tryBackend({
            open(mode).use { engine ->
                // Use the playback pipeline, measuring two consecutive windows together.
                // Exclude graph loading, warm-up, profiling and waveform comparisons.
                MdxPipeline(engine, ensureActive).use bench@{ pipe ->
                    val warm = pipe.submit(input)()
                    if (!validAudio(warm, reference)) return@bench INVALID_AUDIO
                    if (mode == MdxMode.CPU) reference = warm
                    checkpoint(mode, 1)
                    val start = clock()
                    val first = pipe.submit(input)
                    val second = pipe.submit(input)
                    val a = first()
                    checkpoint(mode, 2)
                    val b = second()
                    val ns = clock() - start
                    if (!validAudio(a, reference) || !validAudio(b, reference)) return@bench INVALID_AUDIO
                    (ns / 2_000_000L).coerceAtLeast(1L)
                }
            }
        }) { error ->
            onFailure(mode, error)
            UNAVAILABLE
        }
        check(mode != MdxMode.CPU || time > 0) { "No CPU reference" }
        times[mode] = time
        report(mode, time)
    }
    return times
}
