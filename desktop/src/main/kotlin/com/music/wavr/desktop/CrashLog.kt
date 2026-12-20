package com.music.wavr.desktop

import com.music.wavr.desktop.storage.DesktopPaths
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Plain-text log at %APPDATA%\wavr\logs\wavr.log (Windows). Every uncaught exception on any thread is
 * written here with its stack, and the play path leaves breadcrumbs, so a native crash that kills the JVM
 * still shows the last step reached. Never throws.
 */
object CrashLog {
    private val file: File? by lazy {
        runCatching { File(DesktopPaths.dataDir, "logs").apply { mkdirs() }.let { File(it, "wavr.log") } }.getOrNull()
    }

    @Synchronized
    fun log(msg: String) {
        runCatching {
            val f = file ?: return
            if (f.length() > 2_000_000) f.writeText("")
            f.appendText("${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(Date())} [${Thread.currentThread().name}] $msg\n")
        }
    }

    fun error(msg: String, t: Throwable) {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        log("$msg\n$sw")
    }

    fun install() {
        log("wavr start, java ${System.getProperty("java.version")}, os ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
        Thread.setDefaultUncaughtExceptionHandler { th, t -> error("UNCAUGHT on ${th.name}", t) }
    }
}
