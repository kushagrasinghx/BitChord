package com.music.azmusic.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Songs the listener asked not to be offered again, for good or for a while. */
object HiddenSongs {
    private const val FOREVER = Long.MAX_VALUE
    private var prefs: SharedPreferences? = null
    private val until = HashMap<String, Long>()
    private val _version = MutableStateFlow(0)

    /** Bumps whenever the list changes, so a screen showing recommendations can redraw. */
    val version: StateFlow<Int> = _version.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("hidden_songs", Context.MODE_PRIVATE)
        prefs = p
        p.all.forEach { (id, value) -> if (value is Long) until[id] = value }
        _version.value++
    }

    @Synchronized
    fun isHidden(videoId: String?): Boolean {
        val id = videoId ?: return false
        val limit = until[id] ?: return false
        if (limit != FOREVER && limit < System.currentTimeMillis()) {
            until.remove(id)
            prefs?.edit()?.remove(id)?.apply()
            return false
        }
        return true
    }

    fun hide(videoId: String) = put(videoId, FOREVER)

    fun snooze(videoId: String, days: Int) = put(videoId, System.currentTimeMillis() + days * 86_400_000L)

    @Synchronized
    private fun put(videoId: String, limit: Long) {
        until[videoId] = limit
        prefs?.edit()?.putLong(videoId, limit)?.apply()
        _version.value++
    }
}
