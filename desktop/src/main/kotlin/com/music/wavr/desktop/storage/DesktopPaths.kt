package com.music.wavr.desktop.storage

import java.io.File
import java.util.Locale

enum class DesktopOs { MACOS, WINDOWS, LINUX }

object DesktopPaths {
    val os: DesktopOs by lazy {
        val name = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        when {
            name.contains("mac") || name.contains("darwin") -> DesktopOs.MACOS
            name.contains("win") -> DesktopOs.WINDOWS
            else -> DesktopOs.LINUX
        }
    }

    val dataDir: File by lazy {
        val override = System.getenv("WAVR_DATA_DIR")?.takeIf { it.isNotBlank() }
        val dir = when {
            override != null -> File(override)
            os == DesktopOs.MACOS -> File(System.getProperty("user.home"), "Library/Application Support/wavr")
            os == DesktopOs.WINDOWS -> {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home"), "AppData/Roaming").absolutePath
                File(appData, "wavr")
            }
            else -> {
                val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home"), ".local/share").absolutePath
                File(xdg, "wavr")
            }
        }
        dir.apply { mkdirs() }
    }

    val cacheDir: File by lazy {
        val dir = when (os) {
            DesktopOs.MACOS -> File(System.getProperty("user.home"), "Library/Caches/wavr")
            DesktopOs.WINDOWS -> {
                val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home"), "AppData/Local").absolutePath
                File(local, "wavr/cache")
            }
            DesktopOs.LINUX -> {
                val xdg = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                    ?: File(System.getProperty("user.home"), ".cache").absolutePath
                File(xdg, "wavr")
            }
        }
        dir.apply { mkdirs() }
    }

    val bundledResourcesDir: File? by lazy {
        System.getProperty("compose.application.resources.dir")
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isDirectory }
    }
}
