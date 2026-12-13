package com.music.bitchord.ui.player

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import com.music.bitchord.playback.PlaybackPosition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImagePainter
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.data.model.PLAYER_ART_MEMORY_CACHE_KEY_EXTRA
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Animated-clip state for the player's menu row, keyed to the playing song. */
object CanvasMenuStatus {
    data class State(val videoId: String = "", val hasClip: Boolean = false, val searching: Boolean = false)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state
    fun publish(videoId: String, hasClip: Boolean, searching: Boolean) {
        // Found is sticky per song: three publishers race (session lookup,
        // hasClip effect, AutoMix-promoted clip), and the last one used to
        // flip the menu to "No animated clip found" over a clip that had
        // just played. A downgrade for the same song is ignored; a new
        // song (different videoId) publishes normally.
        val current = _state.value
        if (current.videoId == videoId && current.hasClip && !hasClip) return
        _state.value = State(videoId, hasClip, searching)
        // Keep the legacy flows below in step: tools/wavr_ui56.py used to
        // inject them at CI time, and surfaces still read them.
        WavrCanvasStatus.clipSongId.value = videoId
        WavrCanvasStatus.hasClip.value = hasClip
        WavrCanvasStatus.searching.value = searching
    }
}

/**
 * wavr: whether the track on the player has an animated clip right now, for
 * the player's menu. Defined in tree (was injected by tools/wavr_ui56.py in
 * CI; that patch now sees this and skips, so there is exactly one copy).
 */

object WavrCanvasStatus {
    val hasClip = MutableStateFlow(false)
    val searching = MutableStateFlow(false)
    val clipSongId = MutableStateFlow<String?>(null)
}

/**
 * The looping clip some releases publish alongside their cover, for [song], or
 * null — a miss is the normal answer.
 */
/** Krishna's order as a rank: Apple over Spotify over floor (other/video loop). */
private fun canvasRank(artwork: CanvasArtwork?): Int = when (artwork?.source) {
    CanvasSource.APPLE -> 3
    CanvasSource.SPOTIFY -> 2
    null -> 0
    else -> 1
}

/**
 * Adopts [candidate] over [current] only upwards. Art that is showing
 * must stay: a cache miss (null) or a lower-ranked clip landing later
 * used to replace/downgrade the cover mid-song ("art load hua toh
 * pera nhi"). Same title/artist only; a higher rank always wins, so
 * Spotify still replaces the floor and Apple replaces Spotify.
 */
private fun adoptCanvas(
    current: CanvasArtwork?,
    candidate: CanvasArtwork?,
    song: Song,
    disableSpotifyCanvas: Boolean,
): CanvasArtwork? {
    val usable = candidate?.takeIf {
        (!disableSpotifyCanvas || it.source != CanvasSource.SPOTIFY) &&
            it.matches(song.title, song.artist, song.albumName)
    }
    if (usable == null) return current
    val held = current?.takeIf { it.matches(song.title, song.artist, song.albumName) }
    return if (held == null || canvasRank(usable) > canvasRank(held)) usable else held
}

