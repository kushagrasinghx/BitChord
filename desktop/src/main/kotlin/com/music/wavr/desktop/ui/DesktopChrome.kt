package com.music.wavr.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.player.DesktopRepeatMode
import com.music.wavr.desktop.state.LibrarySegment
import com.music.wavr.desktop.state.WavrTab
import com.music.wavr.desktop.theme.WavrThemeTokens
import com.music.bitchord.ui.components.menuFrost
import com.music.bitchord.ui.components.optimizedHazeEffect
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs

/**
 * Desktop-native left sidebar navigation, replacing the phone-style floating bar.
 */
@Composable
fun WavrSidebar(
    activeTab: WavrTab,
    librarySegment: LibrarySegment,
    onSelectTab: (WavrTab) -> Unit,
    onSelectLibrarySegment: (LibrarySegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    Column(
        modifier = modifier
            .width(232.dp)
            .fillMaxHeight()
            .background(colors.backgroundElevated.copy(alpha = 0.55f))
            .padding(top = 24.dp, bottom = 14.dp),
    ) {
        WavrWordmark(
            fontSize = 30.sp,
            modifier = Modifier.padding(start = 26.dp, bottom = 28.dp),
        )

        SidebarSectionLabel("Menu")
        SidebarNavItem(
            icon = Icons.Rounded.Home,
            label = "Home",
            selected = activeTab == WavrTab.HOME,
            onClick = { onSelectTab(WavrTab.HOME) },
        )
        SidebarNavItem(
            icon = Icons.Rounded.Search,
            label = "Search",
            selected = activeTab == WavrTab.SEARCH,
            onClick = { onSelectTab(WavrTab.SEARCH) },
        )
        SidebarNavItem(
            icon = Icons.Rounded.PhoneAndroid,
            label = "Receive",
            selected = activeTab == WavrTab.RECEIVE,
            onClick = { onSelectTab(WavrTab.RECEIVE) },
        )
        SidebarNavItem(
            icon = Icons.Rounded.GridView,
            label = "Library",
            selected = activeTab == WavrTab.LIBRARY,
            onClick = { onSelectTab(WavrTab.LIBRARY) },
        )
        SidebarNavItem(
            icon = Icons.Rounded.Album,
            label = "Albums",
            selected = activeTab == WavrTab.LIBRARY && librarySegment == LibrarySegment.ALBUMS,
            indent = true,
            onClick = {
                onSelectTab(WavrTab.LIBRARY)
                onSelectLibrarySegment(LibrarySegment.ALBUMS)
            },
        )
        SidebarNavItem(
            icon = Icons.Rounded.PlaylistPlay,
            label = "Playlists",
            selected = activeTab == WavrTab.LIBRARY && librarySegment == LibrarySegment.PLAYLISTS,
            indent = true,
            onClick = {
                onSelectTab(WavrTab.LIBRARY)
                onSelectLibrarySegment(LibrarySegment.PLAYLISTS)
            },
        )

        Spacer(modifier = Modifier.weight(1f))

        SidebarSectionLabel("Import")
        SidebarNavItem(
            icon = Icons.Rounded.LibraryMusic,
            label = "Spotify Import",
            selected = activeTab == WavrTab.SPOTIFY,
            onClick = { onSelectTab(WavrTab.SPOTIFY) },
        )
        if (ExtrasHost.togetherOn) SidebarNavItem(
            icon = Icons.Rounded.PhoneAndroid,
            label = "Listen Together",
            selected = activeTab == WavrTab.TOGETHER,
            onClick = { onSelectTab(WavrTab.TOGETHER) },
        )
        if (ExtrasHost.tasteOn) SidebarNavItem(
            icon = Icons.Rounded.Album,
            label = "Taste",
            selected = activeTab == WavrTab.TASTE,
            onClick = { onSelectTab(WavrTab.TASTE) },
        )
        Box(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 10.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.divider),
        )
        SidebarNavItem(
            icon = Icons.Rounded.Settings,
            label = "Settings",
            selected = activeTab == WavrTab.SETTINGS,
            onClick = { onSelectTab(WavrTab.SETTINGS) },
        )
    }
}

