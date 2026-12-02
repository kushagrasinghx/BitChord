package com.music.bitchord.data.catalogs

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.sources.addon.AddonClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Browsable catalogs, separate from streaming addons on purpose: an entry
 * here is a `catalog.json` file — the same manifest shape, but owned by
 * this registry, shown on Home, and never asked for streams. What an
 * addon declares in its own `manifest.json` stays that addon's business.
 */
@Serializable
data class CatalogSource(
    val id: String,
    val name: String,
    val baseUrl: String,
    val enabled: Boolean = true,
)

object CatalogSources {
    private const val PREF_NAME = "bitchord_catalogs"
    private const val KEY_SOURCES = "catalogs_json"

    private val json = Json { ignoreUnknownKeys = true }

    private lateinit var prefs: SharedPreferences
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _configs = MutableStateFlow<List<CatalogSource>>(emptyList())

    /** In the order they were added. */
    val configs = _configs.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        _configs.value = load()
        val loaded = _configs.value
        io.launch { configs.collect { if (it !== loaded) persist(it) } }
    }

    /**
     * Identifies what is at the pasted address: fetches its `catalog.json`
     * and builds the source entry. Throws [AddonException][com.music.bitchord.data.sources.addon.AddonException]
     * (or an I/O error) with a UI-ready message when there is nothing usable.
     */
    suspend fun identify(rawUrl: String): Result<CatalogSource> = runCatching {
        val base = AddonClient.normalizeBase(rawUrl.trim())
        require(base.startsWith("http://") || base.startsWith("https://")) {
            "That is not a usable address"
        }
        val manifest = AddonClient(base, null).catalogManifest().getOrThrow()
        val id = manifest.id.ifBlank { base }
        CatalogSource(
            id = "catalog:$id",
            name = manifest.displayName.ifBlank { base },
            baseUrl = base,
        )
    }

    /** Adds or replaces by id, so re-adding a changed file updates it. */
    fun add(source: CatalogSource) {
        _configs.value = _configs.value.filterNot { it.id == source.id } + source
    }

    fun remove(id: String) {
        _configs.value = _configs.value.filterNot { it.id == id }
    }

    /**
     * Re-fetches the catalog file and repairs the entry in place: a moved
     * server updates its name and address, a dead one reports why. The row
     * id and the listener's toggle survive either way.
     */
    suspend fun revalidate(id: String): Result<CatalogSource> {
        val current = configs.value.firstOrNull { it.id == id }
            ?: return Result.failure(IllegalStateException("That catalog is gone"))
        return runCatching {
            val fresh = identify(current.baseUrl).getOrThrow()
            val updated = fresh.copy(id = current.id, enabled = current.enabled)
            _configs.value = _configs.value.map { if (it.id == current.id) updated else it }
            updated
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        _configs.value = _configs.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
    }

    private fun persist(list: List<CatalogSource>) {
        prefs.edit().putString(KEY_SOURCES, json.encodeToString(list)).apply()
    }

    private fun load(): List<CatalogSource> {
        val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<CatalogSource>>(raw) }
            .getOrDefault(emptyList())
            .filter { it.baseUrl.isNotBlank() }
            .distinctBy { it.id.ifBlank { it.baseUrl } }
            .map { it.copy(id = it.id.ifBlank { "catalog:${it.baseUrl}" }) }
    }
}
