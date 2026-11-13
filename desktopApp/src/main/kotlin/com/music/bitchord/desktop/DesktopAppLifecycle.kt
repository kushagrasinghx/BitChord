package com.music.bitchord.desktop

import kotlin.system.exitProcess

/**
 * Handles graceful shutdown of the desktop application, ensuring audio playback and native
 * audio threads are stopped before process exit.
 */
internal object DesktopAppLifecycle {

    var onShutdown: (() -> Unit)? = null

    fun shutdown() {
        runCatching { onShutdown?.invoke() }
        runCatching { DesktopWindowsMedia.stop() }
        runCatching { DesktopAwtTray.stop() }
        exitProcess(0)
    }
}
