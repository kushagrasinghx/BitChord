package com.music.bitchord.playback.karaoke

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.music.bitchord.playback.smart.AutomixModels
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class MdxUiState(
    val choice: MdxMode = MdxMode.AUTO,
    val scores: Map<MdxMode, Long> = emptyMap(),
    val testing: Boolean = false,
    val testingMode: MdxMode? = null,
    val pass: Int = 0,
    val stopping: Boolean = false,
    val failed: Boolean = false,
    val fallback: MdxMode? = null,
    val interrupted: MdxMode? = null,
    val last: MdxMode? = null,
) {
    val calibrated get() = MdxMode.testOrder.all { it in scores }
    val selected get() = if (choice == MdxMode.AUTO) fastest(scores) else choice
}

/** One native MDX session at a time, shared by the settings test and the player. */
internal object KaraokeAcceleration {
    private const val TAG = "KaraokeMDX"
    private const val CHOICE = "choice"
    private const val DRIVER = "driver"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val serial = Mutex()
    private lateinit var prefs: SharedPreferences
    private val warm = WarmMdx()
    private var expiry: Job? = null
    private lateinit var assets: android.content.res.AssetManager
    private lateinit var traces: File
    private val ui = MutableStateFlow(MdxUiState())
    val state = ui.asStateFlow()

    fun install(context: Context) {
        assets = context.assets
        traces = File(context.cacheDir, "karaoke-profile")
        prefs = context.getSharedPreferences("karaoke_acceleration", Context.MODE_PRIVATE)
        val version = "2|1.28.0|${AutomixModels.MDX.sha256}|${Build.FINGERPRINT}"
        if (prefs.getString("version", null) != version) {
            val edit = prefs.edit().putString("version", version).remove(DRIVER)
            for (mode in MdxMode.testOrder) edit.remove(mode.name)
            edit.apply()
        }
        // If a driver killed the process during its first dispatch, don't loop on restart.
        val interrupted = prefs.getString(DRIVER, null)?.let { MdxMode.saved(it) }
        if (interrupted != null) prefs.edit().putLong(interrupted.name, UNAVAILABLE).remove(DRIVER).apply()
        val scores = MdxMode.testOrder.filter { prefs.contains(it.name) }
            .associateWith { prefs.getLong(it.name, UNAVAILABLE) }
        ui.value = MdxUiState(MdxMode.saved(prefs.getString(CHOICE, null)), scores, interrupted = interrupted)
    }

    fun trim(deleteWeights: Boolean = false) {
        scope.launch {
            serial.withLock {
                warm.clear()
                if (deleteWeights) File(traces, "hq5-fp16.onnx").delete()
            }
        }
    }

    // Called with serial held. Enforce an idle limit even if the player is still open.
    fun trackFinished() {
        expiry?.cancel()
        expiry = scope.launch {
            delay(7 * 60_000L)
            serial.withLock { warm.clear() }
        }
    }

    fun select(mode: MdxMode) {
        prefs.edit().putString(CHOICE, mode.name).apply()
        ui.update { it.copy(choice = mode, fallback = null, last = null) }
    }

    suspend fun modelPath(test: Boolean = false): String {
        AutomixModels.downloadKaraoke()
        return withTimeoutOrNull(300_000L) {
            var path: String? = null
            while (path == null) {
                if (test && ui.value.stopping) throw StopTest()
                path = runCatching { AutomixModels.path(AutomixModels.MDX) }.getOrNull()
                if (path == null) {
                    check(AutomixModels.state.value != AutomixModels.State.Failed) { "Model unavailable" }
                    delay(500)
                }
            }
            path
        } ?: error("Model download timed out")
    }

    fun startTest() {
        if (!KaraokeDevice.mayRun || !serial.tryLock()) return
        ui.update { it.copy(testing = true, failed = false, stopping = false) }
        scope.launch {
            try {
                val path = modelPath(test = true)
                if (!ui.value.stopping) measure(path, manual = true) {}
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot start MDX test", e)
                ui.update { it.copy(failed = true) }
            } finally {
                ui.update { it.copy(testing = false, stopping = false, testingMode = null) }
                serial.unlock()
            }
        }
    }

    fun cancelTest() {
        ui.update { if (it.testing) it.copy(stopping = true) else it }
    }