@Composable
internal fun rememberCanvasArtwork(song: Song, displayAllowed: Boolean = true): CanvasArtwork? {
    val canvasEnabled by PlayerSettings.animatedCanvas.collectAsStateWithLifecycle()
    val canvasOverCellular by PlayerSettings.canvasOverCellular.collectAsStateWithLifecycle()
    val disableSpotifyCanvas by PlayerSettings.disableSpotifyCanvas.collectAsStateWithLifecycle()
    val prioritizeSpotifyCanvas by PlayerSettings.prioritizeSpotifyCanvas.collectAsStateWithLifecycle()
    val meteredConnection by PlayerSettings.meteredConnection.collectAsStateWithLifecycle()
    // Existence and display are different questions, and the menu asks the
    // first: "is there an animated clip for this song?" The animated-art
    // switch only answers the second — it hides the clip behind the still
    // sleeve. It must not erase a clip that was found, nor stop the lookup
    // that decides whether one exists; conflating the two made the menu say
    // "No animated clip found for this song" (row disabled) the moment the
    // listener switched to album art over a clip that was playing, leaving
    // no way back. So the lookup below is gated only by the narrower "not
    // over cellular" case — see [PlayerSettings.canvasOverCellular] for why
    // a clip's own loop makes that worth guarding separately from a still
    // image — and [canvasAllowedNow] gates only what is shown.
    // The lookup is a few KB of metadata; only streaming the loop costs
    // real data. Gating the search on metered made every song on cellular
    // report "Looking for an animated clip..." forever, then no clip.
    val searchAllowedNow = true
    val canvasAllowedNow = canvasEnabled // wavr: animated art shows on mobile data too; only its own switch gates it
    // Keyed on the song's identity rather than its videoId: a version switch
    // swaps the videoId for another cut of the *same* song, and a canvas is
    // searched for by title and artist — resetting here threw the clip out
    // mid-loop, blanked the player down to the still sleeve and restarted it,
    // which is the flicker. A different song keys differently and starts
    // clean; the same-titled-impostor case is guarded where the clip is
    // adopted, by [CanvasArtwork.matches].
    // Primary artist only: the credit flips across a version switch
    // ("Karan Aujla" <-> "Karan Aujla, Ikky") and keying on the whole
    // credit reset a known clip to null mid-song.
    val canvasArtist = song.artist.substringBefore(',').substringBefore('&').trim()
    var canvas by remember(song.title, canvasArtist) { mutableStateOf<CanvasArtwork?>(null) }
    // Whether a lookup for this song has actually completed under the
    // current source settings. "No animated clip found" may only be
    // published once this is true and nothing was found; before that the
    // honest status is still searching (or waiting for an unmetered
    // connection), never a miss that was never looked for.
    var searched by remember(song.title, canvasArtist, prioritizeSpotifyCanvas, disableSpotifyCanvas) {
        mutableStateOf(false)
    }
    // Keyed on [searchAllowedNow], not [canvasAllowedNow]: toggling the
    // animated-art switch neither re-runs nor cancels the lookup, and the
    // found clip stays in [canvas] so switching back shows it in the same
    // frame instead of searching again.
    // canvasEnabled is a key too: toggling "Show animated clip" back on
    // must re-run the lookup, or a miss settled while it was off (the
    // video-loop fallback is gated on the switch) answers forever.
    LaunchedEffect(song.videoId, song.albumName, searchAllowedNow, prioritizeSpotifyCanvas, disableSpotifyCanvas, canvasEnabled) {
        // Laya has no isVideo gate here, and neither do we now: a row the
        // parser merely guessed was a video (16:9 thumbnail, no
        // musicVideoType) used to publish "No animated clip found"
        // without ever looking — Starboy, Convert available, clip
        // "not found". Display in video mode is suppressed where the
        // cover is drawn; existence lookup always runs.
        if (!searchAllowedNow) {
            // Metered and not allowed over cellular: no network lookup, but
            // also no amnesia. Keep whatever was already found (in state or
            // in the settled cache, neither of which costs data) and report
            // exactly that; an unsearched song reports searching, so the
            // menu waits instead of claiming there is no clip.
            canvas = adoptCanvas(
                canvas, PlayerPlatform.host.cachedCanvas(song), song, disableSpotifyCanvas,
            )
            CanvasMenuStatus.publish(song.videoId, hasClip = canvas != null, searching = !searched)
            return@LaunchedEffect
        }
        // Anything already settled for this track paints immediately: a
        // reopened player, or a track coming round again in the queue.
        //
        // Across a version switch the clip found for the last cut is carried
        // over rather than dropped — same title and artist, so the same
        // search, so the same clip — and only while it still *answers* to
        // what is playing: [CanvasArtwork.matches] is what stops a preserved
        // clip from being a different song's that happens to share a title.
        canvas = adoptCanvas(
            canvas, PlayerPlatform.host.cachedCanvas(song), song, disableSpotifyCanvas,
        )

        // The album name is looked up separately and lands a moment after the
        // player opens, and it is the field that makes the catalogue searches
        // match. Give it that moment: if it arrives, this effect restarts and
        // all that was spent waiting is the wait. If it never does — a track
        // with no album, or a lookup that failed — the search still goes out,
        // just a beat later, which is imperceptible for decoration.
        // Keep what an earlier pass found if this one comes back empty, rather
        // than pulling a playing clip out from under itself.
        CanvasMenuStatus.publish(song.videoId, canvas != null, searching = true)
        // Laya's album settle: give the album name its moment to land
        // before searching without it (it restarts this effect on arrival).
        if (canvas == null && song.albumName == null) delay(ALBUM_SETTLE_MS)
        canvas = adoptCanvas(
            canvas, PlayerPlatform.host.canvasFor(song), song, disableSpotifyCanvas,
        )
        // Existence publishes the moment it is known, video mode or not:
        // the upgrade pass below delays the final publish by 6s+, and a
        // version flip cancelling this effect lost it entirely, so the
        // menu denied a clip that had already been found.
        if (canvas != null) {
            CanvasMenuStatus.publish(song.videoId, hasClip = true, searching = canvasRank(canvas) < 3)
        }
        // A first miss is often just early: the video twin is still
        // warming (Convert proves it seconds later) or extraction was
        // refused once. Settling on it published "No animated clip
        // found" for songs whose loop was seconds away — Krishna's
        // "sabka not available". Retry a few times, menu honestly
        // searching meanwhile, before a miss is final.
        var retries = 0
        while (canvas == null && retries < 3) {
            retries++
            delay(1_500L * retries)
            canvas = adoptCanvas(
                canvas, PlayerPlatform.host.canvasFor(song), song, disableSpotifyCanvas,
            )
            if (canvas != null) {
                com.music.bitchord.data.TrackLog.d(
                    "Canvas",
                    "live album art found on retry $retries for '${song.title}' from ${canvas?.source}",
                    song.videoId,
                )
            }
        }
        // Upgrade: whatever is showing must yield to a higher rank when
        // it lands — Spotify over the floor, Apple over Spotify. The
        // rank guard means this pass can never downgrade the cover.
        if (canvas != null && canvasRank(canvas) < 3) {
            delay(6_000L)
            canvas = adoptCanvas(
                canvas, PlayerPlatform.host.canvasFor(song), song, disableSpotifyCanvas,
            )
        }
        if (canvas == null) {
            // One late retry: a transient (token/cipher refresh, client
            // exclusion) outliving the ~9s window left a static cover
            // for the whole song.
            delay(20_000L)
            canvas = adoptCanvas(
                canvas, PlayerPlatform.host.canvasFor(song), song, disableSpotifyCanvas,
            )
            if (canvas != null) {
                com.music.bitchord.data.TrackLog.d(
                    "Canvas",
                    "live album art found on late retry for '${song.title}' from ${canvas?.source}",
                    song.videoId,
                )
            }
        }
        if (canvas == null) {
            com.music.bitchord.data.TrackLog.w(
                "Canvas",
                "canvas final miss for '${song.title}' after $retries retries",
                song.videoId,
            )
        }
        searched = true
        CanvasMenuStatus.publish(song.videoId, canvas != null, searching = false)
    }

    // The clip known to exist for this song, whether or not it is being
    // shown: this, not [shown], is what the menu status describes.
    val knownClip = canvas?.takeIf {
        (!disableSpotifyCanvas || it.source != CanvasSource.SPOTIFY) &&
            it.matches(song.title, song.artist, song.albumName)
    }
    // Synchronous owner guard: on next/prev the previous clip must leave the
    // screen in the same frame, not when the effect above gets round to it.
    // The animated-art switch acts here and only here: off means the still
    // sleeve draws, while [knownClip] and its menu status stay found.
    // Video mode: lookup/existence continue, display does not — the
    // clip must not replace the music video's own picture.
    val shown = knownClip?.takeIf { canvasAllowedNow && displayAllowed }
    // Only ever raise the flag here, keyed to this song: the clip can also
    // arrive through the AutoMix pair (promoted incoming clip) while this
    // session lookup came back empty, and clearing the flag from here made
    // the menu say "No animated clip found" over a clip that was playing —
    // or, with the switch off, over a clip that exists but is hidden. A
    // new song clears it below.
    val hasClipNow = knownClip != null
    LaunchedEffect(hasClipNow, song.videoId, displayAllowed) {
        if (hasClipNow) {
            if (displayAllowed) {
                // Which source supplied the live art, in Copy log: Apple,
                // Spotify, or the official-video loop.
                com.music.bitchord.data.TrackLog.d(
                    "Canvas",
                    "live album art showing for '${song.title}' from ${knownClip?.source}",
                    song.videoId,
                )
            }
            // Existence is not display: in video mode the clip is gated
            // off the cover, but the menu row must still say it exists.
            CanvasMenuStatus.publish(song.videoId, hasClip = true, searching = false)
        } else if (WavrCanvasStatus.clipSongId.value != song.videoId) {
            WavrCanvasStatus.hasClip.value = false
        }
    }
    return shown
}

