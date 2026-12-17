package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.playback.podcast.EpisodeProgress
import com.music.bitchord.playback.podcast.MAX_EPISODES
import com.music.bitchord.playback.podcast.advance
import com.music.bitchord.playback.podcast.markedPlayed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Where each podcast episode was left, by video id, so it can resume. Its own
 * prefs file: Android's Auto Backup carries it, and the session-restore files
 * (excluded from backup) never touch it. Capped at [MAX_EPISODES].
 */
object EpisodeProgressStore {

    private lateinit var prefs: SharedPreferences
    private var episodes = mutableMapOf<String, EpisodeProgress>()
    private val _changes = MutableStateFlow<Map<String, EpisodeProgress>>(emptyMap())

    /** Every episode's progress, republished on each change, for the rows that show it. */
    val changes: StateFlow<Map<String, EpisodeProgress>> = _changes.asStateFlow()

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
        _changes.value = episodes.toMap()
    }

    @Synchronized
    fun get(videoId: String): EpisodeProgress? = episodes[videoId]

    /**
     * The episode is at [positionMs]; save it, marking it played near the end.
     * [title], [show] and [artworkUrl] refresh its snapshot; null keeps the last.
     */
    @Synchronized
    fun record(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        now: Long = System.currentTimeMillis(),
        title: String? = null,
        show: String? = null,
        artworkUrl: String? = null,
    ) {
        val next = episodes[videoId].advance(positionMs, durationMs, now)
        episodes[videoId] = next.copy(
            title = title ?: next.title,
            show = show ?: next.show,
            artworkUrl = artworkUrl ?: next.artworkUrl,
        )
        if (episodes.size > MAX_EPISODES) {
            episodes.entries.sortedBy { it.value.updatedAt }.take(episodes.size - MAX_EPISODES)
                .forEach { episodes.remove(it.key) }
        }
        save()
    }

    /** "Mark as played", from a row's menu. */
    @Synchronized
    fun markPlayed(videoId: String, now: Long = System.currentTimeMillis()) {
        episodes[videoId] = episodes[videoId].markedPlayed(now)
        save()
    }

    /** "Mark as unplayed": forget the episode, so it plays from the top. */
    @Synchronized
    fun clear(videoId: String) {
        if (episodes.remove(videoId) != null) save()
    }

    private fun save() {
        // shortcut: re-encodes every entry (≤ 500, a few ms) per save, every 10 s at most; batch if saves get hotter.
        prefs.edit().putString(KEY, Json.encodeToString(episodes as Map<String, EpisodeProgress>)).apply()
        _changes.value = episodes.toMap()
    }

    private const val PREFS_NAME = "bitchord_episode_progress"
    private const val KEY = "episodes"
}
