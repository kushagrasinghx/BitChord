package com.music.wavr.desktop.player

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
    private var winPipe: RandomAccessFile? = null
    private var readerJob: Job? = null

    @Volatile
    var connected: Boolean = false
        private set

    suspend fun connectWithRetry(maxAttempts: Int = 40, delayMs: Long = 80L): Boolean {
        repeat(maxAttempts) {
            if (tryConnectOnce()) {
                connected = true
                startReader()
                return true
            }
            delay(delayMs)
        }
        return false
    }

    private fun tryConnectOnce(): Boolean = runCatching {
        if (DesktopPaths.os == DesktopOs.WINDOWS) {
            winPipe = RandomAccessFile(ipcPath, "rw")
        } else {
            val addr = UnixDomainSocketAddress.of(Path.of(ipcPath))
            val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
            ch.connect(addr)
            unixChannel = ch
            unixWriter = OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8)
        }
        true
    }.getOrDefault(false)

    private fun startReader() {
        readerJob?.cancel()
        readerJob = scope.launch(Dispatchers.IO) {
            try {
                if (DesktopPaths.os == DesktopOs.WINDOWS) {
                    val pipe = winPipe ?: return@launch
                    val sb = StringBuilder()
                    val buf = ByteArray(4096)
                    while (isActive && connected) {
                        val n = runCatching { pipe.read(buf) }.getOrDefault(-1)
                        if (n <= 0) {
                            delay(25)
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
