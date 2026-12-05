package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Stores streamed tracks liked while signed out, so guests get a working
 * Liked Songs experience before connecting a YouTube Music account.
 *
 * Kept separate from [OfflinePlaylists], which is keyed by `localUri` for
 * device audio files that have no YouTube Music identity to sync.
 * Once the user signs in, pending entries here are pushed to YouTube Music
 * and cleared as each rating succeeds.
 */
object GuestLikedSongs {
    const val BROWSE_ID = "local:guest:liked"

    private const val PREF_NAME = "bitchord_guest_liked"
    private const val KEY_SONGS = "songs_json"
    private const val KEY_SYNC_ACCOUNT = "sync_account_id"

    private lateinit var prefs: SharedPreferences
    private val lock = Any()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var syncAccountId: String? = null

    private val _songs = MutableStateFlow<List<Song>>(emptyList())

    /** Newest liked first, matching YouTube Liked Music and [OfflinePlaylists]. */
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())

    /** Video IDs currently liked as a guest, for O(1) lookup across UI and service. */
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val initial = load()
        synchronized(lock) {
            syncAccountId = prefs.getString(KEY_SYNC_ACCOUNT, null)?.takeIf { it.isNotBlank() }
            publish(initial)
        }
        val loaded = _songs.value
        io.launch {
            songs.filter { it !== loaded }.conflate().collect { persist(it) }
        }
    }

    fun isGuestLikedPage(browseId: String?): Boolean = browseId == BROWSE_ID

    fun isLiked(videoId: String): Boolean = videoId.isNotBlank() && videoId in _likedIds.value

    /** Likes or unlikes a streamed track while signed out; returns whether it is liked now. */
    fun toggleLike(song: Song): Boolean {
        val key = song.videoId.trim()
        if (key.isEmpty()) return false
        var nowLiked = false
        synchronized(lock) {
            val current = _songs.value
            val alreadyLiked = key in _likedIds.value
            val updated = if (alreadyLiked) {
                nowLiked = false
                current.filterNot { it.videoId == key }
            } else {
                nowLiked = true
                listOf(song.stored()) + current.filterNot { it.videoId == key }
            }
            if (updated.isEmpty() && syncAccountId != null) {
                setSyncAccountLocked(null)
            }
            publish(updated)
        }
        return nowLiked
    }

    fun hasPendingSongs(): Boolean = _songs.value.isNotEmpty()

    /**
     * Binds pending guest likes to the account that signed in so an
     * interrupted sync retries only for that same account and never leaks into
     * another Google session on account switch.
     */
    fun claimForAccount(accountId: String?) {
        val target = accountId?.takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            if (_songs.value.isNotEmpty() && syncAccountId == null) {
                setSyncAccountLocked(target)
            }
        }
    }

    fun pendingForAccount(accountId: String?): List<Song> = synchronized(lock) {
        val current = _songs.value
        if (current.isEmpty()) return@synchronized emptyList()
        val claimed = syncAccountId
        if (claimed == null || claimed == accountId) current else emptyList()
    }

    fun markSynced(videoId: String) = remove(videoId)

    fun remove(videoId: String) {
        if (videoId.isBlank()) return
        synchronized(lock) {
            val updated = _songs.value.filterNot { it.videoId == videoId }
            if (updated.isEmpty() && syncAccountId != null) {
                setSyncAccountLocked(null)
            }
            publish(updated)
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            syncAccountId = null
            publish(emptyList())
        }
    }

    private fun setSyncAccountLocked(accountId: String?) {
        syncAccountId = accountId
        if (this::prefs.isInitialized) {
            prefs.edit().apply {
                if (accountId == null) remove(KEY_SYNC_ACCOUNT) else putString(KEY_SYNC_ACCOUNT, accountId)
            }.apply()
        }
    }

    private fun publish(list: List<Song>) {
        val deduped = list.filter { it.videoId.isNotBlank() }.distinctBy { it.videoId }
        _songs.value = deduped
        _likedIds.value = deduped.mapTo(HashSet()) { it.videoId }
    }

    private fun Song.stored(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
    )

    private fun load(): List<Song> {
        val raw = prefs.getString(KEY_SONGS, null) ?: return emptyList()
        return runCatching { GuestLikedCodec.decode(raw) }.getOrElse {
            DebugLog.w("BitChord", "Guest liked songs unreadable: ${it.message}")
            emptyList()
        }
    }

    private fun persist(list: List<Song>) {
        runCatching {
            prefs.edit().putString(KEY_SONGS, GuestLikedCodec.encode(list)).apply()
        }.onFailure { DebugLog.w("BitChord", "Guest liked songs not saved: ${it.message}") }
    }
}

