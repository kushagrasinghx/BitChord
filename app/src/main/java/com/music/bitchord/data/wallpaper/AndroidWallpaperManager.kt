package com.music.bitchord.data.wallpaper

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.music.bitchord.ui.appearance.BackgroundScreen
import com.music.bitchord.ui.appearance.HemuBackgroundState
import java.io.File

/**
 * Android native wallpaper storage manager and persistence bridge.
 */
object AndroidWallpaperManager {
    private const val PREFS_NAME = "hemu_wallpapers"
    private const val KEY_CONFIGS = "custom_background_configs"

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_CONFIGS, null)
        HemuBackgroundState.initialize(saved) { serialized ->
            prefs.edit().putString(KEY_CONFIGS, serialized).apply()
        }
    }

    /**
     * Copies a pre-bundled asset wallpaper from assets/wallpapers into persistent app storage.
     */
    fun saveAssetAsWallpaper(context: Context, screen: BackgroundScreen, assetName: String): Boolean {
        return runCatching {
            val wallpaperDir = File(context.filesDir, "wallpapers").apply { mkdirs() }
            val destFile = File(wallpaperDir, "bg_${screen.id}_preset_${assetName}")
            context.assets.open("wallpapers/$assetName").use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            HemuBackgroundState.setScreenImage(screen, destFile.absolutePath)
            true
        }.getOrDefault(false)
    }

    /**
     * Copies the picked image stream into local persistent app storage and updates the state.
     * Reads the stream exactly once to ensure compatibility with single-read Android content URIs.
     */
    fun saveUriAsWallpaper(context: Context, screen: BackgroundScreen, uri: Uri): Boolean {
        return runCatching {
            val contentResolver = context.contentResolver
            val mime = contentResolver.getType(uri) ?: "image/jpeg"
            val ext = when {
                mime.contains("png", ignoreCase = true) -> "png"
                mime.contains("webp", ignoreCase = true) -> "webp"
                else -> "jpg"
            }

            val wallpaperDir = File(context.filesDir, "wallpapers").apply { mkdirs() }
            val destFile = File(wallpaperDir, "bg_${screen.id}_${System.currentTimeMillis()}.$ext")

            // Read the stream strictly ONCE into destination file
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: 0L

            if (copied <= 0L || !destFile.exists() || destFile.length() == 0L) {
                destFile.delete()
                return false
            }

            // Validate image dimensions from the locally saved file
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destFile.absolutePath, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) {
                destFile.delete()
                return false
            }

            HemuBackgroundState.setScreenImage(screen, destFile.absolutePath)
            true
        }.getOrDefault(false)
    }
}