/**
 * The full-size cover request, shared by the player and the AutoMix prepared cover so
 * a prepared decode is the entry the player then reads. Coil leaves size out of the
 * memory-cache key, and the blur and palette reads load the same URL at thumbnail
 * sizes; under a URL-only key their small decode could replace the full one, and the
 * next track's hold-over placeholder came up pixelated. The extra keeps the full-size
 * decode in its own slot; same-size widget requests use the same extra.
 */
internal fun playerCoverRequest(context: PlatformContext, artworkUrl: String?): ImageRequest.Builder =
    ImageRequest.Builder(context).data(artworkUrl).size(ART_PX)
        .memoryCacheKeyExtra(PLAYER_ART_MEMORY_CACHE_KEY_EXTRA, ART_PX.toString())

/**
 * The player's cover: the one request every surface draws it from, whether it
 * has loaded, and the bounded retries after a failure.
 *
 * Everything here is keyed on the owning song, then the cover's [url] — see [rememberPlayerArtwork].
 */
@Stable
internal class PlayerArtwork(
    val url: String?,
    private val context: PlatformContext,
    /** The last track's cover, drawn in this one's place until it loads — see [lastCover]. */
    private var holdOver: MemoryCache.Key? = null,
) {
    /**
     * Whether the cover is on screen. Keyed on the artwork rather than on the
     * track, because that is what it actually describes and because only Coil
     * can set it back to true.
     */
    var loaded by mutableStateOf(false)
        private set

    /**
     * Which go at this cover we are on, and the reason there is more than one.
     *
     * Coil does not retry: a request that fails is over, and the state it leaves
     * behind is the state this screen keeps until the model changes — which,
     * keyed on the cover, means until the next track. One dropped connection at
     * the wrong moment and the player showed its placeholder tile for a song it
     * would have drawn perfectly a second later, with the widget and the
     * notification both showing the cover from cache the whole time.
     *
     * Bounded and spaced, because the usual reason a cover fails is that there
     * is no network at all, and a retry per recomposition — which is what an
     * unremembered request effectively gave — is a spin, not a recovery.
     */
    var attempt by mutableIntStateOf(0)
        private set

    /** Latched on an error, and only upwards — cleared by the retry itself. */
    internal var failed by mutableStateOf(false)

    /** This cover's memory-cache entry, once it has been drawn. */
    private var shown: MemoryCache.Key? = null
    private var decodedCover: DecodedAutoMixCover? = null
    private var decodedDuringMix: Long? = null

    fun decodedCoverBefore(generation: Long): DecodedAutoMixCover? =
        decodedCover?.takeIf { decodedDuringMix != generation }

    fun noteDisplayedCover(cover: DecodedAutoMixCover) {
        shown = cover.cacheKey
    }

    val lastCover: MemoryCache.Key? get() = shown ?: holdOver

    /**
     * The one request for this cover, built once.
     *
     * Built once rather than inline at the sleeve, because Coil compares models
     * to decide whether to start a new load, and two separately built requests
     * are never equal — `ImageRequest` has no `equals`, and neither does the
     * size resolver `.size()` hands it. Inline, *every recomposition* was a new
     * load. The player recomposes at least twice a second off the position
     * tick, and each pass pushed the painter back through Loading before it
     * settled on Success again, which is exactly the [loaded] this screen hangs
     * the full-bleed banner, the sleeve's shadow and its placeholder icon on.
     *
     * Remembered on the cover and the attempt, so it changes when the picture
     * changes and when a retry is deliberately asked for, and at no other time.
     */
    val request: ImageRequest by derivedStateOf {
        val attempt = attempt
        playerCoverRequest(context, fallbackArtUrl(url, attempt))
            .placeholderMemoryCacheKey(holdOver)
            // What makes a retry a new request as far as Coil's model comparison
            // is concerned. Only from the second go onwards, so the ordinary
            // request keeps the memory-cache identity of the AutoMix prepared cover
            // and of a same-size widget request. The disk key is unaffected either way.
            .apply { if (attempt > 0) memoryCacheKeyExtra("attempt", attempt.toString()) }
            .build()
    }

    /** Fed from each painter drawing [request]. */
    fun onState(state: AsyncImagePainter.State) {
        loaded = state is AsyncImagePainter.State.Success
        // Only the failure is latched, and only upwards: the retry that clears
        // it is [failed]'s own effect, and clearing it from a Loading state here
        // would cancel that effect's wait every time the painter passed back
        // through Loading.
        if (state is AsyncImagePainter.State.Success) {
            failed = false
            shown = state.result.memoryCacheKey
            decodedCover = state.result.decodedAutoMixCover()
            decodedDuringMix = PlayerPlatform.host.autoMixVisualState?.value?.takeIf { it.mixActive }?.generation
        }
        if (state is AsyncImagePainter.State.Error) {
            failed = true
            // The previous track's cover must not sit indefinitely over a
            // cover that failed: drop the hold-over so the retry/placeholder
            // is this song's, not the last one's.
            holdOver = null
        }
    }

    internal fun retry() {
        failed = false
        attempt++
    }
}

