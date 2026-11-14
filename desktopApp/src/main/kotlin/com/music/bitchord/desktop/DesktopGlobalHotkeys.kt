package com.music.bitchord.desktop

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser.MSG
import com.sun.jna.platform.win32.WinUser.WM_HOTKEY

/**
 * Windows Global System-Wide Hotkeys for Hemu.
 *
 * Catches Ctrl+Alt media combinations even when Hemu is minimized, in tray, or in the background:
 * - Ctrl+Alt+Space : Play / Pause
 * - Ctrl+Alt+Right : Next Track
 * - Ctrl+Alt+Left  : Previous Track
 * - Ctrl+Alt+Up    : Volume Up (+5%)
 * - Ctrl+Alt+Down  : Volume Down (-5%)
 * - Ctrl+Alt+M     : Mute / Unmute
 */
internal object DesktopGlobalHotkeys {
    private const val MOD_ALT = 0x0001
    private const val MOD_CONTROL = 0x0002
    private const val MOD_NOREPEAT = 0x4000

    private const val HOTKEY_PLAY_PAUSE = 101
    private const val HOTKEY_NEXT = 102
    private const val HOTKEY_PREV = 103
    private const val HOTKEY_VOL_UP = 104
    private const val HOTKEY_VOL_DOWN = 105
    private const val HOTKEY_MUTE = 106
    private const val HOTKEY_MINIMIZE = 107

    @Volatile private var started = false

    @Volatile var onPlayPause: (() -> Unit)? = null
    @Volatile var onNext: (() -> Unit)? = null
    @Volatile var onPrevious: (() -> Unit)? = null
    @Volatile var onVolumeUp: (() -> Unit)? = null
    @Volatile var onVolumeDown: (() -> Unit)? = null
    @Volatile var onMute: (() -> Unit)? = null
    @Volatile var onMinimize: (() -> Unit)? = null

    fun start() {
        if (!DesktopPlatform.isWindows || started) return
        started = true

        Thread({
            try {
                val user32 = User32.INSTANCE
                val mods = MOD_CONTROL or MOD_ALT or MOD_NOREPEAT

                // Ctrl+Alt+Space: Play/Pause (VK_SPACE = 0x20)
                user32.RegisterHotKey(null, HOTKEY_PLAY_PAUSE, mods, 0x20)
                // Ctrl+Alt+Right: Next (VK_RIGHT = 0x27)
                user32.RegisterHotKey(null, HOTKEY_NEXT, mods, 0x27)
                // Ctrl+Alt+Left: Prev (VK_LEFT = 0x25)
                user32.RegisterHotKey(null, HOTKEY_PREV, mods, 0x25)
                // Ctrl+Alt+Up: Volume Up (VK_UP = 0x26)
                user32.RegisterHotKey(null, HOTKEY_VOL_UP, mods, 0x26)
                // Ctrl+Alt+Down: Volume Down (VK_DOWN = 0x28)
                user32.RegisterHotKey(null, HOTKEY_VOL_DOWN, mods, 0x28)
                // Ctrl+Alt+M: Mute (VK_M = 0x4D)
                user32.RegisterHotKey(null, HOTKEY_MUTE, mods, 0x4D)
                // Ctrl+Alt+H: Minimize / Hide to tray (VK_H = 0x48)
                user32.RegisterHotKey(null, HOTKEY_MINIMIZE, mods, 0x48)

                val msg = MSG()
                while (user32.GetMessage(msg, null, 0, 0) > 0) {
                    if (msg.message == WM_HOTKEY) {
                        when (msg.wParam.toInt()) {
                            HOTKEY_PLAY_PAUSE -> onPlayPause?.invoke()
                            HOTKEY_NEXT -> onNext?.invoke()
                            HOTKEY_PREV -> onPrevious?.invoke()
                            HOTKEY_VOL_UP -> onVolumeUp?.invoke()
                            HOTKEY_VOL_DOWN -> onVolumeDown?.invoke()
                            HOTKEY_MUTE -> onMute?.invoke()
                            HOTKEY_MINIMIZE -> onMinimize?.invoke()
                        }
                    }
                    user32.TranslateMessage(msg)
                    user32.DispatchMessage(msg)
                }
            } catch (t: Throwable) {
                System.err.println("DesktopGlobalHotkeys error: ${t.message}")
            }
        }, "Hemu-GlobalHotkeys").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
            start()
        }
    }
}
