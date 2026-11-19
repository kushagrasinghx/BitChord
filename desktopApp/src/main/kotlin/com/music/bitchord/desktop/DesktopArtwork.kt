package com.music.bitchord.desktop

import com.music.bitchord.data.Http
import com.music.bitchord.data.model.HEADER_ART_PX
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
import okhttp3.Request
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Decoded artwork with multi-tier LRU memory and persistent disk caching.
 *
 * Prevents redundant network downloads, avoids app startup buffering by loading
 * previously seen album covers from local disk in <1ms, and multiplexes HTTP/2
 * requests via OkHttp with in-flight deduplication across multiple composable cards.
 */
internal object DesktopArtworkCache {

    internal val budgetBytes: Long =
        (Runtime.getRuntime().maxMemory() / 6).coerceIn(32L * 1024 * 1024, 128L * 1024 * 1024)

    /** In-memory LRU cache: 4 bytes per pixel. */
    private val memoryCache = DesktopByteBudgetLru<ImageBitmap>(budgetBytes) {
        it.width.toLong() * it.height.toLong() * 4L
    }

    /** On-disk persistent thumbnail directory (%LOCALAPPDATA%\Hemu\artwork on Windows). */
    private val diskDir: Path by lazy {
        val localApp = System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)
        val base = localApp ?: System.getenv("XDG_CACHE_HOME")?.takeIf(String::isNotBlank)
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

        // 1. Memory Cache Hit (<0.01ms)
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
                // Check Disk Cache Hit (<1ms)
                val diskPath = diskDir.resolve("${hashUrl(url)}.img")
                if (Files.exists(diskPath) && Files.size(diskPath) > 0L) {
                    val decoded = runCatching {
                        val bytes = Files.readAllBytes(diskPath)
                        bytes.decodeToImageBitmap()
                    }.getOrNull()
                    if (decoded != null) return@withContext decoded
                }

                // High-performance multiplexed HTTP/2 fetch via shared OkHttp client
                runCatching {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Hemu/1.8")
                        .build()

                    val response = Http.client.newCall(request).execute()
                    if (!response.isSuccessful) return@runCatching null

                    val bytes = response.body?.bytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        // Persist to local disk cache
                        runCatching { Files.write(diskPath, bytes) }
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
    val sized = url.artworkAt(px ?: HEADER_ART_PX)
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
