package com.music.bitchord.ui.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.ThemeMode
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.playback.rememberMediaController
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
    LaunchedEffect(mediaId, durationMs) {
        if (mediaId == null || title.isBlank() || durationMs <= 0L) return@LaunchedEffect
        lines = LyricsRepository.lyrics(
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

    // Opened with nothing playing: not a screen, just a closed door.
    if (controller != null && mediaId == null && !everHadTrack) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val scheme = MaterialTheme.colorScheme
    val hazeState = remember { HazeState() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The sleeve, blurred past recognition into a wash of its own
        // colours — the words' floor, and what the glass card samples.
        Box(Modifier.fillMaxSize().hazeSource(state = hazeState)) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(BACKGROUND_BLUR, BlurredEdgeTreatment.Unbounded),
            )
        }
        // Dimmed to a floor the words read on, darker at the foot where the
        // transport card sits — the lockscreen's own recipe.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .background(
                    Brush.verticalGradient(
                        0.45f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.55f),
                    ),
                ),
        )
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().padding(end = 8.dp)) {
                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.CenterEnd)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.8f),
                    )
                }
            }
            if (controller == null) {
                Spacer(Modifier.weight(1f))
            } else {
                // The panel widens its lines past its own bounds for the
                // sweep, so the screen's edges are drawn around it instead:
                // a padded box that clips the bleed back off — equal gutters
                // left and right, like the reference.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = LYRICS_GUTTER)
                        .clipToBounds(),
                ) {
                    SyncedLyricsPanel(
                        lines = lines.orEmpty(),
                        trackKey = mediaId.orEmpty(),
                        position = position,
                        looking = lines == null,
                        isPlaying = controller.isPlaying,
                        onSeekToLine = { ms ->
                            controller.seekTo(ms)
                            position.seeks++
                        },
                        centerFocus = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            TransportCard(
                title = title,
                artist = artist,
                art = art,
                positionMs = position.positionMs,
                durationMs = durationMs,
                isPlaying = controller?.isPlaying == true,
                hasPrevious = controller?.hasPreviousMediaItem() == true,
                hasNext = controller?.hasNextMediaItem() == true,
                hazeState = hazeState,
                trackKey = mediaId.orEmpty(),
                onSeek = { ms ->
                    controller?.seekTo(ms)
                    position.seeks++
                },
                onPlayPause = {
                    if (controller?.isPlaying == true) controller.pause() else controller?.play()
                },
                onPrevious = { controller?.seekToPrevious() },
                onNext = { controller?.seekToNext() },
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp),
            )
        }
    }
}

/**
 * The glass card: sleeve, title and credit, a seekable progress line with the
 * elapsed and remaining times at its ends, and the transport underneath.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun TransportCard(
    title: String,
    artist: String,
    art: Any?,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    hazeState: HazeState,
    trackKey: String,
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    var dragMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    val shownMs = dragMs ?: positionMs
    val cardShape = RoundedCornerShape(28.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(cardShape)
            .then(
                if (reduceBlur) {
                    Modifier.background(scheme.surface.copy(alpha = 0.85f))
                } else {
                    Modifier.hazeEffect(
                        state = hazeState,
                        style = HazeMaterials.regular(scheme.surface),
                    )
                },
            )
            .border(1.dp, Color.White.copy(alpha = 0.12f), cardShape)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title.ifBlank { " " },
                    style = MaterialTheme.typography.titleMedium,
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
        }
        Spacer(Modifier.height(10.dp))
        // A progress line of our own, not the Material slider: a hairline
        // track, a thumb that reads as one, tap and drag both seek.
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
        Spacer(Modifier.height(4.dp))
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
                    modifier = Modifier.size(36.dp),
                )
            }
            IconButton(
                onClick = onPlayPause,
                modifier = Modifier.size(64.dp).clip(CircleShape).background(Color.White),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier.size(36.dp),
                )
            }
            IconButton(onClick = onNext, enabled = hasNext) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
    }
}

/**
 * A hairline progress line: tap jumps, drag scrubs, release seeks. The
 * Material slider draws its own ideas of a track and a thumb; this one draws
 * the reference's — a 4dp line and a dot.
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
    val thumbRpx = with(LocalDensity.current) { (SEEKBAR_THUMB / 2).roundToPx() }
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
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset((widthPx * display).toInt() - thumbRpx, 0) }
                .size(SEEKBAR_THUMB)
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

/** The words' gutters, drawn around the panel's own bleed — equal both sides. */
private val LYRICS_GUTTER = 24.dp

/** Past recognition, still the sleeve's own colours. A no-op below API 31. */
private val BACKGROUND_BLUR = 60.dp

private val SEEKBAR_TOUCH = 32.dp
private val SEEKBAR_TRACK = 4.dp
private val SEEKBAR_THUMB = 12.dp
