package com.music.wavr.desktop.automix

import com.music.bitchord.playback.smart.AnalysisLog
import com.music.bitchord.playback.smart.NativeAnalysisLibrary
import com.music.wavr.desktop.CrashLog
import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Unpacks what the analyser needs out of the jar, once per install.
 * Ported from BitChord-Desktop-Revived (GPL-3.0), DesktopAnalysisRuntime.kt;
 * the unpacked home lives under wavr's own data dir.
 */
internal object AnalysisRuntime {

    /** Where unpacked resources live, alongside wavr's other data. */
    private val home: Path by lazy {
        DesktopPaths.dataDir.resolve("analysis").toPath()
    }

    fun legacyHome(): Path = home

    /** Where unpacked resources and cached analyses live. */
    fun analysisHome(): java.io.File = home.toFile().also { Files.createDirectories(home) }

    /**
     * Whether analysis can run in this build. wavr measures with the ONNX Java runtime
     * (com.microsoft.onnxruntime), so availability means the runtime itself loads.
     */
    val available: Boolean by lazy {
        ensureStarted()
        runCatching { ai.onnxruntime.OrtEnvironment.getEnvironment() }
            .onFailure { CrashLog.log("automix: ONNX runtime unavailable; Automix analysis will not run: ${it.message}") }
            .isSuccess
    }

    fun ensureStarted() { installation.value }

    private val installation = lazy {
        AnalysisLog.install { message, error ->
            CrashLog.log(if (error == null) message else "$message: ${error.message}" + hintFor(error))
        }
        NativeAnalysisLibrary.install {
            // The Kotlin/ONNX analysis path (BeatTracker/VocalTracker over the ONNX
            // Runtime Java jar) needs no native library; this load is for the optional
            // C++ loopmix analyser, which wavr's desktop build does not ship yet.
            // `mapLibraryName` gives `libbitchord_analysis.so` on Linux and
            // `bitchord_analysis.dll` on Windows.
            val fileName = System.mapLibraryName(NativeAnalysisLibrary.LIBRARY_NAME)
            System.load(unpack("/native/$fileName", fileName).toString())
        }
    }

    /** A sentence worth adding to a failure whose real cause is off-screen. */
    private fun hintFor(error: Throwable): String {
        if (DesktopPaths.os != DesktopOs.WINDOWS) return ""
        val text = generateSequence(error, Throwable::cause).mapNotNull { it.message }.joinToString(" ")
        val missingRuntime = "dependent libraries" in text ||
            "OrtSession" in text ||
            "onnxruntime" in text && "UnsatisfiedLink" in error::class.java.simpleName
        return if (missingRuntime) {
            " - install the Microsoft Visual C++ Redistributable (x64); ONNX Runtime is built against it"
        } else {
            ""
        }
    }

    /**
     * Unpacks and loads a native library that travels in the jar.
     *
     * The analyser's own load goes through [NativeAnalysisLibrary]; this is the
     * same unpack for anything else that ships beside it, so there is one place
     * that knows where the jar keeps them.
     */
    fun loadNative(name: String) {
        val fileName = System.mapLibraryName(name)
        System.load(unpack("/native/$fileName", fileName).toString())
    }

    /** The absolute path of a model, unpacked on first use. */
    fun modelPath(asset: String): String = unpack("/models/$asset", asset).toString()

    /**
     * Copies a classpath resource to [name] under [home], skipping the copy when the file already
     * there is the same size and no older than the resource.
     *
     * Size alone is not enough: a rebuilt library can come out byte-for-byte the same length as the
     * one it replaces, and the stale copy was then loaded forever - a native fix that never ran.
     */
    private fun unpack(resource: String, name: String): Path {
        Files.createDirectories(home)
        val target = home.resolve(name)
        val stream = javaClass.getResourceAsStream(resource)
            ?: error("$resource is missing from this build")
        stream.use { input ->
            val connection = javaClass.getResource(resource)?.openConnection()
            val expected = connection?.contentLengthLong ?: -1L
            val builtAt = connection?.lastModified ?: 0L
            if (Files.exists(target) && expected > 0 && Files.size(target) == expected &&
                Files.getLastModifiedTime(target).toMillis() >= builtAt
            ) {
                return target
            }
            val partial = home.resolve("$name.partial")
            Files.copy(input, partial, StandardCopyOption.REPLACE_EXISTING)
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
        }
        return target
    }
}
