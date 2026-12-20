package com.music.wavr.desktop.player

import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import java.io.File
import java.util.concurrent.TimeUnit

data class MpvStatus(
    val available: Boolean,
    val executablePath: String?,
    val versionLine: String?,
    val installHint: String,
)

object MpvDiscovery {
    fun discover(customPath: String = ""): MpvStatus {
        val candidates = buildList {
            if (customPath.isNotBlank()) add(File(customPath.trim()))

            // 1. Bundled inside Compose Desktop application resources.
            // CI packages per-OS binaries under resources/<os>/, so check
            // both the resources root and the OS subfolder.
            DesktopPaths.bundledResourcesDir?.let { resDir ->
                val osDir = when (DesktopPaths.os) {
                    DesktopOs.WINDOWS -> "windows"
                    DesktopOs.MACOS -> "macos"
                    DesktopOs.LINUX -> "linux"
                }
                val exe = if (DesktopPaths.os == DesktopOs.WINDOWS) "mpv.exe" else "mpv"
                add(File(resDir, exe))
                add(File(resDir, "mpv/$exe"))
                add(File(resDir, "$osDir/$exe"))
                add(File(resDir, "$osDir/mpv/$exe"))
            }

            // 2. System PATH
            val pathEnv = System.getenv("PATH").orEmpty()
            val exeName = if (DesktopPaths.os == DesktopOs.WINDOWS) "mpv.exe" else "mpv"
            pathEnv.split(File.pathSeparatorChar)
                .filter { it.isNotBlank() }
                .forEach { dir -> add(File(dir, exeName)) }

            // 3. Common OS install paths
            when (DesktopPaths.os) {
                DesktopOs.MACOS -> {
                    add(File("/opt/homebrew/bin/mpv"))
                    add(File("/usr/local/bin/mpv"))
                    add(File("/opt/local/bin/mpv"))
                    add(File("/Applications/mpv.app/Contents/MacOS/mpv"))
                }
                DesktopOs.WINDOWS -> {
                    val progFiles = System.getenv("ProgramFiles") ?: "C:\\Program Files"
                    val localApp = System.getenv("LOCALAPPDATA") ?: ""
                    add(File(progFiles, "mpv\\mpv.exe"))
                    if (localApp.isNotBlank()) {
                        add(File(localApp, "mpv\\mpv.exe"))
                        add(File(localApp, "Microsoft\\WinGet\\Links\\mpv.exe"))
                    }
                    add(File("C:\\mpv\\mpv.exe"))
                }
                DesktopOs.LINUX -> {
                    add(File("/usr/bin/mpv"))
                    add(File("/usr/local/bin/mpv"))
                    add(File("/snap/bin/mpv"))
                }
            }
        }

        val found = candidates.firstOrNull { it.isFile && (DesktopPaths.os == DesktopOs.WINDOWS || it.canExecute()) }
        if (found != null) {
            val ver = readVersion(found.absolutePath)
            return MpvStatus(
                available = true,
                executablePath = found.absolutePath,
                versionLine = ver ?: "mpv detected",
                installHint = "Audio engine ready (${found.absolutePath})",
            )
        }

        val hint = when (DesktopPaths.os) {
            DesktopOs.MACOS -> "Install mpv with: brew install mpv (or set path in Settings)"
            DesktopOs.WINDOWS -> "Install mpv with: winget install mpv.net (or place mpv.exe in app resources / Settings)"
            DesktopOs.LINUX -> "Install mpv with: sudo apt install mpv (or set path in Settings)"
        }
        return MpvStatus(
            available = false,
            executablePath = null,
            versionLine = null,
            installHint = hint,
        )
    }

    private fun readVersion(path: String): String? = runCatching {
        val proc = ProcessBuilder(path, "--version")
            .redirectErrorStream(true)
            .start()
        val line = proc.inputStream.bufferedReader().readLine()?.trim()
        proc.waitFor(2, TimeUnit.SECONDS)
        proc.destroyForcibly()
        line?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