@Composable
private fun SidebarSectionLabel(label: String) {
    val colors = WavrThemeTokens.colors
    Text(
        text = label.uppercase(),
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        color = colors.textTertiary,
        modifier = Modifier.padding(start = 28.dp, bottom = 8.dp, top = 2.dp),
    )
}

@Composable
private fun SidebarNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    indent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp)
            .clip(shape)
            .background(if (selected) colors.accentMuted else Color.Transparent)
            .then(
                if (selected) Modifier.border(1.dp, colors.accent.copy(alpha = 0.35f), shape) else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(
                start = if (indent) 30.dp else 14.dp,
                end = 14.dp,
                top = 9.dp,
                bottom = 9.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) colors.accent else colors.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.accent else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Slim content top bar: back navigation (when a detail page is open) and the theme toggle.
 */
@Composable
fun WavrContentTopBar(
    title: String,
    showBack: Boolean,
    onBack: () -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = 26.dp),
    ) {
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showBack) {
                TopBarCircleButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                )
            }
            if (title.isNotBlank()) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
            }
        }
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.pillBackground)
                    .border(1.dp, colors.divider, CircleShape)
                    .clickable(onClick = onToggleTheme)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (colors.isDark) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                    contentDescription = "Switch theme",
                    tint = colors.accent,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = if (colors.isDark) "Obsidian" else "Bone",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

/**
 * Full-width desktop player bar docked at the bottom of the window,
 * replacing the floating glass bar.
 */
