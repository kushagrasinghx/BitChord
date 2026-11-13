package com.music.bitchord.ui.audio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val GlassSpecularBorder = Brush.verticalGradient(
    listOf(Color(0x35FFFFFF), Color(0x10FFFFFF))
)
private val BentoBackdrop = Color(0x33121420)
private val DeckLeftGlow = Color(0xFF00E5FF)
private val DeckRightGlow = Color(0xFFE040FB)

/**
 * Cohesive Liquid Glass Bento UI panel for Split Earbud Dual-Audio.
 * Operates like Duo Music Player and SplitCloud: two separate tracks routed to Left and Right ears.
 * Each earbud deck is rendered as a clean, spacious, full-width card with no clutter.
 */
@Composable
fun HemuSplitAudioBentoCard(
    onPickSongLeft: () -> Unit = {},
    onPickSongRight: () -> Unit = {},
    onTogglePlayLeft: () -> Unit = { HemuSplitAudioManager.toggleLeftPlaying() },
    onTogglePlayRight: () -> Unit = { HemuSplitAudioManager.toggleRightPlaying() },
    onVolumeLeft: (Float) -> Unit = { HemuSplitAudioManager.setLeftVolume(it) },
    onVolumeRight: (Float) -> Unit = { HemuSplitAudioManager.setRightVolume(it) },
    modifier: Modifier = Modifier
) {
    val state by HemuSplitAudioManager.state.collectAsState()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .border(1.dp, GlassSpecularBorder, RoundedCornerShape(24.dp)),
        colors = CardDefaults.cardColors(containerColor = BentoBackdrop),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Bento Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.enabled) Color(0x3300E5FF) else Color(0x15FFFFFF)
                            )
                            .border(
                                1.dp,
                                if (state.enabled) DeckLeftGlow.copy(alpha = 0.5f) else Color(0x22FFFFFF),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Headphones,
                            contentDescription = "Earbuds",
                            tint = if (state.enabled) DeckLeftGlow else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Split Earbud Audio (Duo System)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (state.enabled) "Playing separate audio in Left & Right ears" else "Bluetooth & wired earphone audio splitter",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.enabled) DeckLeftGlow else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                }

                Switch(
                    checked = state.enabled,
                    onCheckedChange = { HemuSplitAudioManager.toggleEnabled() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DeckLeftGlow,
                        checkedTrackColor = Color(0x3300E5FF),
                        uncheckedThumbColor = Color(0x88FFFFFF),
                        uncheckedTrackColor = Color(0x18FFFFFF)
                    )
                )
            }

            AnimatedVisibility(
                visible = state.enabled,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Left Earbud Card (Full Width, Spacious)
                    EarbudDeckCard(
                        deck = state.leftDeck,
                        accentColor = DeckLeftGlow,
                        isLeft = true,
                        onPickSong = onPickSongLeft,
                        onVolumeChange = onVolumeLeft,
                        onTogglePlay = onTogglePlayLeft,
                        onToggleMute = { HemuSplitAudioManager.toggleLeftMute() }
                    )

                    // Right Earbud Card (Full Width, Spacious)
                    EarbudDeckCard(
                        deck = state.rightDeck,
                        accentColor = DeckRightGlow,
                        isLeft = false,
                        onPickSong = onPickSongRight,
                        onVolumeChange = onVolumeRight,
                        onTogglePlay = onTogglePlayRight,
                        onToggleMute = { HemuSplitAudioManager.toggleRightMute() }
                    )

                    // Bottom Control Bento Tile (Matrix tuning & Channel Swap)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(16.dp)),
                        color = Color(0x18FFFFFF),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Swap L <-> R Pill
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (state.swapped) Color(0x33E040FB) else Color(0x18FFFFFF))
                                    .border(
                                        1.dp,
                                        if (state.swapped) DeckRightGlow.copy(alpha = 0.5f) else Color(0x22FFFFFF),
                                        RoundedCornerShape(999.dp)
                                    )
                                    .clickable { HemuSplitAudioManager.swapChannels() }
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.SwapHoriz,
                                        contentDescription = "Swap Ears",
                                        tint = if (state.swapped) DeckRightGlow else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (state.swapped) "Swapped (R ⇄ L)" else "Swap Ears (L ⇄ R)",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }

                            // Volume Link Toggle Pill
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (state.volumeSync) Color(0x3300E5FF) else Color(0x18FFFFFF))
                                    .border(
                                        1.dp,
                                        if (state.volumeSync) DeckLeftGlow.copy(alpha = 0.5f) else Color(0x22FFFFFF),
                                        RoundedCornerShape(999.dp)
                                    )
                                    .clickable { HemuSplitAudioManager.setVolumeSync(!state.volumeSync) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (state.volumeSync) "Linked Volume: ON" else "Link Volumes",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (state.volumeSync) DeckLeftGlow else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EarbudDeckCard(
    deck: EarbudDeck,
    accentColor: Color,
    isLeft: Boolean,
    onPickSong: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .border(
                1.dp,
                accentColor.copy(alpha = if (deck.isPlaying && !deck.isMuted) 0.50f else 0.20f),
                RoundedCornerShape(20.dp)
            ),
        color = Color(0x221A2035),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Row: Deck Badge & Mute Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(accentColor.copy(alpha = 0.22f))
                            .border(1.dp, accentColor.copy(alpha = 0.50f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isLeft) "LEFT EARBUD (DECK A)" else "RIGHT EARBUD (DECK B)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Black,
                            color = accentColor,
                            letterSpacing = 1.sp
                        )
                    }

                    Text(
                        text = if (deck.isMuted) "Muted" else if (deck.isPlaying) "Playing" else "Paused",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (deck.isPlaying && !deck.isMuted) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        fontWeight = FontWeight.SemiBold
                    )
                }

                IconButton(
                    onClick = onToggleMute,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (deck.isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = "Mute",
                        tint = if (deck.isMuted) MaterialTheme.colorScheme.error else accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Track Information & Choose Song Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accentColor.copy(alpha = 0.18f))
                        .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = deck.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = deck.artist,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Choose Song Pill Button
                Button(
                    onClick = onPickSong,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor.copy(alpha = 0.25f),
                        contentColor = accentColor,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (deck.uriString != null) "Change" else "Choose Song",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Playback Controls & Volume Slider Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                IconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                ) {
                    Icon(
                        imageVector = if (deck.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = Color.Black,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isLeft) "Left Earbud Volume" else "Right Earbud Volume",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "${(deck.volume * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Black,
                            color = accentColor
                        )
                    }
                    Slider(
                        value = if (deck.isMuted) 0f else deck.volume,
                        onValueChange = onVolumeChange,
                        valueRange = 0f..1f,
                        enabled = !deck.isMuted,
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor,
                            inactiveTrackColor = Color(0x22FFFFFF)
                        )
                    )
                }
            }
        }
    }
}
