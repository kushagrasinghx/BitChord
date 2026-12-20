package com.music.wavr.desktop.services

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.io.Closeable

/**
 * Windows-only extras ported from ytm-rs (hotkeys.rs, awake.rs, autostart.rs). Every call is a no-op elsewhere.
 * Compile-verified only: this was written on Linux and has NOT been run on a Windows machine.
 */
object WindowsIntegration {
    val isWindows = System.getProperty("os.name").lowercase().contains("win")

    // ---- Autostart: HKCU\Software\Microsoft\Windows\CurrentVersion\Run ------------------
    private const val RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"

    fun setAutostart(on: Boolean) {
        if (!isWindows) return
        runCatching {
            val cmd = if (on) {
                val exe = ProcessHandle.current().info().command().orElse(null) ?: return
                listOf("reg", "add", RUN_KEY, "/v", "wavr", "/t", "REG_SZ", "/d", "\"$exe\"", "/f")
            } else listOf("reg", "delete", RUN_KEY, "/v", "wavr", "/f")
            ProcessBuilder(cmd).redirectErrorStream(true).start().waitFor()
        }
    }

    // ---- Keep the PC awake while music plays --------------------------------------------
    private interface Kernel32 : Library {
        fun SetThreadExecutionState(flags: Int): Int
    }

    private var awakeThread: Thread? = null

    fun setKeepAwake(on: Boolean) {
        if (!isWindows) return
        awakeThread?.interrupt(); awakeThread = null
        if (!on) return
        val t = Thread {
            // The execution state is per thread, so this thread owns it for as long as it lives.
            val k = Native.load("kernel32", Kernel32::class.java)
            k.SetThreadExecutionState(0x80000001.toInt()) // ES_CONTINUOUS | ES_SYSTEM_REQUIRED
            try { Thread.sleep(Long.MAX_VALUE) } catch (_: InterruptedException) {}
            k.SetThreadExecutionState(0x80000000.toInt())
        }
        t.isDaemon = true; t.name = "wavr-awake"; t.start(); awakeThread = t
    }

    // ---- Global media keys + Ctrl+Alt hotkeys --------------------------------------------
    @Structure.FieldOrder("hwnd", "message", "wParam", "lParam", "time", "x", "y")
    class MSG : Structure() {
        @JvmField var hwnd: Pointer? = null
        @JvmField var message: Int = 0
        @JvmField var wParam: Long = 0
        @JvmField var lParam: Long = 0
        @JvmField var time: Int = 0
        @JvmField var x: Int = 0
        @JvmField var y: Int = 0
    }

    private interface User32 : Library {
        fun RegisterHotKey(hwnd: Pointer?, id: Int, mods: Int, vk: Int): Boolean
        fun UnregisterHotKey(hwnd: Pointer?, id: Int): Boolean
        fun GetMessageW(msg: MSG, hwnd: Pointer?, min: Int, max: Int): Int
    }

    class Hotkeys(
        private val playPause: () -> Unit, private val next: () -> Unit,
        private val prev: () -> Unit, private val stop: () -> Unit,
    ) : Closeable {
        private var thread: Thread? = null

        fun start() {
            if (!isWindows || thread != null) return
            thread = Thread {
                val u = Native.load("user32", User32::class.java)
                // id -> (mods, vk). MOD_ALT=1, MOD_CONTROL=2. 0xB0-0xB3 are the media keys.
                val keys = mapOf(
                    1 to (0 to 0xB3), 2 to (0 to 0xB0), 3 to (0 to 0xB1), 4 to (0 to 0xB2),
                    5 to (3 to 0x20), 6 to (3 to 0x27), 7 to (3 to 0x25),
                )
                keys.forEach { (id, mv) -> u.RegisterHotKey(null, id, mv.first, mv.second) }
                val msg = MSG()
                while (u.GetMessageW(msg, null, 0, 0) > 0) {
                    if (msg.message == 0x0312) when (msg.wParam.toInt()) { // WM_HOTKEY
                        1, 5 -> playPause(); 2, 6 -> next(); 3, 7 -> prev(); 4 -> stop()
                    }
                }
            }.also { it.isDaemon = true; it.name = "wavr-hotkeys"; it.start() }
        }

        override fun close() { /* the daemon thread dies with the app; Windows frees the hotkeys then */ }
    }

