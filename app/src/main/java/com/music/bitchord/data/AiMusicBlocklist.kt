package com.music.bitchord.data

import com.music.bitchord.data.DebugLog as Log
import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Owns the community AI-artist blocklist and the listener's own blocks.
 *
 * ## The community list
 *
 * [AiSList](https://github.com/Override92/AiSList) is a community-maintained
 * list of YouTube channels that use AI-generated music, published under
 * CC BY-NC 4.0. It is *not* bundled with BitChord: the licence does not allow
 * redistributing it with the app, and a list this size is better fresh than
 * frozen into an APK. The text is downloaded once, cached in the app's files
 * directory, and refreshed weekly while the filter is on. The settings screen
 * names the source and its licence beside the download row.
 *
 * ## What is stored where
 *
 * The downloaded text lives in [FILE_NAME]; the time it was fetched and the
 * listener's own blocks live in [PREFS]. [AiMusicFilter] holds the parsed
 * sets, because that is what every recommendation call reads.
 *
 * ## Startup
 *
 * [init] is called once from `BitChordApplication`, after `AppSettings.init`.
 * The personal blocklist and the enabled switch are installed synchronously —
 * both are tiny — while the cached text is read and parsed on a background
 * thread. If the listener has the filter on, that background pass also
 * refreshes the list when it is missing or more than [REFRESH_AFTER_MS] old.
 * Home's own reloader watches [AiMusicFilter.state] and rebuilds when the
 * parsed list lands, so the first page is never permanently unfiltered.
 */
object AiMusicBlocklist {

    private const val TAG = "BitChord"

    /** AiSList's high-confidence blocklist. See the object doc for the licence. */
    private const val URL =
        "https://raw.githubusercontent.com/Override92/AiSList/main/AiSList/aislist_blocklist.txt"

    private const val PREFS = "ai_music_blocklist"
    private const val KEY_USER_BLOCKED = "user_blocked"
    private const val KEY_CACHED_AT = "cached_at"
    private const val FILE_NAME = "aislist_blocklist.txt"

    /** A week: the list is maintained continuously, but nothing here is urgent. */
    private const val REFRESH_AFTER_MS = 7L * 24 * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    @Volatile private var refreshing = false

    private val _refreshing = MutableStateFlow(false)

    /** Whether a download is in flight, for the settings row. */
    val refreshingFlow: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)

    /** The last download failure, or null after a success. */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun init(context: Context) {
        if (this::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_USER_BLOCKED, null)?.let { stored ->
            runCatching { json.decodeFromString<List<BlockedArtist>>(stored) }
                .onSuccess(AiMusicFilter::setUserBlocked)
                .onFailure { Log.w(TAG, "AI blocklist unreadable: ${it.message}") }
        }
        AiMusicFilter.setEnabled(AppSettings.aiMusicFilterEnabled.value)
        scope.launch {
            loadCached()
            // Follows the switch rather than only reading it once, so a
            // settings import or a change made elsewhere is picked up too.
            AppSettings.aiMusicFilterEnabled.collect { enabled ->
                AiMusicFilter.setEnabled(enabled)
                if (enabled) ensureDataset()
            }
        }
    }

    /** Switches the community list on or off. Personal blocks are unaffected. */
    fun setEnabled(enabled: Boolean) {
        AppSettings.setAiMusicFilterEnabled(enabled)
        AiMusicFilter.setEnabled(enabled)
        if (enabled) ensureDataset()
    }

    /**
     * Downloads the community list and installs it.
     *
     * Safe to call from the settings row: a second call while one is running is
     * ignored, and a failure leaves the previously cached list in place.
     */
    fun refresh() {
        if (refreshing || !this::appContext.isInitialized) return
        refreshing = true
        _refreshing.value = true
        _lastError.value = null
        scope.launch {
            try {
                val request = Request.Builder()
                    .url(URL)
                    .header("User-Agent", "BitChord")
                    .build()
                val text = Http.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    response.body?.string() ?: error("empty response")
                }
                val parsed = AiMusicBlocklistFormat.parse(text)
                if (parsed.size == 0) error("the blocklist came back empty")

                val target = File(appContext.filesDir, FILE_NAME)
                val temp = File(appContext.filesDir, "$FILE_NAME.tmp")
                temp.writeText(text)
                if (!temp.renameTo(target)) {
                    target.delete()
                    check(temp.renameTo(target)) { "could not replace the cached blocklist" }
                }

                val fetchedAt = System.currentTimeMillis()
                prefs.edit().putLong(KEY_CACHED_AT, fetchedAt).apply()
                AiMusicFilter.setDataset(
                    parsed.handles,
                    parsed.channelIds,
                    parsed.updated ?: dateOf(fetchedAt),
                    parsed.size,
                )
                Log.i(TAG, "AiSList installed: ${parsed.handles.size} handles, ${parsed.channelIds.size} channels")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _lastError.value = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "AiSList refresh failed: ${e.message}")
            } finally {
                refreshing = false
                _refreshing.value = false
            }
        }
    }

    /**
     * Blocks one artist for this listener, from a song's menu.
     *
     * The block applies immediately, whether or not the community list is on;
     * that is what makes the row honest. Returns null when the artist was
     * already blocked.
     */
    fun blockArtist(name: String, channelId: String? = null): BlockedArtist? {
        val entry = AiMusicFilter.blockArtist(name, channelId) ?: return null
        persistUserBlocked()
        return entry
    }

    /** Removes one artist from the listener's own blocklist. */
    fun unblockArtist(artist: BlockedArtist) {
        AiMusicFilter.unblockArtist(artist)
        persistUserBlocked()
    }

    private fun ensureDataset() {
        if (!this::prefs.isInitialized) return
        val fetchedAt = prefs.getLong(KEY_CACHED_AT, 0L)
        val fresh = fetchedAt > 0 && System.currentTimeMillis() - fetchedAt < REFRESH_AFTER_MS
        if (!fresh) refresh()
    }

    private fun loadCached() {
        val file = File(appContext.filesDir, FILE_NAME)
        if (!file.isFile) return
        val parsed = runCatching { AiMusicBlocklistFormat.parse(file.readText()) }
            .onFailure { Log.w(TAG, "cached AI blocklist unreadable: ${it.message}") }
            .getOrNull()
            ?: return
        if (parsed.size == 0) return
        val fetchedAt = prefs.getLong(KEY_CACHED_AT, file.lastModified())
        AiMusicFilter.setDataset(
            parsed.handles,
            parsed.channelIds,
            parsed.updated ?: dateOf(fetchedAt),
            parsed.size,
        )
    }

    private fun persistUserBlocked() {
        if (!this::prefs.isInitialized) return
        runCatching { json.encodeToString(AiMusicFilter.state.value.userBlocked) }
            .onSuccess { prefs.edit().putString(KEY_USER_BLOCKED, it).apply() }
            .onFailure { Log.w(TAG, "AI blocklist not saved: ${it.message}") }
    }

    private fun dateOf(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate().toString()
}
