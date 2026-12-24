package com.music.bitchord.ui.player

import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.model.artworkAt
import coil3.request.ImageRequest
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.music.bitchord.ui.haptics.rememberHaptics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.sharedui.resources.close_lyrics
import com.music.bitchord.sharedui.resources.open_lyrics
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.ic_player_next
import com.music.bitchord.sharedui.resources.ic_player_pause
import com.music.bitchord.sharedui.resources.ic_player_play
import com.music.bitchord.sharedui.resources.ic_player_previous
import com.music.bitchord.sharedui.resources.like
import com.music.bitchord.sharedui.resources.pause
import com.music.bitchord.sharedui.resources.play
import com.music.bitchord.sharedui.resources.remove_from_liked
import com.music.bitchord.sharedui.resources.widget_next
import com.music.bitchord.sharedui.resources.widget_previous
import com.music.bitchord.ui.components.ExplicitBadge
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.haptics.Haptic
import java.util.Locale
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * The lock screen card's contents, drawn with the main player's own parts so
 * the two read as one design: its title and artist marquee in its type, its
 * star, transport glyphs (press motion included) and output glyph, its
 * scrubber, and its blend — secondary ink colour-dodged into whatever is
 * behind, so the cover's colour comes through the glyphs and the times.
 *
 * Laid out as Apple's lock screen card: credits on top, the scrubber with the
 * times either side, then the star, the transport and the output in one row.
 */
@Composable
fun LockScreenNowPlaying(
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    positionMs: () -> Long,
    durationMs: Long,
    liked: Boolean,
    canLike: Boolean,
    hasNext: Boolean,
    onToggleLike: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    /** The lyrics are up over the blurred screen above the card. */
    lyricsOpen: Boolean,
    onToggleLyrics: () -> Unit,
    /** The sideways skip, whose slide the credits follow; see [lockScreenTrackSwipe]. */
    swipe: LockScreenTrackSwipe,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalPlayerChrome provides true) {
        Column(modifier.fillMaxWidth()) {
            SlidingSongInfo(
                song = song,
                transition = swipe.transition,
                modifier = Modifier.fillMaxWidth().additiveChrome(true),
            ) { infoSong -> LockCredits(infoSong) }
            Spacer(Modifier.height(10.dp))
            LockScrubber(positionMs = positionMs, durationMs = durationMs, onSeek = onSeek)
            Spacer(Modifier.height(4.dp))
            LockTransport(
                isPlaying = isPlaying,
                isLoading = isLoading,
                liked = liked,
                canLike = canLike,
                hasNext = hasNext,
                onToggleLike = onToggleLike,
                onPrevious = onPrevious,
                onPlayPause = onPlayPause,
                onNext = onNext,
                lyricsOpen = lyricsOpen,
                onToggleLyrics = onToggleLyrics,
            )
        }
    }
}

/**
 * Title over artist, centred as the lock screen card sets them, crawling when
 * too long as the main player's credits do: a line that fits wraps its text
 * and sits in the middle, one that doesn't fills the width and scrolls.
 */
@Composable
private fun LockCredits(song: Song) {
    var titleOverflowing by remember(song.videoId) { mutableStateOf(false) }
    val artistColor = chromeWhite(0.55f)
    // The blend is on the sliding box round both blocks: a layer per block
    // would add each onto the other mid-slide rather than onto the cover.
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MarqueeText(
            text = song.title,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = LOCK_CREDIT_SIZE),
            color = Color.White,
            leading = if (song.isExplicit == true) {
                { ExplicitBadge(color = artistColor) }
            } else {
                null
            },
            onOverflowChange = { titleOverflowing = it },
        )
        MarqueeText(
            text = song.artist,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.W500, fontSize = LOCK_CREDIT_SIZE),
            color = artistColor,
            startDelayMillis = if (titleOverflowing) MARQUEE_ARTIST_STAGGER_MS else 0L,
        )
    }
}

/** A step under the main player's 20sp: the card is narrower than the player's column. */
private val LOCK_CREDIT_SIZE = 18.sp

