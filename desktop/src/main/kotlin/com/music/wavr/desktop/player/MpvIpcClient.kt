package com.music.wavr.desktop.player

import com.music.wavr.desktop.CrashLog
import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cross-platform JSON IPC client for `mpv`.
 * Uses JDK 17 UnixDomainSocketAddress on macOS/Linux and Windows named pipes on Windows.
 */
class MpvIpcClient(
    private val ipcPath: String,
    private val scope: CoroutineScope,
    private val onEvent: (JsonObject) -> Unit,
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true }
    private val nextRequestId = AtomicInteger(1)
    private val writeLock = Any()

    private var unixChannel: SocketChannel? = null
    private var unixWriter: OutputStreamWriter? = null
    private var winPipe: WinPipe? = null
    private var readerJob: Job? = null

    @Volatile
    var connected: Boolean = false
        private set

    /**
     * Retry budget: 150 x 100 ms = 15 s. The first-ever mpv.exe launch on a real Windows PC can be
     * stalled several seconds by a Defender/AV scan of the bundled ~150 MB binary, so the old
     * 3.2 s budget gave up before mpv had even created its pipe. Every failure is logged with its
     * real reason (win32 error code or exception) so the next wavr.log is conclusive.
     */
    suspend fun connectWithRetry(maxAttempts: Int = 150, delayMs: Long = 100L): Boolean {
        var lastFailure = "unknown"
        repeat(maxAttempts) { attempt ->
            try {
                connectOnce()
                connected = true
                if (attempt > 0) CrashLog.log("ipc: connected on attempt ${attempt + 1}")
                startReader()
                return true
            } catch (t: Throwable) {
                lastFailure = "${t.javaClass.simpleName}: ${t.message}"
                if (attempt < 3 || (attempt + 1) % 20 == 0) {
                    CrashLog.log("ipc: connect attempt ${attempt + 1} failed: $lastFailure")
                }
            }
            delay(delayMs)
        }
        CrashLog.log("ipc: giving up after $maxAttempts attempts, last error: $lastFailure")
        return false
    }

    private fun connectOnce() {
        if (DesktopPaths.os == DesktopOs.WINDOWS) {
            winPipe = WinPipe.open(ipcPath)
        } else {
            val addr = UnixDomainSocketAddress.of(Path.of(ipcPath))
            val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
            ch.connect(addr)
            unixChannel = ch
            unixWriter = OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8)
        }
    }

    private fun startReader() {
        readerJob?.cancel()
        readerJob = scope.launch(Dispatchers.IO) {
            try {
                if (DesktopPaths.os == DesktopOs.WINDOWS) {
                    val pipe = winPipe ?: return@launch
                    val sb = StringBuilder()
                    val buf = ByteArray(4096)
                    while (isActive && connected) {
                        val n = runCatching { pipe.readAvailable(buf) }.getOrDefault(-1)
                        if (n < 0) {
                            CrashLog.log("ipc: pipe closed or broken, reader exiting")
                            break
                        }
                        if (n == 0) {
                            delay(10)
                            continue
                        }
                        sb.append(String(buf, 0, n, StandardCharsets.UTF_8))
                        var nl = sb.indexOf('\n')
                        while (nl >= 0) {
                            val line = sb.substring(0, nl).trim()
                            sb.delete(0, nl + 1)
                            if (line.isNotEmpty()) dispatchLine(line)
                            nl = sb.indexOf('\n')
                        }
                    }
                } else {
                    val ch = unixChannel ?: return@launch
                    val reader = BufferedReader(InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8))
                    while (isActive && connected) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) dispatchLine(line)
                    }
                }
            } catch (_: Throwable) {
                // Socket closed during shutdown
            } finally {
                connected = false
            }
        }
    }

    private fun dispatchLine(line: String) {
        val obj = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return
        onEvent(obj)
    }

    fun sendCommand(vararg args: Any): Int {
        val reqId = nextRequestId.getAndIncrement()
        val payload = buildJsonObject {
            put("request_id", reqId)
            put("command", buildJsonArray {
                args.forEach { arg -> add(toJsonElement(arg)) }
            })
        }.toString() + "\n"

        synchronized(writeLock) {
            runCatching {
                if (DesktopPaths.os == DesktopOs.WINDOWS) {
                    winPipe?.write(payload.toByteArray(StandardCharsets.UTF_8))
                } else {
                    val ch = unixChannel
                    if (ch != null && ch.isOpen) {
                        val bytes = payload.toByteArray(StandardCharsets.UTF_8)
                        val buf = ByteBuffer.wrap(bytes)
                        while (buf.hasRemaining()) ch.write(buf)
                    } else {
                        unixWriter?.apply {
                            write(payload)
                            flush()
                        }
                    }
                }
            }
        }
        return reqId
    }

    private fun toJsonElement(value: Any): JsonElement = when (value) {
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.filterNotNull().map(::toJsonElement))
        else -> JsonPrimitive(value.toString())
    }

    override fun close() {
        connected = false
        readerJob?.cancel()
        runCatching { unixWriter?.close() }
        runCatching { unixChannel?.close() }
        runCatching { winPipe?.close() }
        unixWriter = null
        unixChannel = null
        winPipe = null
    }
}

