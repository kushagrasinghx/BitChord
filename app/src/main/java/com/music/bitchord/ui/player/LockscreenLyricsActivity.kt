package com.music.bitchord.ui.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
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
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AsyncImage(
            model = art,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Dimmed to a floor the words read on, darker at the foot where the
        // transport card sits — the lockscreen's own recipe.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .background(
                    Brush.verticalGradient(
                        0.45f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.65f),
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
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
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
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val shownMs = dragMs ?: positionMs
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(scheme.surface.copy(alpha = 0.55f))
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
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = artist.ifBlank { " " },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Slider(
            value = shownMs.toFloat().coerceIn(0f, durationMs.toFloat().coerceAtLeast(1f)),
            onValueChange = { dragMs = it.toLong() },
            valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
            onValueChangeFinished = {
                dragMs?.let(onSeek)
                dragMs = null
            },
            enabled = durationMs > 0L,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = formatMs(shownMs),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "−${formatMs((durationMs - shownMs).coerceAtLeast(0L))}",
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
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

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0L)
    return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
}

private const val POSITION_POLL_MS = 250L