private fun fallbackArtUrl(url: String?, attempt: Int): String? {
    if (url == null || attempt == 0) return url
    var u: String = url
    repeat(attempt) {
        u = youTubeThumbnailFallback(u)
            ?: u.replace("=s$ART_PX", "=s544").replace("w$ART_PX-h$ART_PX", "w544-h544")
    }
    return u
}

@Composable
internal fun PrefetchNextCanvas(queue: List<Song>, queueIndex: Int) {
    val enabled by PlayerSettings.animatedCanvas.collectAsStateWithLifecycle()
    val overCellular by PlayerSettings.canvasOverCellular.collectAsStateWithLifecycle()
    val metered by PlayerSettings.meteredConnection.collectAsStateWithLifecycle()
    val next = queue.getOrNull(queueIndex + 1)
    LaunchedEffect(next?.videoId, enabled, metered, overCellular) {
        if (!enabled) return@LaunchedEffect // wavr: prefetch on mobile data too, like the display gate
        // Laya does not prefetch at all; next+prev in parallel contended
        // for the Apple token scrape / Spotify harvest and could time
        // the current track out behind them. Next only, after a beat
        // that lets the current lookup settle first.
        delay(4_000)
        next?.let { song ->
            if (PlayerPlatform.host.cachedCanvas(song) == null)
                runCatching { PlayerPlatform.host.canvasFor(song) }
        }
    }
}

