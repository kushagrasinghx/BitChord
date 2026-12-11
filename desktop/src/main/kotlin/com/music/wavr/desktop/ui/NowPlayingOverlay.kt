package com.music.wavr.desktop.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.ui.player.SyncedLyricsPanel
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.player.DesktopRepeatMode
import com.music.wavr.desktop.state.LyricsUiState
import com.music.wavr.desktop.theme.WavrThemeTokens

/**
 * Full-window Now Playing + Word-Synced Lyrics view reusing `:shared`'s 27-provider
 * [com.music.bitchord.data.lyrics.LyricsRepository] and `:sharedUi`'s [SyncedLyricsPanel].
 */
@Composable
fun NowPlayingOverlay(
    playback: DesktopPlaybackState,
    playbackPosition: PlaybackPosition,
    lyrics: LyricsUiState,
    isLiked: Boolean,
    onClose: () -> Unit,
    onToggleLike: (Song) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleVideoMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    val track = playback.currentTrack

    // Obsidian deep champagne backdrop (word-synced lyrics shine on high-contrast obsidian)
    val backdropColors = if (colors.isDark) {
        listOf(Color(0xFF14110D), Color(0xFF0A0A0C), Color(0xFF070708))
    } else {
        listOf(Color(0xFF1E1A14), Color(0xFF14120F), Color(0xFF0E0D0B))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.radialGradient(colors = backdropColors)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 40.dp, end = 40.dp, top = 22.dp, bottom = 104.dp),
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "NOW PLAYING",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.8.sp,
                        color = Color(0xFFD8C3A5),
                    )
                    lyrics.source?.let { src ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0x26D8C3A5))
                                .border(1.dp, Color(0x40D8C3A5), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = "Lyrics · ${src.label}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFFE6D5B8),
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (playback.videoMode) Color(0x33D8C3A5) else Color(0x18FFFFFF))
                            .border(1.dp, Color(0x30D8C3A5), CircleShape)
                            .clickable(onClick = onToggleVideoMode)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Rounded.OndemandVideo, contentDescription = null, tint = Color(0xFFE6D5B8), modifier = Modifier.size(15.dp))
                        Text(
                            text = if (playback.videoMode) "Video On" else "Audio Only",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFF6F3EC),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0x1FFFFFFF))
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close Now Playing", tint = Color(0xFFF6F3EC), modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            // Split Desktop Layout: Left Artwork + Controls | Right Word-Synced Lyrics
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left Pane: Album Cover, Track Info, Scrubber, Transport
                Column(
                    modifier = Modifier
                        .width(380.dp)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.Start,
                ) {
                    val artShape = RoundedCornerShape(24.dp)
                    WavrArtwork(
                        url = track?.thumbnailUrl,
                        title = track?.title ?: "wavr",
                        shape = artShape,
                        modifier = Modifier
                            .size(340.dp)
                            .shadow(30.dp, artShape, ambientColor = Color.Black, spotColor = Color.Black)
                            .border(1.dp, Color(0x35E6D5B8), artShape),
                        sizePx = 720,
                    )

                    Spacer(Modifier.height(22.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = track?.title ?: "Select a track",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFF6F3EC),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = listOfNotNull(track?.artist, track?.albumName).joinToString(" · ").ifBlank { "wavr desktop" },
                                fontSize = 14.sp,
                                color = Color(0xFFA8A298),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (track != null) {
                            IconButton(onClick = { onToggleLike(track) }) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = "Like",
                                    tint = if (isLiked) Color(0xFFD8C3A5) else Color(0xFFA8A298),
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Seek scrubber
                    val duration = playback.durationMs.coerceAtLeast(1L)
                    val progress = (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    WavrThinSlider(
                        value = progress,
                        onValueChange = { frac -> onSeek((frac * duration).toLong()) },
                        activeColor = Color(0xFFD8C3A5),
                        trackColor = Color(0x33FFFFFF),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatTimeMs(playback.positionMs), fontSize = 11.sp, color = Color(0xFFA8A298))
                        Text(formatTimeMs(playback.durationMs), fontSize = 11.sp, color = Color(0xFFA8A298))
                    }

                    Spacer(Modifier.height(12.dp))

                    // Transport Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onToggleShuffle) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle",
                                tint = if (playback.shuffleEnabled) Color(0xFFD8C3A5) else Color(0xFF7A756D),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = onPrev) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color(0xFFF6F3EC), modifier = Modifier.size(30.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFD8C3A5))
                                .clickable(onClick = onTogglePlayPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (playback.isBuffering) {
                                CircularProgressIndicator(color = Color(0xFF0A0A0C), strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                            } else {
                                Icon(
                                    imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color(0xFF0A0A0C),
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                        IconButton(onClick = onNext) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color(0xFFF6F3EC), modifier = Modifier.size(30.dp))
                        }
                        IconButton(onClick = onCycleRepeat) {
                            Icon(
                                imageVector = if (playback.repeatMode == DesktopRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "Repeat",
                                tint = if (playback.repeatMode != DesktopRepeatMode.OFF) Color(0xFFD8C3A5) else Color(0xFF7A756D),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    if (!playback.errorMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = playback.errorMessage,
                            fontSize = 11.sp,
                            color = Color(0xFFE07A68),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Right Pane: Word-Synced Lyrics via :sharedUi's SyncedLyricsPanel!
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0x14FFFFFF))
                        .border(1.dp, Color(0x22E6D5B8), RoundedCornerShape(24.dp))
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        track == null -> {
                            Text("Play any song to follow word-synced lyrics.", fontSize = 15.sp, color = Color(0xFFA8A298))
                        }
                        lyrics.loading -> {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(color = Color(0xFFD8C3A5), strokeWidth = 2.5.dp)
                                Text("Searching word-synced lyrics…", fontSize = 13.sp, color = Color(0xFFA8A298))
                            }
                        }
                        lyrics.lines.isNotEmpty() -> {
                            SyncedLyricsPanel(
                                lines = lyrics.lines,
                                trackKey = track.videoId,
                                position = playbackPosition,
                                looking = false,
                                isPlaying = playback.isPlaying,
                                onSeekToLine = onSeek,
                                centerFocus = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        else -> {
                            Text(
                                text = lyrics.error ?: "No synced lyrics found for this track.",
                                fontSize = 15.sp,
                                color = Color(0xFFA8A298),
                            )
                        }
                    }
                }
            }
        }
    }
}
