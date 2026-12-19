package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.playback.podcast.EpisodeProgress
import com.music.bitchord.playback.podcast.MAX_EPISODES
import com.music.bitchord.playback.podcast.advance
import kotlinx.serialization.json.Json

/**
 * Where each podcast episode was left, by video id, so it can resume. Its own
 * prefs file: Android's Auto Backup carries it, and the session-restore files
 * (excluded from backup) never touch it. Capped at [MAX_EPISODES].
 */
object EpisodeProgressStore {

    private lateinit var prefs: SharedPreferences
    private var episodes = mutableMapOf<String, EpisodeProgress>()

    @Synchronized
    fun init(context: Context) = load(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    /** Test-only dependency injection; production uses [init]. */
    @Synchronized
    internal fun initForTesting(testPrefs: SharedPreferences) = load(testPrefs)

    private fun load(from: SharedPreferences) {
        prefs = from
        // A corrupt file costs the resume points, never playback.
        episodes = runCatching {
            Json.decodeFromString<Map<String, EpisodeProgress>>(prefs.getString(KEY, null) ?: "{}")
        }.getOrDefault(emptyMap()).toMutableMap()
    }

    @Synchronized
    fun get(videoId: String): EpisodeProgress? = episodes[videoId]

    /** The episode is at [positionMs]; save it, marking it played near the end. */
    @Synchronized
    fun record(videoId: String, positionMs: Long, durationMs: Long, now: Long = System.currentTimeMillis()) {
        episodes[videoId] = episodes[videoId].advance(positionMs, durationMs, now)
        if (episodes.size > MAX_EPISODES) {
            episodes.entries.sortedBy { it.value.updatedAt }.take(episodes.size - MAX_EPISODES)
                .forEach { episodes.remove(it.key) }
        }
        // shortcut: re-encodes every entry (≤ 500, a few ms) per save, every 10 s at most; batch if saves get hotter.
        prefs.edit().putString(KEY, Json.encodeToString(episodes as Map<String, EpisodeProgress>)).apply()
    }

    private const val PREFS_NAME = "bitchord_episode_progress"
    private const val KEY = "episodes"
}