/**
 * Warms Coil's memory cache with the NEXT queue track's cover, at the exact
 * request identity the sleeve will ask for, while the current track plays.
 * Without this the incoming cover only started loading on the change frame
 * (the AutoMix prefetch is gated by the automix-artwork setting and only
 * arms with a smart plan), so the sleeve sat on its empty tile / stale art
 * for the ~2s the fetch took. Prefetching is not showing: no previous cover
 * is ever drawn for the new song, the new one is simply already there.
 */
@Composable
internal fun PrefetchNextArtwork(queue: List<Song>, queueIndex: Int) {
    val context = LocalPlatformContext.current
    // Next two tracks, not just the next one: a skip (or a short track) used
    // to land on a cover nobody had warmed, and the sleeve sat stale/empty
    // while it fetched. Prefetching is still not showing — each song's art
    // state is keyed by its own identity, so a warmed cover can only ever
    // appear on its own track, in the same frame the track changes.
    val upcoming = listOf(queue.getOrNull(queueIndex + 1), queue.getOrNull(queueIndex + 2), queue.getOrNull(queueIndex - 1))
    val upcomingUrls = upcoming.map { it?.thumbnailUrl?.artworkAt(ART_PX) }
    LaunchedEffect(
        upcoming[0]?.videoId, upcoming[0]?.queueEntryId, upcomingUrls[0],
        upcoming[1]?.videoId, upcoming[1]?.queueEntryId, upcomingUrls[1],
        upcoming[2]?.videoId, upcoming[2]?.queueEntryId, upcomingUrls[2],
    ) {
        upcomingUrls.forEach { url ->
            if (url == null) return@forEach
            runCatching {
                SingletonImageLoader.get(context).enqueue(
                    playerCoverRequest(context, url).build(),
                )
            }
        }
    }
}

@Composable
internal fun rememberPlayerArtwork(remoteArt: String?, songKey: String = ""): PlayerArtwork {
    val context = LocalPlatformContext.current
    val artUrl = remoteArt?.artworkAt(ART_PX)
    val last = remember { arrayOfNulls<PlayerArtwork>(1) }
    // Keyed by song identity as well as URL: URL-only keying carried the
    // previous track's artwork state (and its hold-over placeholder) into
    // a song whose cover had not loaded, so the wrong art sat on screen.
    val art = remember(songKey, artUrl) {
        PlayerArtwork(artUrl, context, last[0]?.lastCover).also { last[0] = it }
    }
    LaunchedEffect(artUrl, art.failed) {
        // A track with no artwork at all fails immediately and would fail
        // identically three more times: there is no request to make, so there is
        // nothing a second go could do differently.
        if (artUrl == null || !art.failed || art.attempt >= ART_RETRIES) return@LaunchedEffect
        delay(ART_RETRY_DELAY_MS)
        art.retry()
    }
    return art
}

