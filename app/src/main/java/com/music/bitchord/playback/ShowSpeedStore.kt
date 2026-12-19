package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.playback.podcast.MAX_SHOWS
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The speed each podcast show was last set to, by [com.music.bitchord.playback.podcast.showKey],
 * so its episodes play at it. Its own prefs file, which Android's Auto Backup carries.
 * Capped at [MAX_SHOWS].
 */
object ShowSpeedStore {

    @Serializable
    private data class Entry(val speed: Float, val updatedAt: Long)

    private lateinit var prefs: SharedPreferences
    private var shows = mutableMapOf<String, Entry>()

    @Synchronized
    fun init(context: Context) = load(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    /** Test-only dependency injection; production uses [init]. */
    @Synchronized
    internal fun initForTesting(testPrefs: SharedPreferences) = load(testPrefs)

    private fun load(from: SharedPreferences) {
        prefs = from
        // A corrupt file costs the saved speeds, never playback.
        shows = runCatching {
            Json.decodeFromString<Map<String, Entry>>(prefs.getString(KEY, null) ?: "{}")
        }.getOrDefault(emptyMap()).toMutableMap()
    }

    @Synchronized
    fun get(show: String?): Float? = show?.let { shows[it]?.speed }

    @Synchronized
    fun set(show: String, speed: Float, now: Long = System.currentTimeMillis()) {
        shows[show] = Entry(speed, now)
        if (shows.size > MAX_SHOWS) {
            shows.entries.sortedBy { it.value.updatedAt }.take(shows.size - MAX_SHOWS)
                .forEach { shows.remove(it.key) }
        }
        prefs.edit().putString(KEY, Json.encodeToString(shows as Map<String, Entry>)).apply()
    }

    private const val PREFS_NAME = "bitchord_show_speed"
    private const val KEY = "shows"
}