/** Pure JSON codec for [GuestLikedSongs], kept free of Android [Context] for unit testing. */
internal object GuestLikedCodec {

    fun encode(songs: List<Song>): String = buildJsonArray {
        songs.forEach { song ->
            if (song.videoId.isBlank()) return@forEach
            add(
                buildJsonObject {
                    put("videoId", song.videoId)
                    put("title", song.title)
                    put("artist", song.artist)
                    song.thumbnailUrl?.let { put("thumbnailUrl", it) }
                    song.durationText?.let { put("durationText", it) }
                    song.artistId?.let { put("artistId", it) }
                    song.albumId?.let { put("albumId", it) }
                    song.albumName?.let { put("albumName", it) }
                    if (song.isVideo) put("isVideo", true)
                },
            )
        }
    }.toString()

    fun decode(raw: String): List<Song> {
        val array = Json.parseToJsonElement(raw).jsonArray
        val songs = ArrayList<Song>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val videoId = obj.text("videoId") ?: continue
            songs.add(
                Song(
                    videoId = videoId,
                    title = obj.text("title").orEmpty(),
                    artist = obj.text("artist").orEmpty(),
                    thumbnailUrl = obj.text("thumbnailUrl"),
                    durationText = obj.text("durationText"),
                    artistId = obj.text("artistId"),
                    albumId = obj.text("albumId"),
                    albumName = obj.text("albumName"),
                    isVideo = obj.bool("isVideo") ?: false,
                ),
            )
        }
        return songs.distinctBy { it.videoId }
    }

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.bool(key: String): Boolean? =
        (get(key) as? JsonPrimitive)?.booleanOrNull
}

/** Pure paced sync engine that pushes guest likes to YouTube Music on sign-in. */
internal object GuestLikedSync {

    private const val DEFAULT_PAUSE_MILLIS = 400L

    data class SyncResult(
        val syncedIds: Set<String>,
        val remainingCount: Int,
        val failed: Boolean,
    )

    suspend fun sync(
        pendingNewestFirst: List<Song>,
        alreadyOnlineIds: Set<String> = emptySet(),
        shouldContinue: () -> Boolean = { true },
        rate: suspend (String) -> Result<Unit>,
        onSynced: (String) -> Unit,
        pause: suspend () -> Unit = { delay(DEFAULT_PAUSE_MILLIS) },
    ): SyncResult {
        if (pendingNewestFirst.isEmpty()) {
            return SyncResult(syncedIds = emptySet(), remainingCount = 0, failed = false)
        }
        // Push oldest-first so the most recently liked guest song lands at the top of Liked Music.
        val ordered = pendingNewestFirst.asReversed()
        val synced = LinkedHashSet<String>()
        var remaining = ordered.size
        for ((index, song) in ordered.withIndex()) {
            if (!currentCoroutineContext().isActive || !shouldContinue()) {
                return SyncResult(syncedIds = synced, remainingCount = remaining, failed = false)
            }
            val videoId = song.videoId
            if (videoId in alreadyOnlineIds) {
                onSynced(videoId)
                synced += videoId
                remaining--
                continue
            }
            val result = rate(videoId)
            if (result.isFailure) {
                return SyncResult(syncedIds = synced, remainingCount = remaining, failed = true)
            }
            onSynced(videoId)
            synced += videoId
            remaining--
            if (index < ordered.lastIndex) {
                pause()
            }
        }
        return SyncResult(syncedIds = synced, remainingCount = 0, failed = false)
    }
}
