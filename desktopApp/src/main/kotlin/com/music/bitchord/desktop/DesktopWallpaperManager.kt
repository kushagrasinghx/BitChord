package com.music.bitchord.desktop

import com.music.bitchord.ui.appearance.BackgroundScreen
import com.music.bitchord.ui.appearance.HemuBackgroundState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Native Windows Desktop wallpaper manager and file picker.
 */
object DesktopWallpaperManager {
    private const val KEY_BACKGROUND_CONFIGS = "custom_background_configs"

    fun initialize() {
        val persistence = DesktopPersistence()
        val saved = persistence.string(KEY_BACKGROUND_CONFIGS, "")
        HemuBackgroundState.initialize(saved.ifBlank { null }) { serialized ->
            persistence.saveString(KEY_BACKGROUND_CONFIGS, serialized)
        }
    }

    fun saveResourceAsWallpaper(screen: BackgroundScreen, resourceName: String): Boolean {
        return runCatching {
            val targetDir = File(System.getProperty("user.home"), ".hemu/wallpapers").apply { mkdirs() }
            val destFile = File(targetDir, "bg_${screen.id}_preset_${resourceName}")
            val stream = DesktopWallpaperManager::class.java.getResourceAsStream("/wallpapers/$resourceName")
                ?: return false
            stream.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            HemuBackgroundState.setScreenImage(screen, destFile.absolutePath)
            true
        }.getOrDefault(false)
    }

    fun pickAndSaveWallpaper(screen: BackgroundScreen, onComplete: (Boolean) -> Unit = {}) {
        Thread {
            runCatching {
                var selectedFile: File? = null

                // Try Windows native OS file picker first (fastest, native look, always on top)
                try {
                    val dialog = FileDialog(
                        null as Frame?,
                        "Select Background Image for ${screen.label}",
                        FileDialog.LOAD,
                    ).apply {
                        file = "*.jpg;*.jpeg;*.png;*.webp"
                        setFilenameFilter { _, name ->
                            val lower = name.lowercase()
                            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")
                        }
                        isAlwaysOnTop = true
                    }
                    dialog.isVisible = true
                    val f = dialog.file
                    val d = dialog.directory
                    if (!f.isNullOrBlank() && !d.isNullOrBlank()) {
                        selectedFile = File(d, f)
                    }
                } catch (_: Throwable) {
                    selectedFile = null
                }

                // Fallback to Swing JFileChooser if native FileDialog didn't pick
                if (selectedFile == null) {
                    try {
                        val chooser = JFileChooser().apply {
                            dialogTitle = "Select Background Image for ${screen.label}"
                            fileSelectionMode = JFileChooser.FILES_ONLY
                            fileFilter = FileNameExtensionFilter(
                                "Image files (*.jpg, *.jpeg, *.png, *.webp)",
                                "jpg", "jpeg", "png", "webp",
                            )
                            isAcceptAllFileFilterUsed = true
                        }
                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                            selectedFile = chooser.selectedFile
                        }
                    } catch (_: Throwable) {
                        // ignore
                    }
                }

                if (selectedFile != null && selectedFile.exists() && selectedFile.isFile && selectedFile.length() > 0) {
                    val ext = selectedFile.extension.ifBlank { "jpg" }
                    val targetDir = File(System.getProperty("user.home"), ".hemu/wallpapers").apply { mkdirs() }
                    val destFile = File(targetDir, "bg_${screen.id}_${System.currentTimeMillis()}.$ext")
                    selectedFile.copyTo(destFile, overwrite = true)
                    HemuBackgroundState.setScreenImage(screen, destFile.absolutePath)
                    onComplete(true)
                    return@Thread
                }
                onComplete(false)
            }.onFailure {
                it.printStackTrace()
                onComplete(false)
            }
        }.start()
    }
}
