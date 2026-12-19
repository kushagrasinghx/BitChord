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
package com.music.wavr.desktop.connect.auth

import com.music.wavr.desktop.connect.protocol.JsonCodec
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale

interface ClientTokenStore {
    fun loadToken(): Pair<String?, Long>
    fun saveToken(token: String, refreshAtEpochMs: Long)
    fun getOrCreateClientDeviceId(): String
}

/**
 * Requests and caches Spotify `client-token` headers from `clienttoken.spotify.com`
 * for `spclient.wg.spotify.com` Connect REST calls.
 */
class ClientTokenClient(
    private val store: ClientTokenStore,
    private val clientId: String = DEFAULT_WEB_CLIENT_ID,
    private val softwareVersion: String = "1.2.80.0.wavr",
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val transport: (url: String, body: ByteArray) -> Pair<Int, String> = ::defaultHttpPost,
) {
    private val lock = Any()

    @Volatile
    private var token: String? = null

    @Volatile
    private var refreshAtEpochMs: Long = 0L

    @Volatile
    private var retryAtEpochMs: Long = 0L

    init {
        val (saved, refreshAt) = store.loadToken()
        token = saved
        refreshAtEpochMs = refreshAt
    }

    fun cached(requireFresh: Boolean): String? {
        val current = token ?: return null
        if (requireFresh && clockEpochMs() >= refreshAtEpochMs) return null
        return current
    }

    fun getOrFetch(): String? = synchronized(lock) {
        val now = clockEpochMs()
        val current = token
        if (current != null && now < refreshAtEpochMs) return current
        if (now < retryAtEpochMs) return current

        return try {
            val payload = buildRequestPayload(store.getOrCreateClientDeviceId())
            val (code, responseText) = transport(CLIENT_TOKEN_URL, payload)
            if (code != 200) {
                retryAtEpochMs = now + HTTP_RETRY_COOLDOWN_MS
                return current
            }
            val parsed = parseGrantedToken(responseText)
            if (parsed == null) {
                retryAtEpochMs = now + HTTP_RETRY_COOLDOWN_MS
                return current
            }
            val (grantedToken, refreshSeconds) = parsed
            val refreshMs = refreshSeconds.coerceAtLeast(MIN_REFRESH_SECONDS) * 1000L
            token = grantedToken
            refreshAtEpochMs = now + refreshMs
            store.saveToken(grantedToken, refreshAtEpochMs)
            grantedToken
        } catch (_: Throwable) {
            retryAtEpochMs = now + NETWORK_RETRY_COOLDOWN_MS
            current
        }
    }

    internal fun buildRequestPayload(deviceId: String): ByteArray {
        val sdkData = JsonCodec.obj(
                "device_brand" to (System.getProperty("os.name") ?: "wavr"),
                "device_model" to (System.getProperty("os.arch") ?: "desktop"),
                "os" to "windows",
                "os_version" to (System.getProperty("os.version") ?: "10"),
                "device_id" to deviceId,
                "device_type" to "computer",
            )
        val clientData = JsonCodec.obj(
            "client_version" to softwareVersion,
            "client_id" to clientId,
            "js_sdk_data" to sdkData,
        )
        val root = JsonCodec.obj("client_data" to clientData)
        return JsonCodec.stringify(root).toByteArray(StandardCharsets.UTF_8)
    }

    companion object {
        const val DEFAULT_WEB_CLIENT_ID: String = "d8a5ed958d274c2e8ee717e6a4b0971d"
        const val ANDROID_CLIENT_ID: String = "9a8d2f0ce77a4e248bb71fefcb557637"
        private const val CLIENT_TOKEN_URL: String = "https://clienttoken.spotify.com/v1/clienttoken"
        private const val MIN_REFRESH_SECONDS: Long = 3_600L
        private const val DEFAULT_REFRESH_SECONDS: Long = 86_400L
        private const val HTTP_RETRY_COOLDOWN_MS: Long = 300_000L
        private const val NETWORK_RETRY_COOLDOWN_MS: Long = 60_000L
        private val RANDOM = SecureRandom()

        fun parseGrantedToken(responseText: String): Pair<String, Long>? {
            val root = JsonCodec.parseObjectOrNull(responseText) ?: return null
            val granted = root.optObject("granted_token") ?: return null
            val value = granted.optString("token")
            if (value.isEmpty() || value.length > 4096) return null
            val refresh = granted.optLong("refresh_after_seconds", DEFAULT_REFRESH_SECONDS)
            return value to refresh
        }

        fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            RANDOM.nextBytes(bytes)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
            }
            return sb.toString()
        }

        private fun defaultHttpPost(url: String, body: ByteArray): Pair<Int, String> {
            val http = (URL(url).openConnection() as HttpURLConnection)
            return try {
                http.connectTimeout = 10_000
                http.readTimeout = 15_000
                http.requestMethod = "POST"
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json")
                http.setRequestProperty("Accept", "application/json")
                http.setFixedLengthStreamingMode(body.size)
                http.outputStream.use { it.write(body) }

                val code = http.responseCode
                val input = if (code >= 400) http.errorStream else http.inputStream
                val buffer = ByteArrayOutputStream()
                if (input != null) {
                    input.use { stream ->
                        val chunk = ByteArray(4096)
                        while (true) {
                            val read = stream.read(chunk)
                            if (read <= 0 || buffer.size() >= 65_536) break
                            buffer.write(chunk, 0, read)
                        }
                    }
                }
                code to String(buffer.toByteArray(), StandardCharsets.UTF_8)
            } finally {
                http.disconnect()
            }
        }
    }
}
