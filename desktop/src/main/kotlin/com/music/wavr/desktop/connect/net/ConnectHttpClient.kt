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

import com.music.wavr.desktop.connect.auth.ClientTokenClient
import com.music.wavr.desktop.connect.auth.SpotifyToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

data class HttpResponse(
    val code: Int,
    val body: ByteArray,
    val retryAfterSeconds: Long = 0L,
) {
    fun text(maxLength: Int = 240): String {
        val decoded = String(body, StandardCharsets.UTF_8)
        return if (maxLength in 1 until decoded.length) decoded.substring(0, maxLength) else decoded
    }

    val isSuccess: Boolean
        get() = code in 200..299
}

typealias ConnectHttpTransport = (
    method: String,
    url: String,
    headers: Map<String, String>,
    body: ByteArray?,
) -> HttpResponse

/**
 * HTTP transport for Spotify `spclient.wg.spotify.com` Connect state/command calls
 * and `api.spotify.com/v1/me/player` device/transfer fallbacks.
 */
class ConnectHttpClient(
    private val clientTokenClient: ClientTokenClient,
    private val onAuthRejected: (rejectedBearer: String, statusCode: Int) -> Unit = { _, _ -> },
    private val transport: ConnectHttpTransport = defaultTransport,
) {
    @Throws(IOException::class)
    fun requestProtobuf(
        method: String,
        url: String,
        token: SpotifyToken,
        body: ByteArray?,
        connectionId: String?,
    ): HttpResponse = execute(
        method = method,
        url = url,
        token = token,
        accept = "application/x-protobuf",
        contentType = "application/x-protobuf",
        body = body,
        connectionId = connectionId,
        includeWebOriginHeaders = false,
    )

    @Throws(IOException::class)
    fun requestJson(
        method: String,
        url: String,
        token: SpotifyToken,
        jsonBody: String? = null,
        connectionId: String? = null,
        includeClientToken: Boolean = true,
    ): HttpResponse = execute(
        method = method,
        url = url,
        token = token,
        accept = "application/json",
        contentType = "application/json; charset=UTF-8",
        body = jsonBody?.toByteArray(StandardCharsets.UTF_8),
        connectionId = connectionId,
        includeWebOriginHeaders = true,
        includeClientToken = includeClientToken,
    )

    private fun execute(
        method: String,
        url: String,
        token: SpotifyToken,
        accept: String,
        contentType: String,
        body: ByteArray?,
        connectionId: String?,
        includeWebOriginHeaders: Boolean,
        includeClientToken: Boolean = true,
    ): HttpResponse {
        val headers = LinkedHashMap<String, String>()
        headers["Authorization"] = "Bearer ${token.accessToken}"
        headers["Accept"] = accept
        if (includeWebOriginHeaders) {
            headers["app-platform"] = "WebPlayer"
            headers["Origin"] = "https://open.spotify.com"
            headers["Referer"] = "https://open.spotify.com/"
        }
        if (includeClientToken) {
            val ct = token.clientToken ?: clientTokenClient.getOrFetch()
            if (!ct.isNullOrEmpty()) {
                headers["client-token"] = ct
            }
        }
        if (!connectionId.isNullOrEmpty()) {
            headers["X-Spotify-Connection-Id"] = connectionId
        }
        if (body != null) {
            headers["Content-Type"] = contentType
        }
        val response = transport(method, url, headers, body)
        if (response.code == 401 || response.code == 403) {
            onAuthRejected(token.accessToken, response.code)
        }
        return response
    }

    companion object {
        const val SPCLIENT_BASE: String = "https://spclient.wg.spotify.com/"
        const val WEB_API_PLAYER_BASE: String = "https://api.spotify.com/v1/me/player"
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_GUNZIP_BYTES = 8 * 1024 * 1024

        val defaultTransport: ConnectHttpTransport = { method, url, headers, body ->
            val http = URL(url).openConnection() as HttpURLConnection
            try {
                http.connectTimeout = 10_000
                http.readTimeout = 15_000
                http.instanceFollowRedirects = false
                http.requestMethod = method
                headers.forEach { (key, value) ->
                    http.setRequestProperty(key, value)
                }
                if (body != null) {
                    http.doOutput = true
                    http.setFixedLengthStreamingMode(body.size)
                    http.outputStream.use { it.write(body) }
                }

                val code = http.responseCode
                val stream = if (code >= 400) http.errorStream else http.inputStream
                var responseBytes = ByteArray(0)
                if (stream != null) {
                    stream.use { input ->
                        val buffer = ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0 || buffer.size() >= MAX_RESPONSE_BYTES) break
                            buffer.write(chunk, 0, read)
                        }
                        responseBytes = buffer.toByteArray()
                    }
                }
                if ("gzip".equals(http.contentEncoding, ignoreCase = true) && responseBytes.isNotEmpty()) {
                    responseBytes = gunzip(responseBytes)
                }
                val retryAfter = http.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                HttpResponse(code = code, body = responseBytes, retryAfterSeconds = retryAfter)
            } finally {
                http.disconnect()
            }
        }

        @Throws(IOException::class)
        fun gunzip(data: ByteArray): ByteArray {
            GZIPInputStream(ByteArrayInputStream(data)).use { input ->
                val output = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    output.write(chunk, 0, read)
                    if (output.size() > MAX_GUNZIP_BYTES) {
                        throw IOException("gunzip payload too large")
                    }
                }
                return output.toByteArray()
            }
        }
    }
}
