package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Pre-fetches and caches the next 3 upcoming songs in RAM for zero-latency gapless transitions.
 */
internal object DesktopPreFetchManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memoryCache = ConcurrentHashMap<String, DesktopStream>()

    private val _enabled = MutableStateFlow(true)
    val enabled = _enabled.asStateFlow()

    private val _prefetchedCount = MutableStateFlow(0)
    val prefetchedCount = _prefetchedCount.asStateFlow()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        if (!value) clear()
    }

    /**
     * Inspects the upcoming queue and warms up the next 3 songs in RAM.
     */
    fun prefetchUpcoming(upcomingSongs: List<Song>) {
        if (!_enabled.value || upcomingSongs.isEmpty()) return
        val target = upcomingSongs.take(3)
        scope.launch {
            for (song in target) {
                if (memoryCache.containsKey(song.videoId)) continue
                runCatching {
                    val local = DesktopDownloadManager.savedFile(song)?.toAbsolutePath()?.toString()
                    val stream = if (local != null) {
                        DesktopStream(local)
                    } else {
                        DesktopMusicSources.resolve(song).getOrNull()
                    }
                    if (stream != null) {
                        memoryCache[song.videoId] = stream
                        _prefetchedCount.value = memoryCache.size
                        DesktopTrackLog.log("⚡ [RAM Pre-Fetch] Buffered next track '${song.title}' in memory")
                    }
                }
            }
        }
    }

    /**
     * Returns the pre-fetched stream if available in RAM.
     */
    fun get(videoId: String): DesktopStream? = memoryCache[videoId]

    /**
     * Clears cached streams.
     */
    fun clear() {
        memoryCache.clear()
        _prefetchedCount.value = 0
    }

    /**
     * Evicts tracks that are no longer in the active queue to conserve memory.
     */
    fun prune(activeVideoIds: Set<String>) {
        memoryCache.keys.retainAll(activeVideoIds)
        _prefetchedCount.value = memoryCache.size
    }
}
