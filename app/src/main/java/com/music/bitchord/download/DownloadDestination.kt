package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import java.io.File
import java.util.Locale

/** Storage and export mode captured once for a download, before resolving audio. */
internal class DownloadDestination private constructor(
    val privateRoot: File,
    val spacePath: File,
    val export: Boolean,
    val mediaVolume: String?,
    private val card: File?,
) {
    val packageRoot: File get() = File(privateRoot, "offline-hls")

    fun requireWritable(context: Context) {
        if (card != null && Environment.getExternalStorageState(card) != Environment.MEDIA_MOUNTED) {
            throw unavailable(context)
        }
    }

    companion object {
        private const val SD_FOLDER = "bitchord-offline"

        fun resolve(context: Context): DownloadDestination {
            val useCard = AppSettings.downloadToSdCard.value
            val export = exportsDownloads(useCard)
            val card = if (useCard) writableCard(context) ?: throw unavailable(context) else null
            val root = card?.let { File(it, SD_FOLDER) } ?: context.filesDir
            val volume = if (card != null && export && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val storage = context.getSystemService(StorageManager::class.java)?.getStorageVolume(card)
                val name = storage?.audioVolumeName()
                name?.takeIf { it in MediaStore.getExternalVolumeNames(context) } ?: throw unavailable(context)
            } else null
            @Suppress("DEPRECATION")
            val spacePath = card ?: if (export) Environment.getExternalStorageDirectory() else root
            return DownloadDestination(root, spacePath, export, volume, card)
        }

        fun exportsDownloads(useCard: Boolean = AppSettings.downloadToSdCard.value): Boolean =
            AppSettings.exportDownloads.value && supportsExport(useCard)

        fun supportsExport(useCard: Boolean): Boolean = !useCard || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        fun writableCard(context: Context): File? = mountedCards(context).firstOrNull {
            Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED
        }

        fun writablePackageRoots(context: Context): List<File> =
            listOf(File(context.filesDir, "offline-hls")) + mountedCards(context)
                .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
                .map { File(File(it, SD_FOLDER), "offline-hls") }

        private fun mountedCards(context: Context): List<File> =
            context.getExternalFilesDirs(null).filterNotNull().filter { path ->
                // The volume may disappear between listing its directories and inspecting it.
                runCatching { Environment.isExternalStorageRemovable(path) }.getOrDefault(false)
            }

        @RequiresApi(Build.VERSION_CODES.Q)
        private fun StorageVolume.audioVolumeName(): String? = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> mediaStoreVolumeName
            isPrimary -> MediaStore.VOLUME_EXTERNAL_PRIMARY
            else -> uuid?.lowercase(Locale.ROOT)
        }

        /** Preserve saved entries when the backing volume is temporarily inaccessible. */
        fun isTemporarilyUnavailable(context: Context, uri: Uri, forWrite: Boolean = false): Boolean {
            if (uri.scheme == "file") {
                val file = uri.path?.let(::File) ?: return false
                val root = generateSequence(file.parentFile) { it.parentFile }
                    .firstOrNull { it.name == SD_FOLDER && it.parentFile?.name == "files" }
                    ?: return false
                return when (Environment.getExternalStorageState(root)) {
                    Environment.MEDIA_MOUNTED -> false
                    Environment.MEDIA_MOUNTED_READ_ONLY -> forWrite
                    else -> true
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content" &&
                uri.authority == MediaStore.AUTHORITY
            ) {
                val volume = uri.pathSegments.firstOrNull() ?: return false
                if (volume == MediaStore.VOLUME_EXTERNAL || volume == MediaStore.VOLUME_INTERNAL) return false
                if (volume !in MediaStore.getExternalVolumeNames(context)) return true
                if (forWrite) {
                    val volumes = context.getSystemService(StorageManager::class.java)?.storageVolumes
                    return volumes?.any {
                        it.state == Environment.MEDIA_MOUNTED_READ_ONLY && it.audioVolumeName() == volume
                    } == true
                }
            }
            return false
        }

        private fun unavailable(context: Context) = IllegalStateException(context.getString(R.string.download_sd_card_unavailable))
    }
}
