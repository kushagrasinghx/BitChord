/*
 * Ported from Spotishit (github.com/obeliskbots/spotishit, AGPL-3.0) with the
 * author's permission. JVM version: java.util.prefs instead of SharedPreferences.
 */
package com.music.wavr.desktop.connect

import com.music.wavr.desktop.connect.auth.ClientTokenStore
import java.security.SecureRandom
import java.util.Locale
import java.util.prefs.Preferences

/** Persistence abstraction for device identities, preferences and the client-token cache. */
interface ConnectStorage : ClientTokenStore {
    fun getOrCreateDeviceId(): String
    fun getOrCreateObserverId(): String
    fun isConnectEnabled(): Boolean
    fun setConnectEnabled(enabled: Boolean)
    fun getDeviceTypePreference(): String
    fun setDeviceTypePreference(raw: String)
}

/** [Preferences]-backed implementation, under the app's own node. */
class PreferencesConnectStorage(
    private val prefs: Preferences = Preferences.userRoot().node("com/music/wavr/connect"),
) : ConnectStorage {

    override fun getOrCreateDeviceId(): String {
        val existing = prefs.get(KEY_DEVICE_ID, "").orEmpty()
        if (HEX_40_REGEX.matches(existing)) return existing
        val generated = randomHex(20)
        prefs.put(KEY_DEVICE_ID, generated)
        return generated
    }

    override fun getOrCreateObserverId(): String {
        val existing = prefs.get(KEY_OBSERVER_ID, "").orEmpty()
        if (existing.startsWith("hobs_") && existing.length == 45) return existing
        val generated = "hobs_${randomHex(20)}"
        prefs.put(KEY_OBSERVER_ID, generated)
        return generated
    }

    override fun isConnectEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    override fun setConnectEnabled(enabled: Boolean) {
        prefs.putBoolean(KEY_ENABLED, enabled)
    }

    override fun getDeviceTypePreference(): String = prefs.get(KEY_DEVICE_TYPE, "") ?: ""

    override fun setDeviceTypePreference(raw: String) {
        prefs.put(KEY_DEVICE_TYPE, raw)
    }

    override fun loadToken(): Pair<String?, Long> {
        val token = prefs.get(KEY_CLIENT_TOKEN, "").orEmpty().takeIf { it.isNotBlank() }
        return token to prefs.getLong(KEY_CLIENT_TOKEN_REFRESH_AT, 0L)
    }

    override fun saveToken(token: String, refreshAtEpochMs: Long) {
        prefs.put(KEY_CLIENT_TOKEN, token)
        prefs.putLong(KEY_CLIENT_TOKEN_REFRESH_AT, refreshAtEpochMs)
    }

    override fun getOrCreateClientDeviceId(): String {
        val existing = prefs.get(KEY_CLIENT_DEVICE_ID, "").orEmpty()
        if (HEX_40_REGEX.matches(existing)) return existing
        val generated = randomHex(20)
        prefs.put(KEY_CLIENT_DEVICE_ID, generated)
        return generated
    }

    internal companion object {
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_OBSERVER_ID = "observer_id"
        const val KEY_ENABLED = "connect_enabled"
        const val KEY_DEVICE_TYPE = "device_type"
        const val KEY_CLIENT_TOKEN = "client_token"
        const val KEY_CLIENT_TOKEN_REFRESH_AT = "client_token_refresh_at"
        const val KEY_CLIENT_DEVICE_ID = "client_device_id"
        val HEX_40_REGEX = Regex("^[0-9a-f]{40}$")
        val RANDOM = SecureRandom()

        fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            RANDOM.nextBytes(bytes)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
            return sb.toString()
        }
    }
}
