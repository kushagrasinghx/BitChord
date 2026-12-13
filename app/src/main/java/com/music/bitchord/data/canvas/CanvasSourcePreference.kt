package com.music.bitchord.data.canvas

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Songs for which the listener asked for Apple's motion artwork instead of
 * Spotify's Canvas.
 *
 * A song is identified by its title and credit rather than its video id: the
 * same recording arrives from a search, a library and a module source under
 * different ids, and the preference is about the song, not one of those rows.
 * It only chooses between providers — a custom canvas still wins, and a local
 * file still gets no animated artwork at all.
 */
object CanvasSourcePreference {

    private const val PREFS = "bitchord_canvas_preference"
    private const val KEY_PREFER_APPLE = "prefer_apple_for_songs"

    private var prefs: SharedPreferences? = null
    private val _preferred = MutableStateFlow<Set<String>>(emptySet())
    private val _updates = MutableStateFlow(0)

    /** The current set of [key]s asking for Apple first. */
    val preferred: StateFlow<Set<String>> = _preferred.asStateFlow()

    /** Ticks when the set changes, for callers that only need to recompose. */
    val updates: StateFlow<Int> = _updates.asStateFlow()

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        _preferred.value = store.getStringSet(KEY_PREFER_APPLE, emptySet()).orEmpty().toSet()
    }

    fun key(song: Song): String =
        "${song.title.normalizeForMatch()}\n${song.artist.normalizeForMatch()}"

    fun isPreferred(song: Song): Boolean = key(song) in _preferred.value

    fun setPreferred(song: Song, preferred: Boolean) {
        val key = key(song)
        val next = _preferred.value.toMutableSet().apply {
            if (preferred) add(key) else remove(key)
        }.toSet()
        _preferred.value = next
        prefs?.edit()?.putStringSet(KEY_PREFER_APPLE, next)?.apply()
        _updates.value++
    }

    /** Flips the song's preference and returns the value now in force. */
    fun toggle(song: Song): Boolean {
        val next = !isPreferred(song)
        setPreferred(song, next)
        return next
    }
}
