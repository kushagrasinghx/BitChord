package com.music.bitchord.data.settings

import android.content.SharedPreferences

/**
 * Persistence for Settings → Playback → Smart Track Buffering.
 *
 * Separate from [AppSettings] so the key and its default have one owner that a
 * plain-JVM test can exercise with a fake [SharedPreferences] — the settings
 * object itself is a singleton that reads from a real `bitchord_settings` file
 * and has no test seam.
 */
internal object SmartBufferingPreference {

    const val KEY = "smart_track_buffering"

    /** Off by default: streaming is the behaviour every existing install has. */
    const val DEFAULT = false

    fun read(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, DEFAULT)

    fun write(prefs: SharedPreferences, value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
    }
}