/** Elapsed, the bar, and what is left; dragged, it scrubs and seeks on letting go. */
@Composable
private fun LockScrubber(positionMs: () -> Long, durationMs: Long, onSeek: (Long) -> Unit) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(0L)
    val played = scrub?.let { (it * duration).toLong() } ?: positionMs().coerceIn(0L, duration)
    val fraction = scrub ?: if (duration > 0) played.toFloat() / duration else 0f
    val timeStyle = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp)
    val timeColor = brightRowInk()
    val ink = sliderInk()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = lockTime(played),
            style = timeStyle,
            color = timeColor,
            modifier = Modifier.widthIn(min = 36.dp).brightRowChrome(true),
        )
        ThinSlider(
            value = fraction.coerceIn(0f, 1f),
            onValueChange = { scrub = it },
            onValueChangeFinished = {
                scrub?.takeIf { duration > 0 }?.let { onSeek((it * duration).toLong()) }
                scrub = null
            },
            idleHeight = 6.dp,
            activeHeight = 11.dp,
            vibrant = ink != null,
            activeColor = ink?.active ?: Color.White.copy(alpha = 0.92f),
            inactiveColor = ink?.inactive ?: Color.White.copy(alpha = 0.26f),
            markerColor = ink?.marker ?: Color.White.copy(alpha = 0.5f),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text(
            text = "-" + lockTime((duration - played).coerceAtLeast(0L)),
            style = timeStyle.copy(textAlign = TextAlign.End),
            color = timeColor,
            modifier = Modifier.widthIn(min = 40.dp).brightRowChrome(true),
        )
    }
}

private fun lockTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(Locale.ROOT, total / 60, total % 60)
}

/** Star, previous, play/pause, next and output — the main player's glyphs, card-sized. */
@Composable
private fun LockTransport(
    isPlaying: Boolean,
    isLoading: Boolean,
    liked: Boolean,
    canLike: Boolean,
    hasNext: Boolean,
    onToggleLike: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    lyricsOpen: Boolean,
    onToggleLyrics: () -> Unit,
) {
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val previousMotion = rememberPlayerSkipMotion(active = true, reduceMotion = reduceAnimation)
    val nextMotion = rememberPlayerSkipMotion(active = true, reduceMotion = reduceAnimation)
    val playVector = vectorResource(Res.drawable.ic_player_play)
    val pauseVector = vectorResource(Res.drawable.ic_player_pause)
    val playPauseMotion = rememberExpandedPlayPauseMotion(
        isPlaying = isPlaying,
        active = !isLoading && playVector.root.size > 0 && pauseVector.root.size > 0,
        reduceMotion = reduceAnimation,
    )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canLike) {
            // Dodged into the cover as the lyrics glyph is, outlined or filled.
            BottomGlyph(
                icon = if (liked) BitChordIcons.StarFilled else BitChordIcons.Star,
                contentDescription = stringResource(if (liked) Res.string.remove_from_liked else Res.string.like),
                onClick = onToggleLike,
                haptic = if (liked) Haptic.ToggleOff else Haptic.ToggleOn,
                iconSize = 25.dp,
                vibrant = true,
            )
        } else {
            Spacer(Modifier.size(34.dp))
        }
        TransportGlyph(
            icon = Res.drawable.ic_player_previous,
            contentDescription = stringResource(Res.string.widget_previous),
            size = LOCK_SKIP_SIZE,
            touchSize = LOCK_TOUCH_SIZE,
            heightScale = PLAYER_SKIP_HEIGHT_SCALE,
            onClick = onPrevious,
            haptic = Haptic.SkipPrevious,
            skipMotion = previousMotion,
            skipPrevious = true,
        )
        if (isLoading && !isPlaying) {
            Box(Modifier.size(LOCK_TOUCH_SIZE), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
            }
        } else {
            TransportGlyph(
                icon = if (isPlaying) Res.drawable.ic_player_pause else Res.drawable.ic_player_play,
                contentDescription = stringResource(if (isPlaying) Res.string.pause else Res.string.play),
                size = LOCK_PLAY_SIZE,
                touchSize = LOCK_TOUCH_SIZE,
                onClick = onPlayPause,
                haptic = if (isPlaying) Haptic.Pause else Haptic.Resume,
                playPauseMotion = playPauseMotion,
            )
        }
        TransportGlyph(
            icon = Res.drawable.ic_player_next,
            contentDescription = stringResource(Res.string.widget_next),
            size = LOCK_SKIP_SIZE,
            touchSize = LOCK_TOUCH_SIZE,
            heightScale = PLAYER_SKIP_HEIGHT_SCALE,
            onClick = onNext,
            enabled = hasNext,
            haptic = Haptic.SkipNext,
            skipMotion = nextMotion,
        )
        // The main player's own lyrics button: dodged into the cover, and lit
        // while the lyrics are up.
        BottomGlyph(
            icon = BitChordIcons.LyricsQuote,
            contentDescription = stringResource(if (lyricsOpen) Res.string.close_lyrics else Res.string.open_lyrics),
            onClick = onToggleLyrics,
            highlighted = lyricsOpen,
            vibrant = true,
        )
    }
}

/**
 * The main player's sideways skip, for the lock screen: the credits slide with
 * the finger, the neighbouring track's sliding in behind them, and a drag past
 * the threshold settles the slide and changes the track.
 */
@Stable
class LockScreenTrackSwipe internal constructor(internal val transition: SongInfoTransition)

