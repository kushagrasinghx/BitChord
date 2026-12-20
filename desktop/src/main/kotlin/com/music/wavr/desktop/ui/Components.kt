package com.music.wavr.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.menuFrost
import com.music.bitchord.ui.components.optimizedHazeEffect
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.state.WavrTab
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens
import dev.chrisbanes.haze.HazeState
import org.jetbrains.skia.Image as SkiaImage
import java.io.File
import java.net.URI
import kotlin.math.abs

fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

@Composable
fun WavrWordmark(
    fontSize: TextUnit = 30.sp,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    Text(
        text = "wavr",
        fontFamily = WavrFonts.serifItalic,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Medium,
        fontSize = fontSize,
        letterSpacing = (-0.6).sp,
        color = colors.textPrimary,
        modifier = modifier,
    )
}

/**
 * Displays album/track artwork from remote HTTP URLs (via Coil 3), local file:// paths (via Skia),
 * or a warm obsidian/champagne editorial fallback canvas (zero purple).
 */
@Composable
fun WavrArtwork(
    url: String?,
    title: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    sizePx: Int = 544,
) {
    val colors = WavrThemeTokens.colors
    val localBitmap: ImageBitmap? = remember(url) {
        if (url != null && url.startsWith("file:")) {
            runCatching {
                val file = File(URI(url))
                if (file.isFile) SkiaImage.makeFromEncoded(file.readBytes()).toComposeImageBitmap() else null
            }.getOrNull()
        } else {
            null
        }
    }

    val palette = remember(title) {
        val palettes = listOf(
            listOf(Color(0xFF2B2219), Color(0xFF7D5A38), Color(0xFFD8C3A5)),
            listOf(Color(0xFF1A1E24), Color(0xFF3E4C59), Color(0xFFC5B49A)),
            listOf(Color(0xFF281917), Color(0xFF8C4332), Color(0xFFE3B89A)),
            listOf(Color(0xFF17221C), Color(0xFF3D5E4C), Color(0xFFD2C4A8)),
            listOf(Color(0xFF211C17), Color(0xFF5C4B38), Color(0xFFE6D5B8)),
            listOf(Color(0xFF161618), Color(0xFF3C3832), Color(0xFFC9B596)),
        )
        palettes[abs(title.hashCode()) % palettes.size]
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = palette,
                    start = Offset(0f, 0f),
                    end = Offset(400f, 400f),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Warm minimal vinyl ring behind image while loading
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = size.minDimension * 0.34f,
            )
            drawCircle(
                color = colors.background.copy(alpha = 0.28f),
                radius = size.minDimension * 0.10f,
            )
        }

        if (localBitmap != null) {
            Image(
                bitmap = localBitmap,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!url.isNullOrBlank()) {
            val resolved = remember(url, sizePx) { url.artworkAt(sizePx) ?: url }
            // Same step-down the Android loader does: a big YouTube rendition that does not
            // exist answers 404, so fall back to hqdefault instead of a blank tile.
            var loadFailed by remember(resolved) { mutableStateOf(false) }
            val model = if (loadFailed) (com.music.bitchord.data.model.youTubeThumbnailFallback(resolved) ?: resolved) else resolved
            AsyncImage(
                model = model,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                onError = { if (!loadFailed) loadFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}


@Composable
fun TopBarCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp = 36.dp,
    active: Boolean = false,
) {
    val colors = WavrThemeTokens.colors
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (active) colors.accentMuted else colors.pillBackground)
            .border(1.dp, if (active) colors.accent.copy(alpha = 0.55f) else colors.divider, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) colors.accent else colors.textPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
fun QueueDrawer(
    playback: DesktopPlaybackState,
    onClose: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    Column(
        modifier = modifier
            .width(340.dp)
            .fillMaxHeight()
            .glassFill()
            .border(1.dp, colors.divider)
            .padding(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text("Up Next", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (playback.queue.isNotEmpty()) {
                    Text(
                        text = "Clear",
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onClearQueue)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close queue", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (playback.queue.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Queue is empty", fontSize = 13.sp, color = colors.textTertiary)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(playback.queue, key = { idx, s -> "${s.videoId}-$idx" }) { idx, song ->
                    QueueRow(
                        song = song,
                        active = idx == playback.queueIndex,
                        onClick = { onSelectIndex(idx) },
                        onRemove = { onRemoveIndex(idx) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueRow(
    song: Song,
    active: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) colors.accentMuted else Color.Transparent)
            .hoverHighlight(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WavrArtwork(
            url = song.thumbnailUrl,
            title = song.title,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.size(40.dp),
            sizePx = 120,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) colors.accent else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artist,
                fontSize = 11.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SavedBadge(song.videoId)
        IconButton(onClick = onRemove, modifier = Modifier.size(26.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = colors.textTertiary, modifier = Modifier.size(14.dp))
        }
    }
}


/**
 * Sleek editorial 4dp pill track + subtle circular thumb slider matching Obsidian & Bone glass aesthetic.
 */
@Composable
fun WavrThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    activeColor: Color = WavrThemeTokens.colors.accent,
    trackColor: Color = WavrThemeTokens.colors.divider,
    modifier: Modifier = Modifier,
) {
    val clamped = value.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(22.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onValueChange(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onValueChange(frac)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(12.dp)) {
            val cy = size.height / 2f
            val trackH = 3.5.dp.toPx()
            val radius = trackH / 2f
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, cy - radius),
                size = androidx.compose.ui.geometry.Size(size.width, trackH),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
            )
            val fillW = (size.width * clamped).coerceAtLeast(trackH)
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(0f, cy - radius),
                size = androidx.compose.ui.geometry.Size(fillW, trackH),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
            )
            drawCircle(
                color = activeColor,
                radius = 5.5.dp.toPx(),
                center = Offset((size.width * clamped).coerceIn(5.5.dp.toPx(), (size.width - 5.5.dp.toPx()).coerceAtLeast(5.5.dp.toPx())), cy),
            )
        }
    }
}


/**
 * Glass surface (Android-app style): a translucent panel with a soft top
 * highlight so the app's colour wash shows through, instead of a flat fill.
 * Pair with a hairline [glassEdge] border. Layout is unchanged.
 */
@androidx.compose.runtime.Composable
fun Modifier.glassFill(): Modifier {
    val c = WavrThemeTokens.colors
    val top = if (c.isDark) Color.White.copy(alpha = 0.085f) else Color.White.copy(alpha = 0.88f)
    val bottom = if (c.isDark) Color.White.copy(alpha = 0.035f) else Color.White.copy(alpha = 0.50f)
    return this.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(top, bottom)))
}

/** Hairline brush for glass edges: bright on top, fading down. */
@androidx.compose.runtime.Composable
fun glassEdge(): androidx.compose.ui.graphics.Brush {
    val c = WavrThemeTokens.colors
    val hi = if (c.isDark) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.95f)
    val lo = if (c.isDark) Color.White.copy(alpha = 0.06f) else c.accent.copy(alpha = 0.40f)
    return androidx.compose.ui.graphics.Brush.verticalGradient(listOf(hi, lo))
}

/** List polish: a soft highlight while the pointer is over a row. */
@Composable
fun Modifier.hoverHighlight(shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(12.dp)): Modifier {
    val source = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    return this
        .hoverable(source)
        .background(if (hovered) WavrThemeTokens.colors.textPrimary.copy(alpha = 0.07f) else Color.Transparent, shape)
}

/** Small "saved" tag for songs that are downloaded for offline play. */
@Composable
fun SavedBadge(videoId: String) {
    val app = ExtrasHost.app ?: return
    val entries by app.downloads.entries.collectAsState()
    if (entries.none { it.videoId == videoId }) return
    val colors = WavrThemeTokens.colors
    Text("SAVED", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = colors.accent,
        modifier = Modifier.border(1.dp, colors.accent.copy(alpha = 0.5f), RoundedCornerShape(50)).padding(horizontal = 7.dp, vertical = 2.dp))
}