@Composable
fun WavrPlayerBar(
    playback: DesktopPlaybackState,
    isLiked: Boolean,
    onToggleNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleQueue: () -> Unit,
    hazeState: HazeState? = null,
    useHazeBlur: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    val track = playback.currentTrack

    val barSurface = if (useHazeBlur && hazeState != null) {
        Modifier.optimizedHazeEffect(
            state = hazeState,
            style = menuFrost(
                fill = if (colors.isDark) Color(0xFF101012) else Color(0xFFFAF8F4),
                alpha = if (colors.isDark) 0.62f else 0.72f,
            ),
        )
    } else {
        Modifier.background(colors.glassBackground)
    }

    // A floating pill, the Android mini player's shape adapted to desktop
    // width: full-round corners, frost, a hairline rim, and clear of the
    // window's edges so the content breathes around it.
    val pill = RoundedCornerShape(percent = 50)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .clip(pill)
                .then(barSurface)
                .border(0.5.dp, colors.glassBorder, pill)
                .height(74.dp)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: current track
            Row(
                modifier = Modifier.width(300.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WavrArtwork(
                    url = track?.thumbnailUrl,
                    title = track?.title ?: "wavr",
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .size(46.dp)
                        .clickable(onClick = onToggleNowPlaying),
                    sizePx = 128,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleNowPlaying)
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        text = track?.title ?: "Nothing playing",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track?.artist ?: "Pick something to play",
                        fontSize = 11.5.sp,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Surface engine errors (e.g. mpv missing) and transient
                    // status ("Resolving stream…") right in the bar; previously
                    // they only rendered inside the Now Playing overlay, which
                    // never opens on its own, so failures looked like a dead
                    // play button.
                    val barNotice = playback.errorMessage ?: playback.statusMessage
                    if (!barNotice.isNullOrBlank()) {
                        Text(
                            text = barNotice,
                            fontSize = 11.sp,
                            color = if (playback.errorMessage != null) colors.error else colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = onToggleLike,
                    enabled = track != null,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isLiked) "Unlike" else "Like",
                        tint = if (isLiked) colors.accent else colors.textTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Center: transport + seek
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = onToggleShuffle, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (playback.shuffleEnabled) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    IconButton(onClick = onPrev, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(colors.accent)
                            .clickable(onClick = onTogglePlayPause),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.isPlaying) "Pause" else "Play",
                            tint = colors.onAccent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(onClick = onCycleRepeat, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (playback.repeatMode == DesktopRepeatMode.ONE) {
                                Icons.Rounded.RepeatOne
                            } else {
                                Icons.Rounded.Repeat
                            },
                            contentDescription = "Repeat",
                            tint = if (playback.repeatMode != DesktopRepeatMode.OFF) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                if (track != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    var dragFraction by remember { mutableStateOf<Float?>(null) }
                    val duration = playback.durationMs.coerceAtLeast(0L)
                    val liveFraction = if (duration > 0L) {
                        (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    // The engine ticks a few times a second; glide between
                    // ticks so the line sweeps instead of stepping. A jump
                    // (track change, a seek) snaps straight to it.
                    var smoothFraction by remember { mutableStateOf(liveFraction) }
                    LaunchedEffect(liveFraction, duration) {
                        if (duration <= 0L) {
                            smoothFraction = 0f
                        } else if (abs(liveFraction - smoothFraction) > 0.04f) {
                            smoothFraction = liveFraction
                        } else {
                            animate(
                                initialValue = smoothFraction,
                                targetValue = liveFraction,
                                animationSpec = tween(650, easing = LinearEasing),
                            ) { value, _ -> smoothFraction = value }
                        }
                    }
                    val shownFraction = dragFraction ?: smoothFraction
                    val shownPositionMs = if (dragFraction != null && duration > 0L) {
                        (shownFraction * duration).toLong()
                    } else {
                        playback.positionMs
                    }
                    Text(
                        text = formatTimeMs(shownPositionMs),
                        fontSize = 10.5.sp,
                        color = colors.textTertiary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(38.dp),
                    )
                    PlayerSeekBar(
                        fraction = shownFraction,
                        enabled = duration > 0L,
                        onFractionPreview = { dragFraction = it },
                        onFractionCommit = { frac ->
                            dragFraction = null
                            if (duration > 0L) onSeek((frac * duration).toLong())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                    )
                    Text(
                        text = formatTimeMs(duration),
                        fontSize = 10.5.sp,
                        color = colors.textTertiary,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.width(38.dp),
                    )
                }
                }
            }

            // Right: lyrics, queue, volume
            Row(
                modifier = Modifier.width(232.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(onClick = onToggleNowPlaying, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = "Now playing & lyrics",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box {
                    IconButton(onClick = onToggleQueue, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "Queue",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (playback.queue.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(15.dp)
                                .clip(CircleShape)
                                .background(colors.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = playback.queue.size.coerceAtMost(99).toString(),
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.onAccent,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(onClick = onToggleMute, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = if (playback.isMuted || playback.volume == 0) {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = "Mute",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                WavrThinSlider(
                    value = if (playback.isMuted) 0f else playback.volume / 100f,
                    onValueChange = { onVolumeChange((it * 100f).toInt()) },
                    activeColor = colors.accent,
                    trackColor = if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.12f),
                    modifier = Modifier.width(84.dp),
                )
            }
        }
    }
}

/**
 * Seek bar that previews position while dragging and only commits the seek on release.
 */
@Composable
private fun PlayerSeekBar(
    fraction: Float,
    enabled: Boolean,
    onFractionPreview: (Float) -> Unit,
    onFractionCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    val clamped = fraction.coerceIn(0f, 1f)
    val latestFraction by rememberUpdatedState(clamped)
    Box(
        modifier = modifier
            .height(20.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onFractionCommit(frac)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onFractionPreview(frac)
                    },
                    onDragEnd = { onFractionCommit(latestFraction) },
                    onDragCancel = { },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onFractionPreview(frac)
                    },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val activeColor = if (enabled) colors.accent else colors.textTertiary
        val trackColor = if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.12f)
        Canvas(modifier = Modifier.fillMaxWidth().height(12.dp)) {
            val cy = size.height / 2f
            val trackH = 3.5.dp.toPx()
            val radius = trackH / 2f
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, cy - radius),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(radius, radius),
            )
            val fillW = (size.width * clamped).coerceAtLeast(if (clamped > 0f) trackH else 0f)
            if (fillW > 0f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(0f, cy - radius),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
            if (enabled) {
                drawCircle(
                    color = activeColor,
                    radius = 5.dp.toPx(),
                    center = Offset(
                        (size.width * clamped).coerceIn(5.dp.toPx(), (size.width - 5.dp.toPx()).coerceAtLeast(5.dp.toPx())),
                        cy,
                    ),
                )
            }
        }
    }
}