@Composable
fun rememberLockScreenTrackSwipe(song: Song): LockScreenTrackSwipe {
    val scope = rememberCoroutineScope()
    val swipe = remember(scope) { LockScreenTrackSwipe(SongInfoTransition(scope)) }
    SideEffect { swipe.transition.observe(song) }
    DisposableEffect(swipe) { onDispose { swipe.transition.clear() } }
    return swipe
}

/**
 * A sideways drag anywhere under this skips: left to the next track, right to
 * the one before, as on the main player. Anything under it that takes a
 * sideways drag first (the scrubber) keeps it.
 */
@Composable
fun Modifier.lockScreenTrackSwipe(
    swipe: LockScreenTrackSwipe,
    song: Song,
    queue: List<Song>,
    queueIndex: Int,
    hasPrevious: Boolean,
    hasNext: Boolean,
    currentSong: () -> Song?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
): Modifier {
    val haptics = rememberHaptics()
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val begin by rememberUpdatedState {
        swipe.transition.beginDrag(
            song = song,
            next = songInfoNeighbour(queue, queueIndex, next = true, available = hasNext),
            previous = songInfoNeighbour(queue, queueIndex, next = false, available = hasPrevious),
        )
    }
    val release by rememberUpdatedState { total: Float ->
        when {
            total <= -threshold && hasNext -> {
                haptics.play(Haptic.SkipNext)
                swipe.transition.finishDrag(next = true, currentSong = currentSong, canSlide = { true }, action = onNext)
            }
            total >= threshold && hasPrevious -> {
                haptics.play(Haptic.SkipPrevious)
                swipe.transition.finishDrag(next = false, currentSong = currentSong, canSlide = { true }, action = onPrevious)
            }
            else -> swipe.transition.cancelDrag()
        }
    }
    return pointerInput(swipe) {
        var total = 0f
        var accepted = false
        detectHorizontalDragGestures(
            onDragStart = {
                total = 0f
                accepted = begin()
            },
            onDragCancel = { if (accepted) swipe.transition.cancelDrag() },
            onDragEnd = { if (accepted) release(total) },
            onHorizontalDrag = { change, delta ->
                if (!accepted) return@detectHorizontalDragGestures
                change.consume()
                total += delta
                swipe.transition.dragBy(total)
            },
        )
    }
}

/**
 * The clip the main player would play for [this] in a window [windowWidth]
 * wide — the tall rendition where it runs full-window — so the lock screen
 * asks for the same file and the canvas cache serves it, rather than a second
 * rendition coming over the network.
 */
fun CanvasArtwork.lockScreenRendition(windowWidth: Dp): CanvasArtwork =
    nowPlayingRendition(playerFillsWindow(windowWidth))

/**
 * The main player's own cover request for [artworkUrl]: the same URL, size and
 * memory-cache key, so the lock screen draws the decode the player already
 * holds instead of decoding — or fetching — it again.
 */
fun lockScreenCoverRequest(context: Context, artworkUrl: String?): ImageRequest.Builder =
    playerCoverRequest(context, artworkUrl.artworkAt(ART_PX))

/**
 * The main player's lyrics panel, for the lock screen: the same lines, sweep,
 * glow and spacing, following [position] through the listener's lyric offset,
 * and a tap on a line seeks to it. Nothing to reveal by tapping here, so the
 * panel is told its controls are already open.
 */
@Composable
fun LockScreenLyrics(
    lines: List<LyricLine>?,
    trackKey: String,
    /** The lookup for this track is still running. */
    looking: Boolean,
    position: PlaybackPosition,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    /** Where the sung line sits from the panel's top: below whatever fade is laid over it. */
    focusTop: Dp,
    modifier: Modifier = Modifier,
) {
    val playhead = rememberLyricPlayhead(position)
    val offsetMs by PlayerSettings.lyricsOffsetMs.collectAsStateWithLifecycle()
    LyricsPanel(
        lines = lines.orEmpty(),
        trackKey = trackKey,
        playhead = playhead,
        looking = looking,
        isPlaying = isPlaying && position.advancing,
        onSeekToLine = { onSeek(adjustedLyricsSeekTarget(it, offsetMs)) },
        controlsOpen = true,
        onRevealControls = {},
        onHideControls = {},
        focusTop = focusTop,
        modifier = modifier,
    )
}

/**
 * The transport at card size, in the main player's proportions: play/pause
 * 74dp beside 53dp skips there, so 1.4 times the skips here too. The skips
 * are also drawn a little flatter than wide, which a play glyph at their size
 * would never make up for.
 */
private val LOCK_SKIP_SIZE = 37.dp
private val LOCK_PLAY_SIZE = 52.dp
private val LOCK_TOUCH_SIZE = 56.dp
