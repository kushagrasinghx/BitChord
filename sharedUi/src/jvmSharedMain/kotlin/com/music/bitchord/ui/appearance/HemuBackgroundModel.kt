package com.music.bitchord.ui.appearance

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Screen destinations supported for custom background customization.
 */
@Serializable
enum class BackgroundScreen(val id: String, val label: String) {
    GLOBAL("global", "Global Default"),
    HOME("home", "Home"),
    NOW_PLAYING("now_playing", "Now Playing"),
    LIBRARY("library", "Library"),
    PLAYLISTS("playlists", "Playlists"),
    ARTISTS("artists", "Artists"),
    ALBUMS("albums", "Albums"),
    SETTINGS("settings", "Settings"),
    SEARCH("search", "Search / Explore");

    companion object {
        fun fromId(id: String): BackgroundScreen =
            entries.find { it.id.equals(id, ignoreCase = true) } ?: GLOBAL
    }
}

/**
 * How background images fit their container.
 */
@Serializable
enum class BackgroundFitMode(val label: String) {
    COVER("Cover (Fill screen)"),
    FIT("Fit (Entire image)"),
    FILL_BOUNDS("Stretch (Fill bounds)")
}

/**
 * Positioning alignment for background images when cropping occurs.
 */
@Serializable
enum class BackgroundAlignment(val label: String) {
    CENTER("Center"),
    TOP("Top"),
    BOTTOM("Bottom")
}

/**
 * Configuration for a single screen's background.
 */
@Serializable
data class BackgroundConfig(
    val imagePath: String? = null,
    val opacity: Float = 0.85f,
    val darkOverlayAlpha: Float = 0.40f,
    val blurRadiusDp: Float = 0f,
    val fitMode: BackgroundFitMode = BackgroundFitMode.COVER,
    val alignment: BackgroundAlignment = BackgroundAlignment.CENTER,
) {
    val hasValidImage: Boolean
        get() = !imagePath.isNullOrBlank() && File(imagePath).let { it.exists() && it.isFile && it.length() > 0 }
}

/**
 * Resolved background to be rendered by the surface.
 */
data class EffectiveBackground(
    val imageFile: File,
    val opacity: Float,
    val darkOverlayAlpha: Float,
    val blurRadiusDp: Float,
    val fitMode: BackgroundFitMode,
    val alignment: BackgroundAlignment,
    val isInherited: Boolean,
    val sourceScreen: BackgroundScreen,
)

/**
 * Global reactive state for Hemu background customizations.
 */
object HemuBackgroundState {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _configs = MutableStateFlow<Map<BackgroundScreen, BackgroundConfig>>(emptyMap())
    val configs: StateFlow<Map<BackgroundScreen, BackgroundConfig>> = _configs.asStateFlow()

    private var onPersistenceCallback: ((String) -> Unit)? = null

    fun initialize(serializedJson: String?, onSave: (String) -> Unit) {
        onPersistenceCallback = onSave
        if (!serializedJson.isNullOrBlank()) {
            runCatching {
                val map = json.decodeFromString<Map<String, BackgroundConfig>>(serializedJson)
                _configs.value = map.mapKeys { (k, _) -> BackgroundScreen.fromId(k) }
            }
        }
    }

    fun getConfig(screen: BackgroundScreen): BackgroundConfig =
        _configs.value[screen] ?: BackgroundConfig()

    fun resolve(screen: BackgroundScreen): EffectiveBackground? {
        val currentConfigs = _configs.value
        val screenConfig = currentConfigs[screen]
        if (screenConfig != null && screenConfig.hasValidImage) {
            return EffectiveBackground(
                imageFile = File(screenConfig.imagePath!!),
                opacity = screenConfig.opacity.coerceIn(0.1f, 1.0f),
                darkOverlayAlpha = screenConfig.darkOverlayAlpha.coerceIn(0.0f, 0.9f),
                blurRadiusDp = screenConfig.blurRadiusDp.coerceIn(0f, 30f),
                fitMode = screenConfig.fitMode,
                alignment = screenConfig.alignment,
                isInherited = false,
                sourceScreen = screen,
            )
        }
        val globalConfig = currentConfigs[BackgroundScreen.GLOBAL]
        if (globalConfig != null && globalConfig.hasValidImage) {
            val effOpacity = screenConfig?.opacity ?: globalConfig.opacity
            val effOverlay = screenConfig?.darkOverlayAlpha ?: globalConfig.darkOverlayAlpha
            val effBlur = screenConfig?.blurRadiusDp ?: globalConfig.blurRadiusDp
            val effFit = screenConfig?.fitMode ?: globalConfig.fitMode
            val effAlign = screenConfig?.alignment ?: globalConfig.alignment
            return EffectiveBackground(
                imageFile = File(globalConfig.imagePath!!),
                opacity = effOpacity.coerceIn(0.1f, 1.0f),
                darkOverlayAlpha = effOverlay.coerceIn(0.0f, 0.9f),
                blurRadiusDp = effBlur.coerceIn(0f, 30f),
                fitMode = effFit,
                alignment = effAlign,
                isInherited = true,
                sourceScreen = BackgroundScreen.GLOBAL,
            )
        }
        return null
    }

    fun updateConfig(screen: BackgroundScreen, transform: (BackgroundConfig) -> BackgroundConfig) {
        val current = _configs.value.toMutableMap()
        val old = current[screen] ?: BackgroundConfig()
        val updated = transform(old)
        current[screen] = updated
        _configs.value = current
        save()
    }

    fun setScreenImage(screen: BackgroundScreen, filePath: String?) {
        updateConfig(screen) { it.copy(imagePath = filePath) }
    }

    fun resetScreen(screen: BackgroundScreen) {
        val current = _configs.value.toMutableMap()
        current.remove(screen)
        _configs.value = current
        save()
    }

    fun resetAll() {
        _configs.value = emptyMap()
        save()
    }

    fun applyToAll(config: BackgroundConfig) {
        val current = mutableMapOf<BackgroundScreen, BackgroundConfig>()
        BackgroundScreen.entries.forEach { screen ->
            current[screen] = config
        }
        _configs.value = current
        save()
    }

    fun applyScreenToAll(sourceScreen: BackgroundScreen) {
        val src = resolve(sourceScreen) ?: return
        val config = BackgroundConfig(
            imagePath = src.imageFile.absolutePath,
            opacity = src.opacity,
            darkOverlayAlpha = src.darkOverlayAlpha,
            blurRadiusDp = src.blurRadiusDp,
            fitMode = src.fitMode,
            alignment = src.alignment,
        )
        applyToAll(config)
    }

    private fun save() {
        val map = _configs.value.mapKeys { (k, _) -> k.id }
        val serialized = json.encodeToString(map)
        onPersistenceCallback?.invoke(serialized)
    }
}
