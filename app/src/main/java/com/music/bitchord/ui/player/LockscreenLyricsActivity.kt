package com.music.bitchord.ui.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.ui.icons.SfIcons
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.ThemeMode
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.rememberMediaController
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.music.bitchord.ui.theme.BitChordTheme
import kotlinx.coroutines.delay

/**
 * The playing track's lyrics on a screen of their own, kept visible over the
 * lock screen: opened from the player menu's lock-screen row, still up when
 * the phone is locked, dismissed with back or the close glyph.
 *
 * The words are the player's own lookup, not a copy — the same
 * [LyricsRepository] race the player runs, against the same enabled sources
 * in the same order — and the playhead is the session's, polled off the
 * controller. A tap on a line seeks, exactly as in the player.
 */
class LockscreenLyricsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Up over the keyguard, and turning the screen on when opened onto a
        // dark one — the manifest repeats both for the system, these for
        // every API level.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        setContent {
            val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
            val appFont by AppSettings.appFont.collectAsStateWithLifecycle()
            val darkTheme = when (theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            BitChordTheme(darkTheme = darkTheme, font = appFont) {
                BackHandler { finish() }
                LockscreenLyricsScreen(onClose = ::finish)
            }
        }
    }
}

@Composable
private fun LockscreenLyricsScreen(onClose: () -> Unit) {
    val controller = rememberMediaController()
    val mediaItem = controller?.currentMediaItem
    val metadata = mediaItem?.mediaMetadata
    val mediaId = mediaItem?.mediaId
    val title = metadata?.title?.toString().orEmpty()
    val artist = metadata?.artist?.toString().orEmpty()
    val album = metadata?.albumTitle?.toString()
    val art = metadata?.artworkUri
    val durationMs = controller?.duration?.takeIf { it > 0 } ?: 0L

    // A new track retires the old words and the old playhead together: the
    // position the previous song reported must never sweep the next song's.
    val position = remember(mediaId) { PlaybackPosition() }
    var lines by remember(mediaId) { mutableStateOf<List<LyricLine>?>(null) }
    var everHadTrack by remember { mutableStateOf(false) }
    // The player's own words, published as they settle — taken as-is, since
    // a second provider race here can resolve to other words than the ones
    // the player is singing. Only when the player has nothing (yet) is its
    // own lookup run, with the same sources in the same order.
    val sharedLyrics by NowPlayingLyrics.current.collectAsStateWithLifecycle()

    LaunchedEffect(controller, mediaId) {
        while (true) {
            val c = controller
            if (c != null) {
                position.report(c.currentPosition, isPlaying = c.isPlaying)
                if (c.currentMediaItem?.mediaId != null) {
                    everHadTrack = true
                } else if (everHadTrack) {
                    // The queue emptied under an open screen: nothing to read.
                    onClose()
                    return@LaunchedEffect
                }
            }
            delay(POSITION_POLL_MS)
        }
    }
    LaunchedEffect(mediaId, durationMs, sharedLyrics) {
        if (mediaId == null || title.isBlank() || durationMs <= 0L) return@LaunchedEffect
        val hit = sharedLyrics?.takeIf { it.videoId == mediaId && it.lines.isNotEmpty() }
        lines = hit?.lines ?: LyricsRepository.lyrics(
            mediaId,
            title,
            artist,
            durationMs,
            album,
            AppSettings.lyricsSources.value,
            AppSettings.lyricsSourceOrder.value,
            AppSettings.prioritizeSyllableSync.value,
        )?.lines
    }
    // The animated Apple artwork for this album — the player's own looping
    // clip — over the still sleeve while it loads, under it once it plays.
    // A music video outranks both: the track's own picture, silent, held to
    // the audio's clock by the shared engine.
    var canvas by remember(mediaId) { mutableStateOf<CanvasArtwork?>(null) }
    var canvasCover by remember(mediaId) { mutableStateOf(0f) }
    var videoOn by remember(mediaId) { mutableStateOf(false) }
    LaunchedEffect(mediaId, album, artist) {
        canvas = null
        canvasCover = 0f
        if (!AppSettings.animatedCanvas.value) return@LaunchedEffect
        if (album.isNullOrBlank() || artist.isBlank()) return@LaunchedEffect
        canvas = CanvasRepository.canvasForAlbum(album, artist)
    }

    // Opened with nothing playing: not a screen, just a closed door.
    if (controller != null && mediaId == null && !everHadTrack) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val scheme = MaterialTheme.colorScheme
    val hazeState = remember { HazeState() }
    val playing = controller?.isPlaying == true
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The sleeve itself, sharp and full-bleed — no blur wash, no dimming.
        // The canvas clip dissolves in over it once it has a frame; the music
        // video over that, only while its own frames are landing. Also the
        // glass card's sample source.
        Box(Modifier.fillMaxSize().hazeSource(state = hazeState)) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 1f - canvasCover },
            )
            if (!videoOn) {
                canvas?.let { clip ->
                    CanvasArtworkPlayer(
                        canvas = clip,
                        isPlaying = playing,
                        onCoverChanged = { canvasCover = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (mediaId != null) {
                AndroidMusicVideo(
                    videoId = mediaId,
                    fit = false,
                    onRenderedChanged = { videoOn = it },
                    modifier = Modifier.fillMaxSize(),
                    priority = 2,
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // No close glyph: back dismisses, and the reference keeps the
            // top clean for the clock and the billing.
            LockClock()
            Spacer(Modifier.height(4.dp))
            // The billing, small and left like the reference: title over
            // artist, the live-lyrics mark at the row's end.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title.ifBlank { " " },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artist.ifBlank { " " },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (lines?.any { it.timeMs > 0 } == true) {
                    Spacer(Modifier.width(12.dp))
                    Icon(
                        imageVector = SfIcons.GraphicEq,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            // The card rides the bottom, like the reference — the header
            // keeps the top, the middle stays art.
            Spacer(Modifier.weight(1f))
            if (controller != null) {
                TransportCard(
                    lines = lines.orEmpty(),
                    positionMs = position.positionMs,
                    durationMs = durationMs,
                    isPlaying = controller.isPlaying,
                    hasPrevious = controller.hasPreviousMediaItem(),
                    hasNext = controller.hasNextMediaItem(),
                    hazeState = hazeState,
                    trackKey = mediaId.orEmpty(),
                    sampledAtNanos = position.sampledAtNanos,
                    onSeekLine = { ms ->
                        controller.seekTo(ms)
                        position.seeks++
                    },
                    onSeek = { ms ->
                        controller.seekTo(ms)
                        position.seeks++
                    },
                    onPlayPause = { if (controller.isPlaying) controller.pause() else controller.play() },
                    onPrevious = { controller.seekToPrevious() },
                    onNext = { controller.seekToNext() },
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp),
                )
            }
        }
    }
}

/**
 * The floating mini player, like the reference: the sung line and its
 * neighbours, a blob-free progress line with the elapsed and remaining times
 * at its ends, and plain transport underneath. Liquid glass over the
 * backdrop — frosted and translucent, edged with a hairline. A tap on any
 * shown line seeks to it.
 */
@Composable
private fun TransportCard(
    lines: List<LyricLine>,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    hazeState: HazeState,
    trackKey: String,
    /** When [positionMs] was read, on the frame clock — the sweep extrapolates from it. */
    sampledAtNanos: Long,
    onSeekLine: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    val shownMs = dragMs ?: positionMs
    // The card rises in on every track — and the words turn over with a rise
    // of their own as each line is sung.
    var entered by remember(trackKey) { mutableStateOf(false) }
    LaunchedEffect(trackKey) { entered = true }
    val enter by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "cardEnter",
    )
    // The frame clock the sweep runs on: position reports land four times a
    // second, and stepping the karaoke fill at that rate reads as stutter.
    // Extrapolated from the last report between ticks, it moves every frame.
    var frameNanos by remember(trackKey) { mutableLongStateOf(0L) }
    LaunchedEffect(trackKey) {
        while (true) withFrameNanos { frameNanos = it }
    }
    val framePosMs = if (isPlaying && frameNanos > 0L) {
        positionMs + (frameNanos - sampledAtNanos) / 1_000_000L
    } else {
        positionMs
    }
    val cardShape = RoundedCornerShape(24.dp)
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = enter
                translationY = (1f - enter) * 64.dp.toPx()
            }
            .clip(cardShape)
            .hazeEffect(
                state = hazeState,
                // Truly translucent liquid glass: a whisper of white over a
                // deep blur, never a tinted slab.
                style = HazeStyle(
                    backgroundColor = Color.White.copy(alpha = 0.08f),
                    tint = HazeTint(Color.White.copy(alpha = 0.05f)),
                    blurRadius = 28.dp,
                    noiseFactor = 0f,
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.12f), cardShape)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // The sung line and its neighbours; before the first stamp the opening
        // line stands in, dimmed — there is nothing sung yet to lift.
        val sungIndex = lines.indexOfLast { it.timeMs <= shownMs }
        AnimatedContent(
            targetState = sungIndex,
            transitionSpec = {
                (fadeIn(animationSpec = tween(300)) +
                    slideInVertically(animationSpec = tween(300)) { it / 2 }) togetherWith
                    (fadeOut(animationSpec = tween(250)) +
                        slideOutVertically(animationSpec = tween(250)) { -it / 2 })
            },
            label = "lyricAdvance",
        ) { target ->
            val sung = lines.getOrNull(target)
            val nextStart = lines.getOrNull(if (sung == null) 0 else target + 1)?.timeMs
            Column {
                listOfNotNull(
                    lines.getOrNull(target - 1)?.takeIf { sung != null },
                    sung,
                    lines.getOrNull(if (sung == null) 0 else target + 1),
                ).filter { it.text.isNotBlank() }.take(3).forEach { line ->
                    if (line == sung) {
                        SweptLine(
                            line = line,
                            positionMs = framePosMs,
                            endMs = sung?.sungUntilMs ?: nextStart,
                            onSeekLine = onSeekLine,
                        )
                    } else {
                        Text(
                            text = line.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.55f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSeekLine(line.timeMs) }
                                .padding(vertical = 3.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // A progress line of our own, not the Material slider: a hairline
        // track with no thumb blob, tap and drag both seek.
        SeekBar(
            fraction = if (durationMs > 0L) shownMs.toFloat() / durationMs else 0f,
            enabled = durationMs > 0L,
            onScrub = { fraction -> dragMs = (fraction * durationMs).toLong() },
            onScrubFinished = { fraction ->
                dragMs = null
                onSeek((fraction * durationMs).toLong())
            },
        )
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = formatMs(shownMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.7f),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "−${formatMs((durationMs - shownMs).coerceAtLeast(0L))}",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.End,
            )
        }
        Spacer(Modifier.height(6.dp))
        // Plain glyphs, no circles — the reference's transport is bare white
        // on the glass, the pause bars twice the size of the skips.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrevious, enabled = hasPrevious) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }
            IconButton(onClick = onPlayPause) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(44.dp),
                )
            }
            IconButton(onClick = onNext, enabled = hasNext) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
    }
}

/**
 * The sung line with the karaoke fill, the codebase's own way (see the
 * player's sweep): two copies of the same string in the same style under the
 * same constraints, so they lay out identically — and the bright copy is
 * clipped in the *draw phase*, never re-laid-out narrower. Re-laying-out at
 * a fractional width re-wraps the text and the layers double up into
 * garbage, which is what the width-windowed version did.
 *
 * Word-synced lines fill word by word (syllable by syllable where the
 * provider split them); line-synced ones cross evenly to the next stamp.
 */
@Composable
private fun SweptLine(
    line: LyricLine,
    positionMs: Long,
    /** The line's own end, else the next line's stamp — null sings it whole. */
    endMs: Long?,
    onSeekLine: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = remember(line, positionMs) {
        if (line.words.isEmpty()) {
            val span = ((endMs ?: (line.timeMs + FALLBACK_LINE_MS)) - line.timeMs).coerceAtLeast(1L)
            ((positionMs - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
        } else {
            val spans = line.wordSpans
            var revealed = 0
            line.words.forEachIndexed { i, word ->
                val sung = word.charsSungAt(positionMs).toInt()
                if (sung > 0) revealed = maxOf(revealed, spans[i].first + sung)
            }
            (revealed.toFloat() / line.text.length.coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onSeekLine(line.timeMs) }
            .padding(vertical = 3.dp),
    ) {
        Text(
            text = line.text,
            style = style,
            color = Color.White.copy(alpha = 0.55f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = line.text,
            style = style,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent drawClip@{
                    clipRect(right = (size.width * fraction).coerceIn(0f, size.width)) {
                        this@drawClip.drawContent()
                    }
                },
        )
    }
}

/**
 * The lockscreen clock, like the reference: the date small over the time
 * large, both centered. Minute-exact is exact enough — it re-reads the clock
 * every quarter minute, not every frame.
 */
@Composable
private fun LockClock(modifier: Modifier = Modifier) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(CLOCK_TICK_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val zoned = remember(nowMs) {
        LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault())
    }
    val locale = Locale.getDefault()
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = zoned.format(DateTimeFormatter.ofPattern("EEEE d MMMM", locale)),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.75f),
        )
        Text(
            text = zoned.format(DateTimeFormatter.ofPattern("h:mm a", locale)),
            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )
    }
}

/**
 * A hairline progress line: tap jumps, drag scrubs, release seeks. The
 * reference's line carries no thumb blob, so neither does this one — just
 * the 4dp track and its fill.
 */
@Composable
private fun SeekBar(
    fraction: Float,
    enabled: Boolean,
    onScrub: (Float) -> Unit,
    onScrubFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = fraction.coerceIn(0f, 1f)
    var widthPx by remember { mutableIntStateOf(0) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val display = dragFraction ?: shown
    // Read through refs inside the drag: the gesture outlives the composition
    // that started it, and a stale width would bend the scrub.
    val latestShown by rememberUpdatedState(shown)
    val latestWidth by rememberUpdatedState(widthPx)
    Box(
        modifier
            .fillMaxWidth()
            .height(SEEKBAR_TOUCH)
            .onSizeChanged { widthPx = it.width }
            .pointerInput(widthPx, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    if (widthPx > 0) {
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        onScrub(f)
                        onScrubFinished(f)
                    }
                }
            }
            .draggable(
                orientation = Orientation.Horizontal,
                enabled = enabled && widthPx > 0,
                state = rememberDraggableState { delta ->
                    val start = dragFraction ?: latestShown
                    dragFraction = (start + delta / latestWidth.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onScrub(dragFraction!!)
                },
                startDragImmediately = true,
                onDragStarted = { dragFraction = shown },
                onDragStopped = {
                    onScrubFinished(dragFraction ?: shown)
                    dragFraction = null
                },
            ),
    ) {
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(SEEKBAR_TRACK)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.3f)),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(display)
                .height(SEEKBAR_TRACK)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0L)
    return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
}

private const val POSITION_POLL_MS = 250L

/** A line-synced line with no stated end sings evenly across this. */
private const val FALLBACK_LINE_MS = 4000L

/** The clock re-reads itself this often — minute-exact is exact enough. */
private const val CLOCK_TICK_MS = 15_000L

private val SEEKBAR_TOUCH = 32.dp
private val SEEKBAR_TRACK = 4.dp
