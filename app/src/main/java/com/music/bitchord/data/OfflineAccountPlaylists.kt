package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** An account playlist as far as it can be played with no connection. */
@Serializable
data class OfflineAccountPlaylist(
    val browseId: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    /** The downloaded tracks only, in playlist order. */
    val videoIds: List<String> = emptyList(),
)

/**
 * Which of the account's playlists hold downloaded songs, so the Library can
 * still show them offline.
 *
 * Only downloaded tracks are written to disk, and a playlist with none is not
 * written at all. The full track list of a playlist read this session is held
 * in memory, so that a download made afterwards finds its way into it.
 *
 * Records are kept per listener ([owner]): one account's playlists must not
 * show up under another.
 */
object OfflineAccountPlaylists {

    private class Seen(val info: OfflineAccountPlaylist, val members: List<String>, val complete: Boolean)

    private const val PREF_NAME = "bitchord_offline_account_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"
    private const val KEY_INDEXED = "indexed:"

    /** How long one walk of the library stands while nothing has changed. */
    private const val INDEX_MAX_AGE_MILLIS = 24L * 60 * 60 * 1000

    private lateinit var prefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(
        String.serializer(),
        MapSerializer(String.serializer(), OfflineAccountPlaylist.serializer()),
    )

    private val lock = Any()

    /** owner -> browseId -> record. Guarded by [lock]. */
    private val stored = HashMap<String, LinkedHashMap<String, OfflineAccountPlaylist>>()

    /** (owner, browseId) -> what was last read of it. Guarded by [lock]. */
    private val seen = HashMap<Pair<String, String>, Seen>()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            val saved = runCatching {
                json.decodeFromString(serializer, prefs.getString(KEY_PLAYLISTS, null) ?: "{}")
            }.getOrDefault(emptyMap())
            saved.forEach { (owner, playlists) -> stored[owner] = LinkedHashMap(playlists) }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            Downloads.saved.collect { onDownloadsChanged(it.keys) }
        }
    }

    /**
     * Notes the tracks just read for one playlist. [complete] is false for a
     * first page or a walk that broke off, which then only adds to what is
     * already known.
     */
    fun record(
        owner: String,
        info: OfflineAccountPlaylist,
        members: List<String>,
        complete: Boolean,
        downloaded: Set<String> = Downloads.saved.value.keys,
    ) = synchronized(lock) {
        val key = owner to info.browseId
        val all = if (complete) members else (members + seen[key]?.members.orEmpty()).distinct()
        val entry = Seen(info, all, complete)
        seen[key] = entry
        if (apply(owner, entry, downloaded)) persist()
    }

    fun onDownloadsChanged(downloaded: Set<String>) = synchronized(lock) {
        var changed = false
        seen.forEach { (key, entry) -> if (apply(key.first, entry, downloaded)) changed = true }
        if (changed) persist()
    }

    /** The playlists with something to play, each cut to what is downloaded now. */
    fun available(
        owner: String,
        downloaded: Set<String> = Downloads.saved.value.keys,
    ): List<OfflineAccountPlaylist> = synchronized(lock) {
        stored[owner]?.values.orEmpty().mapNotNull { it.keeping(downloaded) }
    }

    fun find(
        owner: String,
        browseId: String,
        downloaded: Set<String> = Downloads.saved.value.keys,
    ): OfflineAccountPlaylist? = synchronized(lock) {
        stored[owner]?.get(browseId)?.keeping(downloaded)
    }

    /** Whether this playlist's tracks have been read since the app started. */
    fun isKnown(owner: String, browseId: String): Boolean = synchronized(lock) { (owner to browseId) in seen }

    /**
     * Follows a listing of the account's playlists that was actually read:
     * one that is gone is dropped, one renamed takes its new name.
     */
    fun syncLibrary(owner: String, listed: List<OfflineAccountPlaylist>) = synchronized(lock) {
        val byId = listed.associateBy { it.browseId }
        seen.keys.removeAll { it.first == owner && it.second !in byId }
        val playlists = stored[owner] ?: return@synchronized
        var changed = playlists.keys.retainAll(byId.keys)
        playlists.entries.forEach { entry ->
            val now = byId.getValue(entry.key).copy(videoIds = entry.value.videoIds)
            if (now != entry.value) {
                entry.setValue(now)
                changed = true
            }
        }
        if (changed) persist()
    }

    fun remove(owner: String, browseId: String) = synchronized(lock) {
        seen.remove(owner to browseId)
        if (stored[owner]?.remove(browseId) != null) persist()
    }

    /** Everything held for owners starting with [prefix]; all of it for "". */
    fun forget(prefix: String) = synchronized(lock) {
        seen.keys.removeAll { it.first.startsWith(prefix) }
        if (stored.keys.removeAll { it.startsWith(prefix) }) persist()
        if (this::prefs.isInitialized) {
            val marks = prefs.all.keys.filter { it.startsWith(KEY_INDEXED + prefix) }
            prefs.edit().apply { marks.forEach(::remove) }.apply()
        }
    }

    /**
     * Whether the library is worth walking again: the downloads or the
     * playlists have changed since the last walk, or it was long ago.
     */
    fun indexDue(owner: String, playlistIds: Collection<String>, now: Long = System.currentTimeMillis()): Boolean {
        if (!this::prefs.isInitialized) return true
        val mark = prefs.getString(KEY_INDEXED + owner, null) ?: return true
        val at = mark.substringAfter('@', "").toLongOrNull() ?: return true
        return mark.substringBefore('@') != fingerprint(playlistIds) || now - at > INDEX_MAX_AGE_MILLIS
    }

    fun markIndexed(owner: String, playlistIds: Collection<String>, now: Long = System.currentTimeMillis()) {
        if (!this::prefs.isInitialized) return
        prefs.edit().putString(KEY_INDEXED + owner, "${fingerprint(playlistIds)}@$now").apply()
    }

    private fun fingerprint(playlistIds: Collection<String>): String =
        "${Downloads.saved.value.keys.sorted().hashCode()}:${playlistIds.sorted().hashCode()}"

    private fun OfflineAccountPlaylist.keeping(downloaded: Set<String>): OfflineAccountPlaylist? =
        copy(videoIds = videoIds.filter { it in downloaded }).takeIf { it.videoIds.isNotEmpty() }

    /** Writes [entry] into [stored]; returns whether anything changed. */
    private fun apply(owner: String, entry: Seen, downloaded: Set<String>): Boolean {
        val playlists = stored.getOrPut(owner) { LinkedHashMap() }
        val id = entry.info.browseId
        val before = playlists[id]
        var ids = entry.members.filter { it in downloaded }
        // Part of a listing says nothing about the tracks it did not reach.
        if (!entry.complete) {
            val read = entry.members.toHashSet()
            ids = ids + before?.videoIds.orEmpty().filter { it !in read && it in downloaded }
        }
        val after = if (ids.isEmpty()) null else entry.info.copy(videoIds = ids.distinct())
        if (after == before) return false
        if (after == null) playlists.remove(id) else playlists[id] = after
        return true
    }

    private fun persist() {
        if (!this::prefs.isInitialized) return
        val snapshot = stored.filterValues { it.isNotEmpty() }
        prefs.edit().putString(KEY_PLAYLISTS, json.encodeToString(serializer, snapshot)).apply()
    }
}