    // ---- Windows media overlay (SMTC) through a PowerShell WinRT helper ---------------------
    /** Spawns a hidden PowerShell that owns a SystemMediaTransportControls; button presses come back on stdout. */
    class Smtc(private val onButton: (String) -> Unit) : Closeable {
        private var proc: Process? = null
        private var out: java.io.BufferedWriter? = null
        private var lastMeta = ""
        private var lastState = ""

        fun start() {
            if (!isWindows || proc != null) return
            val script = """
                ${'$'}ErrorActionPreference='Stop'
                [void][Windows.Media.Playback.MediaPlayer,Windows.Media.Playback,ContentType=WindowsRuntime]
                ${'$'}p = New-Object Windows.Media.Playback.MediaPlayer
                ${'$'}p.CommandManager.IsEnabled = ${'$'}false
                ${'$'}s = ${'$'}p.SystemMediaTransportControls
                ${'$'}s.IsEnabled=${'$'}true; ${'$'}s.IsPlayEnabled=${'$'}true; ${'$'}s.IsPauseEnabled=${'$'}true; ${'$'}s.IsNextEnabled=${'$'}true; ${'$'}s.IsPreviousEnabled=${'$'}true
                ${'$'}u = ${'$'}s.DisplayUpdater; ${'$'}u.Type = [Windows.Media.MediaPlaybackType]::Music
                Register-ObjectEvent ${'$'}s ButtonPressed -Action { [Console]::Out.WriteLine('BTN ' + ${'$'}EventArgs.Button); [Console]::Out.Flush() } | Out-Null
                while ((${'$'}l = [Console]::In.ReadLine()) -ne ${'$'}null) {
                  ${'$'}a = ${'$'}l.Split([char]9)
                  if (${'$'}a[0] -eq 'meta') { ${'$'}u.MusicProperties.Title=${'$'}a[1]; ${'$'}u.MusicProperties.Artist=${'$'}a[2]; ${'$'}u.Update() }
                  elseif (${'$'}a[0] -eq 'state') { if (${'$'}a[1] -eq 'playing') { ${'$'}s.PlaybackStatus=[Windows.Media.MediaPlaybackStatus]::Playing } else { ${'$'}s.PlaybackStatus=[Windows.Media.MediaPlaybackStatus]::Paused } }
                }
            """.trimIndent()
            val enc = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
            val pr = runCatching { ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-EncodedCommand", enc).redirectErrorStream(true).start() }.getOrNull() ?: return
            proc = pr
            out = pr.outputStream.bufferedWriter()
            Thread {
                runCatching { pr.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("BTN ")) onButton(l.removePrefix("BTN ").trim()) } }
            }.also { it.isDaemon = true; it.start() }
        }

        private fun send(line: String) { runCatching { out?.write(line + "\n"); out?.flush() } }

        fun update(title: String, artist: String, playing: Boolean) {
            val meta = "meta\t${title.replace('\t', ' ')}\t${artist.replace('\t', ' ')}"
            if (meta != lastMeta) { lastMeta = meta; send(meta) }
            val st = "state\t" + if (playing) "playing" else "paused"
            if (st != lastState) { lastState = st; send(st) }
        }

        override fun close() { runCatching { proc?.destroy() }; proc = null }
    }

    // ---- Mica (Windows 11) ------------------------------------------------------------------
    private interface Dwm : Library {
        fun DwmSetWindowAttribute(hwnd: Pointer, attr: Int, value: com.sun.jna.ptr.IntByReference, size: Int): Int
    }

    /** DWMWA_SYSTEMBACKDROP_TYPE = 38 (2 = Mica); also asks for the dark title bar (20). Needs Windows 11 22H2+. */
    fun applyMica(hwnd: Long, dark: Boolean) {
        if (!isWindows || hwnd == 0L) return
        runCatching {
            val d = Native.load("dwmapi", Dwm::class.java)
            val h = Pointer(hwnd)
            d.DwmSetWindowAttribute(h, 20, com.sun.jna.ptr.IntByReference(if (dark) 1 else 0), 4)
            d.DwmSetWindowAttribute(h, 38, com.sun.jna.ptr.IntByReference(2), 4)
        }
    }
}