/**
 * Windows named-pipe client over kernel32 (JNA). Replaces RandomAccessFile: Windows serializes I/O on a
 * synchronous handle, so a thread blocked in read() stops every write() on the same handle, and the
 * player thread that sends "loadfile"/pause then hangs forever (app "Not responding"). Here the reader
 * only calls ReadFile when PeekNamedPipe says bytes are waiting, so nothing ever blocks a write.
 * UNTESTED on a real Windows machine (compile-verified only).
 */
class WinPipe private constructor(private var handle: com.sun.jna.Pointer?) : Closeable {
    // Public nested interface: JDK dynamic proxies (which JNA uses) handle a private nested
    // interface inconsistently across packaged runtimes, so keep this public.
    interface K32 : com.sun.jna.Library {
        fun CreateFileW(name: com.sun.jna.WString, access: Int, share: Int, sec: com.sun.jna.Pointer?, disp: Int, flags: Int, tmpl: com.sun.jna.Pointer?): com.sun.jna.Pointer?
        fun PeekNamedPipe(h: com.sun.jna.Pointer, buf: ByteArray?, size: Int, read: com.sun.jna.ptr.IntByReference?, avail: com.sun.jna.ptr.IntByReference, left: com.sun.jna.ptr.IntByReference?): Boolean
        fun ReadFile(h: com.sun.jna.Pointer, buf: ByteArray, n: Int, read: com.sun.jna.ptr.IntByReference, ov: com.sun.jna.Pointer?): Boolean
        fun WriteFile(h: com.sun.jna.Pointer, buf: ByteArray, n: Int, written: com.sun.jna.ptr.IntByReference, ov: com.sun.jna.Pointer?): Boolean
        fun CloseHandle(h: com.sun.jna.Pointer): Boolean
    }

    /** Bytes read now (0 = nothing waiting), or -1 when the pipe is closed or broken. */
    fun readAvailable(buf: ByteArray): Int {
        val h = handle ?: return -1
        val avail = com.sun.jna.ptr.IntByReference()
        if (!k32.PeekNamedPipe(h, null, 0, null, avail, null)) return -1
        if (avail.value <= 0) return 0
        val got = com.sun.jna.ptr.IntByReference()
        if (!k32.ReadFile(h, buf, minOf(buf.size, avail.value), got, null)) return -1
        return got.value
    }

    fun write(bytes: ByteArray) {
        val h = handle ?: return
        var off = 0
        while (off < bytes.size) {
            val chunk = if (off == 0) bytes else bytes.copyOfRange(off, bytes.size)
            val w = com.sun.jna.ptr.IntByReference()
            if (!k32.WriteFile(h, chunk, chunk.size, w, null) || w.value <= 0) return
            off += w.value
        }
    }

    @Synchronized
    override fun close() {
        val h = handle ?: return
        handle = null
        runCatching { k32.CloseHandle(h) }
    }

    companion object {
        private val k32: K32 by lazy { com.sun.jna.Native.load("kernel32", K32::class.java) }

        /** Throws with the win32 error code when the pipe is not connectable yet (the connect loop retries). */
        fun open(path: String): WinPipe {
            val h = k32.CreateFileW(com.sun.jna.WString(path), 0x80000000.toInt() or 0x40000000, 3, null, 3, 0, null)
            if (h == null || com.sun.jna.Pointer.nativeValue(h) == -1L) {
                // Native.getLastError must run on the same thread immediately after the failed call.
                val err = com.sun.jna.Native.getLastError()
                val meaning = when (err) {
                    2 -> "pipe not created yet (mpv still starting)"
                    231 -> "all pipe instances busy"
                    5 -> "access denied"
                    123 -> "invalid pipe name"
                    else -> "win32 error"
                }
                error("CreateFileW failed: $meaning (code $err)")
            }
            return WinPipe(h)
        }
    }
}
