/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.wavr.desktop.connect.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

interface DealerTransport {
    interface Listener {
        fun onMessage(source: DealerTransport, text: String)
        fun onClosed(source: DealerTransport, reason: String)
    }

    fun start()
    fun send(text: String): Boolean
    fun close()
}

/**
 * Minimal RFC 6455 WebSocket client over TLS with HTTPS hostname verification,
 * used to maintain the Spotify Connect dealer signaling channel.
 */
class DealerWebSocket(
    val host: String,
    val accessToken: String,
    private val listener: DealerTransport.Listener,
    private val userAgent: String = "SpotishitConnect/1.0.0",
) : DealerTransport {

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var closed: Boolean = false

    private val writeLock = Any()

    override fun start() {
        val thread = Thread(::runLoop, "ConnectDealerWs")
        thread.isDaemon = true
        thread.start()
    }

    override fun send(text: String): Boolean {
        val current = socket ?: return false
        if (closed) return false
        return try {
            writeFrame(current.outputStream, OPCODE_TEXT, text.toByteArray(StandardCharsets.UTF_8))
            true
        } catch (_: IOException) {
            close()
            false
        }
    }

    override fun close() {
        closed = true
        val current = socket ?: return
        // JVM: there is no UI looper to protect, so the close never has to
        // hop threads to avoid blocking one.
        val onMainThread = false
        if (onMainThread) {
            val closer = Thread({
                try {
                    current.close()
                } catch (_: IOException) {
                }
            }, "ConnectDealerClose")
            closer.isDaemon = true
            closer.start()
            return
        }
        try {
            current.close()
        } catch (_: IOException) {
        }
    }

    private fun runLoop() {
        var reason = "closed"
        try {
            val factory: SSLSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
            val plain = Socket()
            plain.connect(InetSocketAddress(host, 443), CONNECT_TIMEOUT_MS)
            val created = factory.createSocket(plain, host, 443, true) as SSLSocket
            val params = created.sslParameters
            params.serverNames = listOf(SNIHostName(host))
            params.endpointIdentificationAlgorithm = "HTTPS"
            created.sslParameters = params
            created.soTimeout = READ_TIMEOUT_MS
            created.startHandshake()
            socket = created
            if (closed) throw IOException("closed before upgrade")

            val nonce = ByteArray(16)
            RANDOM.nextBytes(nonce)
            val encodedToken = URLEncoder.encode(accessToken, StandardCharsets.UTF_8.name())
            val handshake = buildString {
                append("GET /?access_token=").append(encodedToken).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(Base64.getEncoder().encodeToString(nonce)).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("Origin: https://open.spotify.com\r\n")
                append("User-Agent: ").append(userAgent).append("\r\n\r\n")
            }

            val output = created.outputStream
            synchronized(writeLock) {
                output.write(handshake.toByteArray(StandardCharsets.UTF_8))
                output.flush()
            }

            val input = created.inputStream
            val statusHeader = readHttpHeader(input)
            if (!statusHeader.startsWith("HTTP/1.1 101")) {
                val endOfLine = statusHeader.indexOf('\r')
                val statusLine = if (endOfLine > 0) statusHeader.substring(0, endOfLine) else "rejected"
                throw IOException("upgrade $statusLine")
            }

            val messageBuffer = ByteArrayOutputStream()
            while (!closed) {
                val first = input.read()
                val second = input.read()
                if (first < 0 || second < 0) break

                val fin = (first and 0x80) != 0
                val opcode = first and 0x0f
                var length = (second and 0x7f).toLong()
                if (length == 126L) {
                    val ext = readExact(input, 2)
                    length = ((ext[0].toLong() and 0xffL) shl 8) or (ext[1].toLong() and 0xffL)
                } else if (length == 127L) {
                    val ext = readExact(input, 8)
                    length = 0L
                    for (b in ext) {
                        length = (length shl 8) or (b.toLong() and 0xffL)
                    }
                }
                if (length < 0L || length > MAX_FRAME_BYTES) {
                    throw IOException("frame too large")
                }

                val mask = if ((second and 0x80) != 0) readExact(input, 4) else null
                val payload = readExact(input, length.toInt())
                if (mask != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                    }
                }

                when (opcode) {
                    OPCODE_CLOSE -> {
                        reason = "server close"
                        break
                    }
                    OPCODE_PING -> writeFrame(output, OPCODE_PONG, payload)
                    OPCODE_CONTINUATION, OPCODE_TEXT, OPCODE_BINARY -> {
                        messageBuffer.write(payload, 0, payload.size)
                        if (fin) {
                            val text = String(messageBuffer.toByteArray(), StandardCharsets.UTF_8)
                            messageBuffer.reset()
                            try {
                                listener.onMessage(this, text)
                            } catch (_: RuntimeException) {
                            }
                        }
                    }
                }
            }
        } catch (error: IOException) {
            val message = error.message.orEmpty().replace(accessToken, "<token>")
            reason = "${error.javaClass.simpleName}: $message"
        } finally {
            close()
            listener.onClosed(this, reason)
        }
    }

    private fun writeFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        val frame = ByteArrayOutputStream(payload.size + 14)
        frame.write(0x80 or opcode)
        when {
            payload.size < 126 -> frame.write(0x80 or payload.size)
            payload.size < 65_536 -> {
                frame.write(0x80 or 126)
                frame.write(payload.size ushr 8)
                frame.write(payload.size and 0xff)
            }
            else -> {
                frame.write(0x80 or 127)
                for (i in 7 downTo 0) {
                    frame.write(((payload.size.toLong() ushr (8 * i)) and 0xffL).toInt())
                }
            }
        }
        val mask = ByteArray(4)
        RANDOM.nextBytes(mask)
        frame.write(mask, 0, 4)
        for (i in payload.indices) {
            frame.write(payload[i].toInt() xor mask[i and 3].toInt())
        }
        synchronized(writeLock) {
            output.write(frame.toByteArray())
            output.flush()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 75_000
        private const val MAX_FRAME_BYTES = 8L * 1024L * 1024L
        private const val MAX_HEADER_BYTES = 16_384

        private const val OPCODE_CONTINUATION = 0x0
        private const val OPCODE_TEXT = 0x1
        private const val OPCODE_BINARY = 0x2
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA

        private val RANDOM = SecureRandom()

        internal fun readHttpHeader(input: InputStream): String {
            val buffer = ByteArrayOutputStream()
            var matched = 0
            while (matched < 4) {
                val b = input.read()
                if (b < 0) throw IOException("upgrade ended")
                buffer.write(b)
                if (buffer.size() > MAX_HEADER_BYTES) throw IOException("upgrade header too large")
                matched = when {
                    b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                    b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
            }
            return String(buffer.toByteArray(), StandardCharsets.ISO_8859_1)
        }

        internal fun readExact(input: InputStream, length: Int): ByteArray {
            val data = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(data, offset, length - offset)
                if (read < 0) throw IOException("frame ended")
                offset += read
            }
            return data
        }
    }
}
