package com.music.azmusic.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Songs the listener asked not to be offered again, for good or for a while. */
object HiddenSongs {
    const val FOREVER = Long.MAX_VALUE

    /** [until] is when it may come back, or [FOREVER]. Title and artist are for the list, and may be blank. */
    data class Entry(val videoId: String, val until: Long, val title: String, val artist: String)

    private var prefs: SharedPreferences? = null
    private val entries = LinkedHashMap<String, Entry>()
    private val _version = MutableStateFlow(0)

    /** Bumps whenever the list changes, so a screen showing recommendations can redraw. */
    val version: StateFlow<Int> = _version.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("hidden_songs", Context.MODE_PRIVATE)
        prefs = p
        p.all.forEach { (id, value) ->
            when (value) {
                is Long -> entries[id] = Entry(id, value, "", "")
                is String -> {
                    val field = value.split('\t', limit = 3)
                    field[0].toLongOrNull()?.let {
                        entries[id] = Entry(id, it, field.getOrElse(1) { "" }, field.getOrElse(2) { "" })
                    }
                }
            }
        }
        _version.value++
    }

    @Synchronized
    fun isHidden(videoId: String?): Boolean {
        val entry = entries[videoId ?: return false] ?: return false
        if (entry.until != FOREVER && entry.until < System.currentTimeMillis()) {
            entries.remove(entry.videoId)
            prefs?.edit()?.remove(entry.videoId)?.apply()
            return false
        }
        return true
    }

    /** What is hidden right now, by title. */
    @Synchronized
    fun list(): List<Entry> {
        val now = System.currentTimeMillis()
        return entries.values
            .filter { it.until == FOREVER || it.until >= now }
            .sortedBy { it.title.ifBlank { it.videoId }.lowercase() }
    }

    fun hide(videoId: String, title: String = "", artist: String = "") =
        put(Entry(videoId, FOREVER, title, artist))

    fun snooze(videoId: String, days: Int, title: String = "", artist: String = "") =
        put(Entry(videoId, System.currentTimeMillis() + days * 86_400_000L, title, artist))

    @Synchronized
    fun unhide(videoId: String) {
        if (entries.remove(videoId) == null) return
        prefs?.edit()?.remove(videoId)?.apply()
        _version.value++
    }

    @Synchronized
    private fun put(entry: Entry) {
        entries[entry.videoId] = entry
        prefs?.edit()?.putString(
            entry.videoId,
            listOf(entry.until.toString(), entry.title, entry.artist)
                .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') },
        )?.apply()
        _version.value++
    }
}
