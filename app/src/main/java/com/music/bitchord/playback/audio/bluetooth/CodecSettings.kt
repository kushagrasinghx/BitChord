package com.music.bitchord.playback.audio.bluetooth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Where the person can change the Bluetooth codec themselves.
 *
 * `BluetoothA2dp.setCodecConfigPreference` is a system API (BLUETOOTH_CONNECT
 * plus BLUETOOTH_PRIVILEGED, which only platform-signed apps hold). The
 * Bluetooth service also lets through an app that is the headphones' paired
 * companion app (a CompanionDeviceManager association the person approves),
 * which is presumably how the "codec changer" apps manage it; this app has no
 * such association. Until it does, the switch lives in Developer options →
 * Bluetooth audio codec, and this opens it.
 */
object CodecSettings {

    /** Whether Developer options are switched on, so there is a page to open. */
    fun developerOptionsEnabled(context: Context): Boolean =
        runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        }.getOrDefault(false)

    /**
     * Developer options when they are on; otherwise the phone's About page,
     * where tapping Build number seven times turns them on.
     */
    fun open(context: Context) {
        val action = if (developerOptionsEnabled(context)) {
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
        } else {
            Settings.ACTION_DEVICE_INFO_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
