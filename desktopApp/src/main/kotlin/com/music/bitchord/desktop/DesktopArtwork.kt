package com.music.bitchord.desktop

import com.music.bitchord.data.model.artworkAt

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Decoded artwork with multi-tier LRU memory and persistent disk caching.
 *
 * Prevents redundant network downloads, avoids app startup buffering by loading
 * previously seen album covers from local disk in <1ms, and deduplicates in-flight
 * requests across multiple composable cards.
 */
internal object DesktopArtworkCache {

    internal val budgetBytes: Long =
        (Runtime.getRuntime().maxMemory() / 6).coerceIn(32L * 1024 * 1024, 128L * 1024 * 1024)

    /** In-memory LRU cache: 4 bytes per pixel. */
    private val memoryCache = DesktopByteBudgetLru<ImageBitmap>(budgetBytes) {
        it.width.toLong() * it.height.toLong() * 4L
    }

    /** On-disk persistent thumbnail directory. */
    private val diskDir: Path by lazy {
        val base = System.getenv("XDG_CACHE_HOME")?.takeIf(String::isNotBlank)
            ?: "${System.getProperty("user.home")}/.cache"
        Path.of(base, "Hemu", "artwork").also { runCatching { Files.createDirectories(it) } }
    }

    /** Deduplicates simultaneous in-flight requests for the same URL. */
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()

    private fun hashUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(url.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun clear() {
        memoryCache.clear()
        runCatching {
            if (Files.exists(diskDir)) {
                Files.list(diskDir).use { stream ->
                    stream.forEach { runCatching { Files.deleteIfExists(it) } }
                }
            }
        }
    }

    suspend fun load(url: String?): ImageBitmap? {
        if (url.isNullOrBlank()) return null

        // 1. Memory Cache Hit
        memoryCache.get(url)?.let { return it }

        // 2. Deduplicate in-flight fetch
        val existing = inFlight[url]
        if (existing != null) {
            return existing.await()
        }

        val deferred = CompletableDeferred<ImageBitmap?>()
        val prior = inFlight.putIfAbsent(url, deferred)
        if (prior != null) {
            return prior.await()
        }

        return try {
            val bitmap = withContext(Dispatchers.IO) {
                // Check Disk Cache Hit
                val diskPath = diskDir.resolve("${hashUrl(url)}.img")
                if (Files.exists(diskPath) && Files.size(diskPath) > 0) {
                    val decoded = runCatching {
                        val bytes = Files.readAllBytes(diskPath)
                        bytes.decodeToImageBitmap()
                    }.getOrNull()
                    if (decoded != null) return@withContext decoded
                }

                // Network Fetch with sane timeout so audio playback is never blocked
                runCatching {
                    val connection = URI(url).toURL().openConnection().apply {
                        connectTimeout = 6_000
                        readTimeout = 6_000
                        setRequestProperty("User-Agent", "Mozilla/5.0 Hemu/1.8")
                    }
                    val bytes = connection.getInputStream().use { it.readBytes() }
                    if (bytes.isNotEmpty()) {
                        // Persist to disk atomically
                        val tempPath = diskDir.resolve("${hashUrl(url)}.tmp")
                        Files.write(tempPath, bytes)
                        Files.move(tempPath, diskPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                        bytes.decodeToImageBitmap()
                    } else {
                        null
                    }
                }.getOrNull()
            }

            bitmap?.let { memoryCache.put(url, it) }
            deferred.complete(bitmap)
            bitmap
        } catch (e: Throwable) {
            deferred.complete(null)
            null
        } finally {
            inFlight.remove(url)
        }
    }
}

/** Artwork, fetched at the size the surface drawing it actually needs. */
@Composable
fun DesktopArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
    px: Int? = null,
) {
    val sized = if (px != null) url.artworkAt(px) else url
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = sized) {
        value = withContext(Dispatchers.IO) {
            DesktopArtworkCache.load(sized)
        }
    }
    if (bitmap == null) {
        Box(modifier.background(Color(0xFF2B2B35)))
    } else {
        Image(
            painter = BitmapPainter(bitmap!!),
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
    }
}