/**
 * The seek bar's own state: a drag in progress, and where the handle was
 * dropped until the player's position catches up with it.
 */
@Stable
internal class PlayerScrub {
    var scrubbing by mutableStateOf(false)
        private set
    var value by mutableFloatStateOf(0f)
        private set

    /**
     * After releasing the scrubber the player needs to buffer before it
     * reports the new position. Kept showing where the user dropped it so the
     * handle doesn't snap back and then jump forward once loading finishes.
     */
    internal var pendingSeek by mutableStateOf<Float?>(null)

    /** Where the handle is drawn. */
    fun shown(positionMs: Long, durationMs: Long): Float {
        val fraction = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
        return when {
            scrubbing -> value
            pendingSeek != null -> pendingSeek!!
            else -> fraction.coerceIn(0f, 1f)
        }
    }

    fun drag(to: Float) {
        scrubbing = true
        value = to
    }

    fun release(seekTo: (Float) -> Unit) {
        pendingSeek = value
        seekTo(value)
        scrubbing = false
    }
}

@Composable
internal fun rememberPlayerScrub(trackId: String, position: PlaybackPosition, durationMs: Long): PlayerScrub {
    val scrub = remember { PlayerScrub() }
    var pendingSeek by scrub::pendingSeek

    // Released as soon as the player's own position agrees with where the handle
    // was dropped — and unconditionally a few seconds later whether it agrees or
    // not.
    //
    // The agreement test alone is not enough, because it is the only thing that
    // ever cleared the override: if the position never passes close to the
    // target — a clamped or rejected seek, a rendition swapped underneath, a
    // progress sample that steps straight over the window — nothing releases it
    // and the handle sits frozen at the drop point for the rest of the track.
    // Audio and lyrics follow the real position perfectly throughout, so the
    // failure looks like a stuck seek bar on a track that is playing fine.
    //
    // Tolerance is absolute rather than a share of the duration: two percent is
    // a quarter-second on a jingle and twelve seconds on a long mix, and it is
    // the wall-clock gap that decides whether the handle appears to jump.
    //
    // Watched from inside the effect rather than keyed on the position, so the
    // screen that owns this does not have to read the playhead to drive it.
    LaunchedEffect(durationMs, pendingSeek) {
        val target = pendingSeek ?: return@LaunchedEffect
        if (durationMs <= 0) return@LaunchedEffect
        snapshotFlow { position.positionMs }.first { positionMs ->
            abs(positionMs - (target * durationMs).toLong()) < SEEK_SETTLE_TOLERANCE_MS
        }
        pendingSeek = null
    }
    LaunchedEffect(pendingSeek) {
        if (pendingSeek == null) return@LaunchedEffect
        delay(SEEK_SETTLE_TIMEOUT_MS)
        pendingSeek = null
    }
    LaunchedEffect(trackId) { pendingSeek = null }

    return scrub
}

/**
 * The volume bar's state: the system output level, tweened to whatever the
 * system reports, and followed exactly under a finger.
 */
@Stable
internal class PlayerVolume(
    private val system: SystemVolume,
    private val scope: CoroutineScope,
) {
    /**
     * Animatable rather than plain state: a hardware volume step is a jump of
     * 1/15th of the bar, which reads as a stutter unless it's tweened.
     */
    val level = Animatable(system.level.value)
    var dragging by mutableStateOf(false)
        private set

    fun drag(to: Float) {
        dragging = true
        // Follow the finger exactly; only external changes tween.
        scope.launch { level.snapTo(to) }
        system.set(to)
    }

    fun release() {
        dragging = false
    }
}

@Composable
internal fun rememberPlayerVolume(): PlayerVolume {
    val system = PlayerPlatform.host.volume
    val scope = rememberCoroutineScope()
    val volume = remember(system) { PlayerVolume(system, scope) }
    // Hardware volume keys and the system panel change the level behind our
    // back; the host follows them, and so does the bar.
    val systemVolume by system.level.collectAsStateWithLifecycle()

    // Glide to the level the system reports, but never fight the finger — a
    // drag writes the level, which calls straight back through here.
    LaunchedEffect(systemVolume) {
        if (!volume.dragging) {
            volume.level.animateTo(systemVolume, tween(durationMillis = 220, easing = FastOutSlowInEasing))
        }
    }

    return volume
}