    private fun open(path: String, mode: MdxMode): InstrumentalEngine {
        if (mode == MdxMode.CPU) return MdxInstrumental(path)
        if (mode == MdxMode.NNAPI) check(Build.VERSION.SDK_INT >= 29)
        check(traces.isDirectory || traces.mkdirs())
        traces.listFiles()?.filter { it.name.startsWith("placement") }?.forEach { it.delete() }
        val weights = if (mode == MdxMode.GPU_FP16) {
            MdxHalf.materialize(File(path), File(traces, "hq5-fp16.onnx"), assets.open("mdx-hq5.half"))
        } else path
        prefs.edit().putString(DRIVER, mode.name).commit()
        return try {
            val engine = MdxInstrumental(weights, mode, traces)
            object : InstrumentalEngine {
                private var first = true
                override fun run(stereo: Array<FloatArray>, encoded: java.nio.FloatBuffer?): Array<FloatArray> {
                    if (!first) return engine.run(stereo, encoded)
                    return try { engine.run(stereo, encoded) } finally {
                        first = false
                        prefs.edit().remove(DRIVER).apply()
                    }
                }
                override fun close() {
                    if (first) prefs.edit().remove(DRIVER).apply()
                    engine.close()
                }
            }
        } catch (e: Throwable) {
            prefs.edit().remove(DRIVER).apply()
            throw e
        }
    }

    private class StopTest : CancellationException()

    private suspend fun measure(path: String, manual: Boolean, progress: (MdxMode) -> Unit): Boolean {
        val ctx = currentCoroutineContext()
        warm.clear()
        val previous = ui.value
        ui.update { it.copy(testing = true, scores = emptyMap(), failed = false, fallback = null) }
        var completed = false
        try {
            val times = benchmarkMdx(
                open = { mode ->
                    check(manual || mode != previous.interrupted) { "Previous driver launch interrupted" }
                    open(path, mode)
                },
                ensureActive = {
                    ctx.ensureActive()
                    if (ui.value.stopping) throw StopTest()
                },
                checkpoint = { mode, pass ->
                    ctx.ensureActive()
                    if (ui.value.stopping) throw StopTest()
                    ui.update { it.copy(testingMode = mode, pass = pass) }
                    progress(mode)
                },
                report = { mode, time -> ui.update { it.copy(scores = it.scores + (mode to time)) } },
                onFailure = { mode, err -> Log.w(TAG, "HQ 5 test unavailable on $mode", err) },
            )
            ctx.ensureActive()
            if (ui.value.stopping) throw StopTest()
            val edit = prefs.edit()
            times.forEach { (mode, ms) -> edit.putLong(mode.name, ms) }
            if (previous.choice == MdxMode.GPU_FP16 && times.getValue(MdxMode.GPU_FP16) <= 0) {
                edit.putString(CHOICE, MdxMode.AUTO.name)
                ui.update { it.copy(choice = MdxMode.AUTO) }
            }
            edit.apply()
            completed = true
            return true
        } catch (_: StopTest) {
            return false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "HQ 5 test failed", e)
            ui.update { it.copy(failed = true) }
            if (!manual) throw e
            return false
        } finally {
            ui.update {
                it.copy(testing = false, testingMode = null, stopping = false,
                    scores = if (completed) it.scores else previous.scores,
                    interrupted = if (completed && manual) null else previous.interrupted)
            }
        }
    }

    /** Called with serial held. Cache hits bypass calibration as well as model loading. */
    suspend fun engine(path: String, progress: (MdxMode) -> Unit): InstrumentalEngine {
        expiry?.cancel()
        val choice = ui.value.choice
        val calibrated = (choice != MdxMode.AUTO && choice != MdxMode.GPU_FP16) || ui.value.calibrated || measure(path, false, progress)
        val requested = when {
            !calibrated -> MdxMode.CPU
            choice == MdxMode.AUTO -> fastest(ui.value.scores)
            else -> choice
        }
        val ctx = currentCoroutineContext()
        ui.update { it.copy(last = null, fallback = null) }
        return ResilientMdx(requested, open = { mode ->
            ctx.ensureActive()
            check(mode != ui.value.interrupted) { "Driver interrupted, run a new test" }
            if (mode == MdxMode.GPU_FP16) check((ui.value.scores[mode] ?: 0L) > 0L)
            warm.acquire(path, mode) { open(path, mode) }.also { ui.update { s -> s.copy(last = mode) } }
        }, fallback = { mode, error ->
            ctx.ensureActive()
            Log.w(TAG, "Falling back from $mode to CPU", error)
            prefs.edit().putLong(mode.name, UNAVAILABLE).apply()
            ui.update { it.copy(scores = it.scores + (mode to UNAVAILABLE), fallback = mode) }
        })
    }
}
