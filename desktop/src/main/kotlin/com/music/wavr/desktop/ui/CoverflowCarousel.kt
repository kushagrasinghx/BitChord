package com.music.wavr.desktop.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.theme.WavrThemeTokens
import kotlin.math.abs

/**
 * Fanned / 3D-stacked Coverflow Album Carousel inspired directly by Krish's reference screenshot 2:
 * - Large rounded square front album cover with 3 fanned/tilted covers on each side behind it
 * - Centered Artist (muted), Album Title (bold), "Year · N Tracks" metadata directly below
 * - Compact frosted pill with Prev / Play-Pause / Next controls right underneath
 */
@Composable
fun CoverflowAlbumCarousel(
    albums: List<SavedAlbum>,
    activeIndex: Int,
    isPlayingActiveAlbum: Boolean,
    onSelectIndex: (Int) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onPlayActive: (SavedAlbum) -> Unit,
    onOpenAlbum: (SavedAlbum) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    if (albums.isEmpty()) return

    val safeIndex = activeIndex.coerceIn(0, albums.lastIndex)
    val activeAlbum = albums[safeIndex]

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Fanned 3D album stack
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(268.dp),
            contentAlignment = Alignment.Center,
        ) {
            val offsets = listOf(-3, 3, -2, 2, -1, 1, 0)
            offsets.forEach { relOffset ->
                val targetIndex = safeIndex + relOffset
                if (targetIndex !in albums.indices) return@forEach
                val album = albums[targetIndex]
                val dist = abs(relOffset)

                val animOffsetX by animateFloatAsState(
                    targetValue = when (relOffset) {
                        0 -> 0f
                        -1 -> -128f
                        1 -> 128f
                        -2 -> -222f
                        2 -> 222f
                        -3 -> -298f
                        else -> 298f
                    },
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.82f),
                )
                val animOffsetY by animateFloatAsState(
                    targetValue = when (dist) {
                        0 -> 0f
                        1 -> 8f
                        2 -> 18f
                        else -> 28f
                    },
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                )
                val animScale by animateFloatAsState(
                    targetValue = when (dist) {
                        0 -> 1.0f
                        1 -> 0.86f
                        2 -> 0.74f
                        else -> 0.63f
                    },
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                )
                val animRotation by animateFloatAsState(
                    targetValue = relOffset * 6.5f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                )
                val animAlpha by animateFloatAsState(
                    targetValue = when (dist) {
                        0 -> 1.0f
                        1 -> 0.94f
                        2 -> 0.82f
                        else -> 0.66f
                    },
                )

                val shape = RoundedCornerShape(24.dp)
                Box(
                    modifier = Modifier
                        .size(226.dp)
                        .zIndex(10f - dist)
                        .graphicsLayer {
                            translationX = animOffsetX
                            translationY = animOffsetY
                            scaleX = animScale
                            scaleY = animScale
                            rotationZ = animRotation
                            alpha = animAlpha
                        }
                        .shadow(
                            elevation = if (dist == 0) 28.dp else 14.dp,
                            shape = shape,
                            ambientColor = colors.shadowColor,
                            spotColor = colors.shadowColor,
                        )
                        .clip(shape)
                        .border(
                            width = if (dist == 0) 1.25.dp else 0.75.dp,
                            color = if (dist == 0) colors.glassBorder else colors.divider.copy(alpha = 0.6f),
                            shape = shape,
                        )
                        .clickable {
                            if (dist == 0) onOpenAlbum(album) else onSelectIndex(targetIndex)
                        },
                ) {
                    WavrArtwork(
                        url = album.thumbnailUrl,
                        title = album.title,
                        shape = shape,
                        modifier = Modifier.fillMaxSize(),
                        sizePx = 544,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Artist name (muted)
        Text(
            text = activeAlbum.artist,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(3.dp))

        // Album Title (bold)
        Text(
            text = activeAlbum.title,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clickable { onOpenAlbum(activeAlbum) }
                .padding(horizontal = 24.dp),
        )

        Spacer(Modifier.height(3.dp))

        // "Year · N Tracks" metadata
        val meta = buildList {
            if (activeAlbum.year.isNotBlank()) add(activeAlbum.year)
            val count = activeAlbum.trackCount.takeIf { it > 0 } ?: activeAlbum.tracks.size
            if (count > 0) add("$count Tracks") else add("Album")
        }.joinToString("  ·  ")

        Text(
            text = meta,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textTertiary,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(14.dp))

        // Compact frosted pill with Prev / Play-Pause / Next controls right underneath
        Row(
            modifier = Modifier
                .shadow(
                    elevation = 10.dp,
                    shape = CircleShape,
                    ambientColor = colors.shadowColor,
                    spotColor = colors.shadowColor,
                )
                .clip(CircleShape)
                .background(colors.pillBackground)
                .border(1.dp, colors.glassBorder, CircleShape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onPrev),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FastRewind,
                    contentDescription = "Previous album",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(19.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .clickable { onPlayActive(activeAlbum) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlayingActiveAlbum) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "Play album",
                    tint = colors.onAccent,
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onNext),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FastForward,
                    contentDescription = "Next album",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}
