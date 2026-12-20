package com.music.wavr.desktop.player

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.canvas.AppleMusicCanvas
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CommunityCanvas
import com.music.bitchord.data.canvas.TidalCanvas
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The desktop edition of the Android app's CanvasRepository: finds the
 * looping video that belongs behind a track's or a release's cover art
 * (Apple's motion artwork, Tidal's square clips, the community index).
 *
 * Same chain, same rules as Android — ask each source in turn, re-check every
 * answer against what was asked for ([CanvasArtwork.matches]), treat any
 * failure as simply no canvas, and cache misses as well as hits. Two deliberate
 * differences:
 *  - No Spotify source: it needs the listener's own session cookie and an
 *    offscreen WebView, which the desktop app does not have.
 *  - No AppSettings dependency: the desktop toggles live in the caller
 *    (DesktopPlayerHost), so this object stays a pure lookup.
 *
 * The providers themselves now live in shared/jvmSharedMain and are the same
 * files Android runs.
 */
object DesktopCanvasRepository {

    private const val TAG = "DesktopCanvasRepo"
    private const val CACHE_SIZE = 64

    /** A settled answer for one track or release; see Android's Entry. */
    private class Entry(val artwork: CanvasArtwork?, val withAlbum: Boolean)

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > CACHE_SIZE
    }

    // Skipping through a queue fires a lookup per track; serialise them, as on
    // Android, so three providers' worth of requests never hit the wire at once.
    private val lock = Mutex()

    /** The canvas for [song], or null when there isn't one. Never throws. */
    suspend fun canvasFor(song: Song): CanvasArtwork? {
        if (song.videoId.isBlank() && (song.localUri != null || song.localPath != null)) return null

        val title = song.title.cleaned()
        val artist = song.artist.cleaned()
        if (title.isBlank() || artist.isBlank()) return null

        val album = song.albumName
        return resolve("song|${song.videoId}", album != null) {
            firstHit(
                { AppleMusicCanvas.search(title, artist, album) },
                { TidalCanvas.search(title, artist, album) },
                { CommunityCanvas.search(title, artist, album) },
            ) { it.matches(title, artist, album) }
        }
    }

    /** A canvas already worked out for [song], without going near the network. */
    fun cached(song: Song): CanvasArtwork? =
        synchronized(cache) { cache["song|${song.videoId}"]?.artwork }

    /** The canvas for a release, for the album page's header artwork. */
    suspend fun canvasForAlbum(album: String, artist: String): CanvasArtwork? {
        val name = album.cleaned()
        val credit = artist.cleaned()
        if (name.isBlank() || credit.isBlank()) return null
        return resolve("album|$name|$credit", withAlbum = true) {
            firstHit(
                { AppleMusicCanvas.searchAlbum(name, credit) },
                { TidalCanvas.searchAlbum(name, credit) },
                { CommunityCanvas.searchAlbum(name, credit) },
            ) { it.matches(name, credit, name) }
        }
    }

    private suspend fun resolve(
        key: String,
        withAlbum: Boolean,
        lookUp: suspend () -> CanvasArtwork?,
    ): CanvasArtwork? = lock.withLock {
        synchronized(cache) {
            cache[key]?.let { if (it.reusable(withAlbum)) return@withLock it.artwork }
        }
        val found = withContext(Dispatchers.IO) { lookUp() }
        synchronized(cache) { cache[key] = Entry(found, withAlbum) }
        found
    }

    /**
     * A hit is a hit; a miss stands unless it was reached blind (no album) and
     * there is now an album name to try — the one case worth a second round.
     */
    private fun Entry.reusable(withAlbum: Boolean): Boolean =
        artwork != null || this.withAlbum || !withAlbum

    /** The first source whose answer survives [accept]; failures are misses. */
    private suspend fun firstHit(
        vararg sources: suspend () -> CanvasArtwork?,
        accept: (CanvasArtwork) -> Boolean,
    ): CanvasArtwork? {
        for (source in sources) {
            val found = runCatching { source() }
                .onFailure { Log.d(TAG, "source failed: ${it.message}") }
                .getOrNull()
                ?: continue
            if (!accept(found)) {
                Log.d(TAG, "rejected '${found.title}' by '${found.artist}'")
                continue
            }
            return found
        }
        return null
    }

    /** Strip YouTube Music packaging ("| Official Video", "(Lyrical)", ...) — same as Android. */
    private fun String.cleaned(): String = replace(NOISE, " ")
        .substringBefore(" | ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifBlank { this }

    private val NOISE = Regex(
        """\((?:from|official|lyrical|video|audio)[^)]*\)|\[[^]]*]|""" +
            """\b(?:official (?:video|audio|music video)|lyrical|full song|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
}
