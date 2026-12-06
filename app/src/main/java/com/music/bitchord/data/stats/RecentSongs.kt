package com.music.azmusic.data.stats

import android.content.Context
import android.content.SharedPreferences
import com.music.azmusic.data.model.ShelfItem
import com.music.azmusic.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The songs the listener started most recently, newest first: what "Listen again" shows.
 *
 * It is written the moment a track begins, not when it has been listened to long enough to
 * count as a play, so one song played is one song listed, at once. It is kept apart from the
 * listening statistics, which are about how much was played and wait for a threshold.
 */
object RecentSongs {
    private const val KEEP = 30
    private var prefs: SharedPreferences? = null
    private val list = ArrayList<Song>()
    private val _items = MutableStateFlow<List<ShelfItem>>(emptyList())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The same songs as shelf items, for Home. Empty until something has been played. */
    val shelfItems: StateFlow<List<ShelfItem>> = _items.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("recent_songs", Context.MODE_PRIVATE)
        prefs = p
        val known = list.mapTo(HashSet()) { it.videoId }
        p.getString("songs", null)?.lineSequence()?.forEach { line ->
            val field = line.split('\t')
            if (field.size >= 4 && field[0].isNotBlank() && field[0] !in known) {
                list.add(Song(videoId = field[0], title = field[1], artist = field[2], thumbnailUrl = field[3].ifBlank { null }))
            }
        }
        publishLocked()
        if (list.isEmpty()) seedFromStats()
    }

    @Synchronized
    fun push(song: Song) {
        if (song.videoId.isBlank()) return
        list.removeAll { it.videoId == song.videoId }
        list.add(0, song)
        while (list.size > KEEP) list.removeAt(list.size - 1)
        persistLocked()
        publishLocked()
    }

    private fun persistLocked() {
        prefs?.edit()?.putString(
            "songs",
            list.joinToString("\n") { song ->
                listOf(song.videoId, song.title, song.artist, song.thumbnailUrl.orEmpty())
                    .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
            },
        )?.apply()
    }

    private fun publishLocked() {
        _items.value = list.map {
            ShelfItem(title = it.title, subtitle = it.artist, thumbnailUrl = it.thumbnailUrl, videoId = it.videoId, browseId = null)
        }
    }

    /** A listener who played songs before this existed starts from what the statistics remember. */
    private fun seedFromStats() {
        scope.launch {
            delay(4_000)
            val seeded = runCatching { ListeningStats.recentSongs(KEEP) }.getOrDefault(emptyList())
            synchronized(this@RecentSongs) {
                if (list.isEmpty() && seeded.isNotEmpty()) {
                    list.addAll(seeded)
                    persistLocked()
                    publishLocked()
                }
            }
        }
    }
}
