package com.music.bitchord.connect

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.util.Base64
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A desktop this phone paired with, and the key the two of them share. */
@Serializable
data class PairedDevice(
    val id: String,
    val name: String,
    val platform: String,
    val form: String,
    /** Base64 of [ConnectCrypto.pairingKey]. */
    val key: String,
    val pairedAt: Long,
)

/**
 * Who this phone is to the desktop app, and whom it trusts.
 *
 * The keys live in the encrypted store and nowhere else: a pairing key lets
 * whoever holds it drive the player and read the addons' URLs, so a Keystore
 * that can't be used turns Connect off rather than keep them in the clear.
 */
internal class ConnectStore private constructor(
    private val plain: SharedPreferences,
    private val secure: SharedPreferences,
) {
    val deviceId: String =
        plain.getString(KEY_ID, null) ?: ConnectCrypto.randomId().also { plain.edit().putString(KEY_ID, it).apply() }

    var enabled: Boolean
        get() = plain.getBoolean(KEY_ENABLED, true)
        set(value) = plain.edit().putBoolean(KEY_ENABLED, value).apply()

    /** The listener's own choice of name; null for the system's. */
    var customName: String?
        get() = plain.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) = plain.edit().putString(KEY_NAME, value?.trim()?.take(60)?.takeIf { it.isNotEmpty() }).apply()

    fun paired(): List<PairedDevice> =
        secure.getString(KEY_PAIRED, null)
            ?.let { runCatching { ConnectProtocol.json.decodeFromString(ListSerializer(PairedDevice.serializer()), it) }.getOrNull() }
            .orEmpty()

    fun find(id: String): PairedDevice? = paired().firstOrNull { it.id == id }

    fun keyOf(id: String): ByteArray? = find(id)?.let { Base64.decode(it.key, Base64.NO_WRAP) }

    fun remember(device: PairedDevice) = save(paired().filterNot { it.id == device.id } + device)

    fun rename(id: String, name: String) = save(paired().map { if (it.id == id) it.copy(name = name) else it })

    fun forget(id: String) = save(paired().filterNot { it.id == id })

    private fun save(list: List<PairedDevice>) {
        secure.edit()
            .putString(KEY_PAIRED, ConnectProtocol.json.encodeToString(ListSerializer(PairedDevice.serializer()), list))
            .commit()
    }

    companion object {
        private const val PLAIN = "bitchord_connect"
        private const val SECURE = "bitchord_connect_secure"
        private const val KEY_ID = "device_id"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_NAME = "name"
        private const val KEY_PAIRED = "paired"

        /** Null when the encrypted store can't be opened: Connect stays off. */
        fun open(context: Context): ConnectStore? {
            val secure = EncryptedPrefs.openSecure(context, SECURE) ?: return null
            return ConnectStore(context.getSharedPreferences(PLAIN, Context.MODE_PRIVATE), secure)
        }

        /** "Pixel 9 Pro", or whatever the listener named the phone in system settings. */
        fun systemName(context: Context): String {
            val named = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }
                .getOrNull()?.trim()
            if (!named.isNullOrEmpty()) return named
            val model = Build.MODEL.orEmpty()
            val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.titlecase() }
            return if (maker.isBlank() || model.startsWith(maker, ignoreCase = true)) model else "$maker $model"
        }
    }
}
