package com.music.bitchord.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

/** Store the identity, not a sanitized (and potentially colliding) browse ID. */
@JvmInline
internal value class CollectionCoverKey private constructor(val digest: String) {
    companion object {
        fun playlist(id: String) = of("playlist:", id.trim().removePrefix("local:playlist:").removePrefix("VL"))
        // MusicLink applies VL to album share links as well as playlist links.
        fun album(id: String) = of("album:", id.trim().let { if (it.startsWith("VLOLAK")) it.drop(2) else it })

        fun albumAlias(catalogId: String, playlistId: String): Pair<CollectionCoverKey, CollectionCoverKey>? =
            if (catalogId.startsWith("MPREb") && playlistId.removePrefix("VL").startsWith("OLAK5uy_")) {
                album(catalogId) to album(playlistId)
            } else null

        fun fromDirectory(name: String): CollectionCoverKey? =
            name.takeIf(SHA256::matches)?.let(::CollectionCoverKey)

        private fun of(namespace: String, id: String): CollectionCoverKey {
            require(id.isNotEmpty())
            return CollectionCoverKey((namespace + id).toByteArray().sha256())
        }
    }
}

internal data class CollectionCover(val file: File, val revision: String, val readable: Boolean = true)

private val SHA256 = Regex("[0-9a-f]{64}")
private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** Call serially. An atomic pointer commits the import; its WebP path is immutable per revision. */
internal class CollectionCoverStorage(private val root: File, private val syncDirectory: (File) -> Unit = {}) {
    fun current(key: CollectionCoverKey): CollectionCover? {
        val directory = File(root, key.digest)
        val pointer = File(directory, POINTER)
        val revision = pointer.takeIf { it.length() == 64L }?.readText()?.takeIf(SHA256::matches) ?: return null
        val file = File(directory, "$revision.webp")
        return CollectionCover(file, revision, file.isFile && file.canRead() && file.length() > 0)
    }

    fun isNewerOrSame(candidate: CollectionCoverKey, existing: CollectionCoverKey): Boolean {
        fun pointer(key: CollectionCoverKey) = File(File(root, key.digest), POINTER).toPath()
        return Files.getLastModifiedTime(pointer(candidate)) >= Files.getLastModifiedTime(pointer(existing))
    }

    fun readAll(): Map<CollectionCoverKey, CollectionCover> = buildMap {
        for (directory in root.listFiles().orEmpty()) {
            if (!directory.isDirectory) continue
            val key = CollectionCoverKey.fromDirectory(directory.name) ?: continue
            val cover = try {
                current(key)
            } catch (_: IOException) {
                continue // Do not prune files if the active revision could not be read.
            }
            if (cover != null) put(key, cover)
            try {
                // A previous process may have died after changing the pointer
                // but before syncing its directory. Retain old bytes until safe.
                syncDirectory(directory)
                prune(directory, cover?.file)
            } catch (_: IOException) {
                // Still return whatever can be read; defer cleanup to a later run.
            }
        }
    }

    fun write(key: CollectionCoverKey, encode: (OutputStream) -> Unit): CollectionCover {
        val directory = File(root, key.digest)
        if (!directory.isDirectory) {
            check(directory.mkdirs())
            syncDirectory(checkNotNull(root.parentFile))
            syncDirectory(root)
        }
        val pending = File(directory, "image.tmp")
        val pointer = File(directory, "current.tmp")
        var unpublished: File? = null
        try {
            pending.writeDurably(encode)
            check(pending.length() > 0)
            val revision = pending.readBytes().sha256()
            val file = File(directory, "$revision.webp")
            // Also repair a damaged file when the same image is selected again.
            val alreadyPresent = file.exists()
            promote(pending, file)
            if (!alreadyPresent) unpublished = file
            syncDirectory(directory)
            pointer.writeDurably { it.write(revision.toByteArray()) }
            promote(pointer, File(directory, POINTER))
            unpublished = null
            syncDirectory(directory)
            prune(directory, file)
            return CollectionCover(file, revision)
        } finally {
            pending.delete()
            pointer.delete()
            unpublished?.delete()
        }
    }

    fun remove(key: CollectionCoverKey) {
        val directory = File(root, key.digest)
        if (!directory.isDirectory) return
        Files.deleteIfExists(File(directory, POINTER).toPath())
        syncDirectory(directory)
        prune(directory, keep = null)
        directory.delete()
    }

    fun readAliases(): Map<CollectionCoverKey, CollectionCoverKey> = buildMap {
        for (file in root.listFiles().orEmpty()) {
            if (file.name.endsWith(".alias.tmp")) {
                file.delete()
                continue
            }
            if (!file.name.endsWith(".alias") || file.length() != 64L) continue
            val catalog = CollectionCoverKey.fromDirectory(file.nameWithoutExtension) ?: continue
            val backing = try {
                CollectionCoverKey.fromDirectory(file.readText())
            } catch (_: IOException) {
                null
            }
            if (backing != null) put(catalog, backing)
        }
    }

    fun writeAlias(catalog: CollectionCoverKey, backing: CollectionCoverKey) {
        check(root.isDirectory || root.mkdirs())
        syncDirectory(checkNotNull(root.parentFile))
        val temporary = File(root, "${catalog.digest}.alias.tmp")
        try {
            temporary.writeDurably { it.write(backing.digest.toByteArray()) }
            promote(temporary, File(root, "${catalog.digest}.alias"))
            syncDirectory(root)
        } finally {
            temporary.delete()
        }
    }

    private fun prune(directory: File, keep: File?) {
        for (file in directory.listFiles().orEmpty()) {
            if (file != keep && (file.name.endsWith(".webp") || file.name.endsWith(".tmp"))) {
                file.delete()
            }
        }
    }

    private fun promote(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun File.writeDurably(write: (OutputStream) -> Unit) {
        FileOutputStream(this).use { stream ->
            write(stream)
            stream.fd.sync()
        }
    }

    private companion object {
        const val POINTER = "current"
    }
}
