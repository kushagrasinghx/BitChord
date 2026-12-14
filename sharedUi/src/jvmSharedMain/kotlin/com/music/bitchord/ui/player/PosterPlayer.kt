/*
 * Poster player style.
 *
 * Concept adapted from the "Poster" now-playing style in ReChord
 * (https://github.com/dabestakoh/ReChord, GPL-3.0), itself based on the
 * Poster concept from Mochy Music by @realidkroo (GPL-3.0). This is a
 * wavr-native subset written against wavr's own player state and controls
 * (curved full-bleed artwork, arc progress ticks, one big lyric line,
 * vertical control rail) — not a copy of ReChord's AlternateNowPlaying /
 * PosterExpressiveLyrics implementation, and no SF Pro fonts are used.
 * See NOTICE.md.
 */
package com.music.bitchord.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.icons.BitChordIcons
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Full-bleed artwork whose bottom edge bows down in the middle. */
private object PosterArtShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val dip = size.height * 0.16f
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height - dip)
            quadraticBezierTo(size.width / 2f, size.height + dip, 0f, size.height - dip)
            close()
        }
        return Outline.Generic(path)
    }
}

@Composable
internal fun PosterPlayer(
    song: Song,
    artworkUrl: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    /** Playhead fraction, read here so ticks recompose this subtree only. */
    shown: () -> Float,
    durationMs: Long,
    lyrics: List<LyricLine>?,
    /** Lyric-clock position (already version/offset adjusted by the caller). */
    lyricPositionMs: () -> Long,
    likeStatus: LikeStatus,
    signedIn: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onToggleLike: () -> Unit,
    onOpenMenu: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onOpenLyrics: () -> Unit,
    /** The existing bottom action row (lyrics / queue / shuffle / repeat / output). */
    actions: @Composable () -> Unit,
    /** The existing scrubber, so seeking keeps its exact behaviour. */
    scrubber: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = shown().coerceIn(0f, 1f)
    val lyricPos = lyricPositionMs()
    val currentLine = remember(lyrics, lyricPos / 500L) {
        lyrics.orEmpty().lastOrNull { it.timeMs <= lyricPos && it.text.isNotBlank() }?.text
    }
    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val artHeight = maxHeight * 0.55f
        // Artwork gradient wash behind everything: the cover, darkened hard.
        AsyncImage(
            model = artworkUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.88f), Color.Black),
                ),
            ),
        )
        // Full-bleed poster artwork, curved bottom edge.
        Box(Modifier.fillMaxWidth().height(artHeight).clip(PosterArtShape)) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                    ),
                ),
            )
        }
        // Arc of progress ticks riding the curved rim; tap/drag seeks.
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(artHeight)
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (size.width > 0) onSeekFraction((offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(durationMs) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (size.width > 0) onSeekFraction((offset.x / size.width).coerceIn(0f, 1f))
                        },
                        onDrag = { change, _ ->
                            if (size.width > 0) {
                                onSeekFraction((change.position.x / size.width).coerceIn(0f, 1f))
                            }
                            change.consume()
                        },
                    )
                },
        ) {
            val ticks = 56
            val dip = size.height * 0.16f
            val rimY = size.height - dip
            for (i in 0 until ticks) {
                val t = i.toFloat() / (ticks - 1)
                val angle = PI * (1.0 - t)
                // Point on the same bow the artwork clip follows.
                val x = (size.width / 2f) + (size.width / 2f) * cos(angle).toFloat()
                val bow = sin(angle).toFloat()
                val y = rimY + bow * dip * 0.92f
                val lit = t <= fraction
                val len = if (lit) 13.dp.toPx() else 8.dp.toPx()
                drawLine(
                    color = if (lit) Color.White else Color.White.copy(alpha = 0.32f),
                    start = Offset(x, y - len / 2f),
                    end = Offset(x, y + len / 2f),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        // Vertical rail on the right: like / menu / prev / play / next.
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .statusBarsPadding()
                .padding(end = 14.dp, top = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (signedIn || song.localUri != null) {
                val liked = likeStatus == LikeStatus.LIKE
                CircleGlyph(
                    icon = if (liked) BitChordIcons.StarFilled else BitChordIcons.Star,
                    contentDescription = "Like",
                    onClick = onToggleLike,
                    active = liked,
                )
            }
            CircleGlyph(
                icon = Icons.Rounded.MoreHoriz,
                contentDescription = "More",
                onClick = onOpenMenu,
            )
            PosterRailButton(Icons.Rounded.SkipPrevious, "Previous", previousEnabled, onPrevious)
            if (isLoading) {
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(30.dp))
                }
            } else {
                PosterRailButton(
                    icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    description = if (isPlaying) "Pause" else "Play",
                    enabled = true,
                    onClick = onPlayPause,
                    big = true,
                )
            }
            PosterRailButton(Icons.Rounded.SkipNext, "Next", nextEnabled, onNext)
        }
        // Big lyric line, title/artist, then the preserved bottom controls.
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 22.dp, end = 76.dp, bottom = 14.dp),
        ) {
            Text(
                text = currentLine ?: song.title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 30.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpenLyrics,
                ),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            scrubber()
            actions()
        }
    }
}

@Composable
private fun PosterRailButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    big: Boolean = false,
) {
    val size = if (big) 52.dp else 44.dp
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = if (big) 0.55f else 0.38f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f),
            modifier = Modifier.size(if (big) 30.dp else 24.dp),
        )
    }
}
