package com.music.bitchord.playback.karaoke

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.providers.NNAPIFlags
import java.io.File
import java.util.EnumSet
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** UVR-MDX-NET Inst HQ 5. All transforms and inference run on the preparation worker. */
internal class MdxInstrumental(
    path: String,
    private val mode: MdxMode = MdxMode.CPU,
    private val traceDir: File? = null,
) : InstrumentalEngine {
    private var verifyPlacement = mode != MdxMode.CPU
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        it.setCPUArenaAllocator(false)
        it.setMemoryPatternOptimization(true)
        if (verifyPlacement) {
            // Fixed shapes let both accelerator drivers compile the batch ahead of time.
            it.setSymbolicDimensionValue("batch_size", 1L)
            val providers = OrtEnvironment.getAvailableProviders()
            when (mode) {
                MdxMode.GPU, MdxMode.GPU_FP16 -> {
                    check(OrtProvider.WEBGPU in providers) { "WebGPU unavailable" }
                    it.addWebGPU(emptyMap())
                }
                MdxMode.NNAPI -> {
                    check(OrtProvider.NNAPI in providers) { "NNAPI unavailable" }
                    it.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
                }
                else -> error("Select a concrete backend first")
            }
            it.enableProfiling(File(checkNotNull(traceDir), "placement").absolutePath)
        }
        env.createSession(path, it)
    }
    private val fft = MdxSpectrum()
    private val rawInput by lazy { mdxBuffer() }
    private val output = mdxBuffer()
    private val shape = longArrayOf(1, 4, BINS.toLong(), FRAMES.toLong())

    override fun run(stereo: Array<FloatArray>, encoded: FloatBuffer?): Array<FloatArray> {
        val input = encoded ?: rawInput.also { fft.encode(stereo, it) }
        OnnxTensor.createTensor(env, input, shape).use { x ->
            OnnxTensor.createTensor(env, output, shape).use { y ->
                session.run(mapOf("input" to x), mapOf("output" to y)).close()
            }
        }
        if (verifyPlacement) {
            verifyPlacement = false
            val trace = File(session.endProfiling())
            check(trace.parentFile == traceDir && trace.name.startsWith("placement"))
            try {
                check(trace.useLines { assignedTo(mode, it) }) { "No MDX nodes ran on $mode" }
            } finally {
                trace.delete()
            }
        }
        val result = fft.decode(output)
        check(result.all { channel -> channel.all { it.isFinite() } }) { "Invalid MDX output" }
        return result
    }

    override fun close() = session.close()
}

private const val N = 5120
private const val HOP = 1024
private const val FRAMES = 256
private const val BINS = N / 2
internal const val MDX_SAMPLES = (FRAMES - 1) * HOP

internal fun mdxBuffer(): FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * BINS * FRAMES)
    .order(ByteOrder.nativeOrder()).asFloatBuffer()

/** Periodic Hann, centered frames, L real/imag then R real/imag. Nyquist is omitted. */
internal class MdxSpectrum {
    private val hann = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }
    private val norm = FloatArray(MDX_SAMPLES).apply {
        for (f in 0 until FRAMES) for (j in 0 until N) {
            val i = f * HOP + j - BINS
            if (i in indices) this[i] += hann[j] * hann[j]
        }
    }
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val a = FloatArray(N)
    private val b = FloatArray(N)
    private val rev = IntArray(HOP) { Integer.reverse(it) ushr 22 }
    private val co = FloatArray(N) { cos(2 * PI * it / N).toFloat() }
    private val si = FloatArray(N) { -sin(2 * PI * it / N).toFloat() }
    private val twiddle = IntArray(5 * N) { (it % N) * (it / N) % N }

    // 5120 = 5 x 1024. Five decimated radix-2 transforms, then a five-way butterfly.
    private fun transform(inverse: Boolean) {
        for (r in 0..4) {
            val base = r * HOP
            for (j in 0 until HOP) {
                val i = 5 * rev[j] + r
                a[base + j] = re[i]
                b[base + j] = if (inverse) -im[i] else im[i]
            }
            var half = 1
            while (half < HOP) {
                val stride = N / (half * 2)
                var start = base
                while (start < base + HOP) {
                    for (j in 0 until half) {
                        val u = start + j
                        val v = u + half
                        val k = j * stride
                        val x = a[v] * co[k] - b[v] * si[k]
                        val y = a[v] * si[k] + b[v] * co[k]
                        a[v] = a[u] - x
                        b[v] = b[u] - y
                        a[u] += x
                        b[u] += y
                    }
                    start += 2 * half
                }
                half *= 2
            }
        }
        for (k in 0 until N) {
            var j = k % HOP
            var x = a[j]
            var y = b[j]
            for (r in 1..4) {
                j += HOP
                val w = twiddle[r * N + k]
                x += a[j] * co[w] - b[j] * si[w]
                y += a[j] * si[w] + b[j] * co[w]
            }
            re[k] = if (inverse) x / N else x
            im[k] = if (inverse) -y / N else y
        }
    }

    // Pack the real left and right channels as one complex transform. Recover
    // both spectra from the positive and negative frequencies before inference.
    fun encode(stereo: Array<FloatArray>, out: FloatBuffer) {
        require(stereo.size == 2 && stereo.all { it.size == MDX_SAMPLES })
        val plane = BINS * FRAMES
        for (f in 0 until FRAMES) {
            for (j in 0 until N) {
                val i = f * HOP + j - BINS
                val at = when {
                    i < 0 -> -i
                    i >= MDX_SAMPLES -> 2 * (MDX_SAMPLES - 1) - i
                    else -> i
                }
                re[j] = hann[j] * stereo[0][at]
                im[j] = hann[j] * stereo[1][at]
            }
            transform(false)
            // The first three bins stay zero in the reusable direct input.
            for (k in 3 until BINS) {
                val p = k * FRAMES + f
                out.put(p, (re[k] + re[N-k]) * 0.5f)
                out.put(p + plane, (im[k] - im[N-k]) * 0.5f)
                out.put(p + 2 * plane, (im[k] + im[N-k]) * 0.5f)
                out.put(p + 3 * plane, (re[N-k] - re[k]) * 0.5f)
            }
        }
    }

    fun decode(data: FloatBuffer): Array<FloatArray> {
        val result = Array(2) { FloatArray(MDX_SAMPLES) }
        val plane = BINS * FRAMES
        for (f in 0 until FRAMES) {
            re[0] = data.get(f)
            im[0] = data.get(f + 2 * plane)
            for (k in 1 until BINS) {
                val p = k * FRAMES + f
                val lr = data.get(p)
                val li = data.get(p + plane)
                val rr = data.get(p + 2 * plane)
                val ri = data.get(p + 3 * plane)
                re[k] = lr - ri
                im[k] = li + rr
                re[N-k] = lr + ri
                im[N-k] = rr - li
            }
            re[BINS] = 0f
            im[BINS] = 0f
            transform(true)
            for (j in 0 until N) {
                val i = f * HOP + j - BINS
                if (i in norm.indices) {
                    result[0][i] += re[j] * hann[j]
                    result[1][i] += im[j] * hann[j]
                }
            }
        }
        for (channel in result) for (i in channel.indices) channel[i] /= norm[i]
        return result
    }
}
