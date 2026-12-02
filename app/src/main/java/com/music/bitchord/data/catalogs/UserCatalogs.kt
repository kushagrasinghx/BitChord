package com.music.bitchord.data.catalogs

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The listener's own catalogs: curated lists resolved to streams at import
 * time, kept separate from [OfflinePlaylists][com.music.bitchord.data.OfflinePlaylists]
 * on purpose — those hold files on this device and drop anything without a
 * file URI, which is every stream a catalog is made of.
 *
 * One JSON document in its own preferences file, published as a flow. Home
 * shelves and the Sources list read it live; deleting the catalog's shelf
 * drops the row.
 */
data class StoredCatalog(
    val id: String,
    val name: String,
    val description: String? = null,
    val songs: List<Song> = emptyList(),
)

object UserCatalogs {
    private const val PREF_NAME = "bitchord_user_catalogs"
    private const val KEY_CATALOGS = "catalogs_json"

    private lateinit var prefs: SharedPreferences
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _catalogs = MutableStateFlow<List<StoredCatalog>>(emptyList())
    val catalogs = _catalogs.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        _catalogs.value = load()
        val loaded = _catalogs.value
        io.launch {
            catalogs.collect { if (it !== loaded) persist(it) }
        }
    }

    fun get(id: String): StoredCatalog? = _catalogs.value.firstOrNull { it.id == id }

    /**
     * Saves a catalog, replacing the same-named one in place so a re-import
     * updates the shelf instead of duplicating it. Ids are stable across
     * updates; Home keys off them.
     */
    fun upsert(name: String, description: String?, songs: List<Song>): StoredCatalog {
        val trimmed = name.trim().ifEmpty { "Imported catalog" }
        var saved: StoredCatalog? = null
        val current = _catalogs.value
        val existing = current.firstOrNull { it.name == trimmed }
        saved = if (existing == null) {
            StoredCatalog(id = "c" + System.currentTimeMillis().toString(36), name = trimmed, description = description, songs = songs)
        } else {
            existing.copy(name = trimmed, description = description, songs = songs)
        }
        _catalogs.value = if (existing == null) current + saved else current.map { if (it.id == saved.id) saved else it }
        return saved
    }

    fun remove(id: String) {
        _catalogs.value = _catalogs.value.filterNot { it.id == id }
    }

    private fun persist(list: List<StoredCatalog>) {
        val array = JSONArray()
        list.forEach { catalog ->
            array.put(
                JSONObject()
                    .put("id", catalog.id)
                    .put("name", catalog.name)
                    .put("description", catalog.description)
                    .put("songs", JSONArray(catalog.songs.map { it.toJson().toString() }.map(::JSONObject))),
            )
        }
        prefs.edit().putString(KEY_CATALOGS, array.toString()).apply()
    }

    private fun load(): List<StoredCatalog> {
        val raw = prefs.getString(KEY_CATALOGS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val songs = obj.optJSONArray("songs")?.let { songs ->
                    (0 until songs.length()).mapNotNull { s ->
                        songs.optJSONObject(s)?.let(::songFrom)
                    }
                }.orEmpty()
                StoredCatalog(
                    id = obj.optString("id").ifEmpty { return@mapNotNull null },
                    name = obj.optString("name").ifEmpty { "Imported catalog" },
                    description = obj.optString("description").takeIf { it.isNotEmpty() },
                    songs = songs,
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun Song.toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("artist", artist)
        .put("thumbnailUrl", thumbnailUrl)
        .put("durationText", durationText)
        .put("artistId", artistId)
        .put("albumId", albumId)
        .put("albumName", albumName)
        .put("isVideo", isVideo)

    private fun songFrom(obj: JSONObject): Song? {
        fun JSONObject.text(key: String): String? =
            if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
        val videoId = obj.text("videoId") ?: return null
        val title = obj.text("title") ?: return null
        val artist = obj.text("artist") ?: return null
        return Song(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = obj.text("thumbnailUrl"),
            durationText = obj.text("durationText"),
            artistId = obj.text("artistId"),
            albumId = obj.text("albumId"),
            albumName = obj.text("albumName"),
            isVideo = obj.optBoolean("isVideo"),
        )
    }
}
