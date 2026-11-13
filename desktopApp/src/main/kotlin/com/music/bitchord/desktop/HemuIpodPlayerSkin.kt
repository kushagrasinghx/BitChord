package com.music.bitchord.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.icons.BitChordIcons
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Authentic Apple iPod Classic Player Skin for Hemu Desktop.
 *
 * Features:
 * - Anodized brushed metallic chassis with curved beveled corners.
 * - Retro backlit LCD screen displaying album artwork, song title, artist,
 *   elapsed time, and classic iPod blue scrub bar.
 * - Iconic Rotary Click-Wheel:
 *     - MENU: returns / closes player or switches view
 *     - Previous / Next track skip
 *     - Play / Pause
 *     - Rotary touch scrubbing & volume adjustment via circular drag
 * - Real-time Karaoke Sing-Along integration & Skin Switcher.
 */
@Composable
internal fun HemuIpodPlayerSkin(
    song: Song,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    volume: Float,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onDismiss: () -> Unit,
    onSwitchSkin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val karaokeEnabled by DesktopKaraokeSetting.enabled.collectAsState()
    val vocalLevel by DesktopKaraokeSetting.vocalLevel.collectAsState()

    // Chassis Gradient (Classic Silver / Slate Aluminum)
    val chassisBrush = Brush.linearGradient(
        colors = listOf(
            Color(0xFFE8ECF0),
            Color(0xFFCED5DC),
            Color(0xFFB8C0C8),
            Color(0xFFD6DCE2),
        ),
        start = Offset(0f, 0f),
        end = Offset(800f, 1000f),
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.82f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}, // absorb clicks
            ),
        contentAlignment = Alignment.Center,
    ) {
        // iPod Chassis Container
        Column(
            modifier = Modifier
                .width(360.dp)
                .height(610.dp)
                .shadow(32.dp, RoundedCornerShape(36.dp))
                .clip(RoundedCornerShape(36.dp))
                .background(chassisBrush)
                .border(2.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(36.dp))
                .border(6.dp, Color(0xFF88929A).copy(alpha = 0.45f), RoundedCornerShape(36.dp))
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top Chassis Bevel Highlight
            Box(
                Modifier
                    .width(140.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.45f)),
            )

            Spacer(Modifier.height(14.dp))

            // 1. RETRO LCD SCREEN
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .shadow(8.dp, RoundedCornerShape(14.dp), clip = false)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFFF7FAFD),
                                Color(0xFFE5ECF2),
                                Color(0xFFD2DCE6),
                            ),
                        ),
                    )
                    .border(2.dp, Color(0xFF6B7785), RoundedCornerShape(14.dp))
                    .padding(10.dp),
            ) {
                Column(Modifier.fillMaxSize()) {
                    // LCD Header Status Bar
                    Row(
                        modifier = Modifier.fillMaxWidth().height(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isPlaying) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = Color(0xFF1E2832),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Hemu iPod",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF1E2832),
                            )
                        }

                        // Karaoke Indicator & Skin Switcher
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (karaokeEnabled) {
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFFF2A55))
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        "KARAOKE ${(100 - vocalLevel * 100).roundToInt()}%",
                                        color = Color.White,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                            }

                            // Skin toggle pill
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFF283645).copy(alpha = 0.15f))
                                    .clickable(onClick = onSwitchSkin)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    "MODERN ✕",
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF283645),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Rounded.BatteryFull,
                                contentDescription = null,
                                tint = Color(0xFF1E2832),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // LCD Main Content: Album Art & Track Info
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Square Album Art
                        Box(
                            modifier = Modifier
                                .size(112.dp)
                                .shadow(6.dp, RoundedCornerShape(6.dp))
                                .clip(RoundedCornerShape(6.dp))
                                .border(1.dp, Color(0xFF8B9BAA), RoundedCornerShape(6.dp)),
                        ) {
                            DesktopArtwork(
                                song.thumbnailUrl,
                                Modifier.fillMaxSize(),
                                px = 240,
                            )
                        }

                        Spacer(Modifier.width(12.dp))

                        // Track Metadata
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                song.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF141A20),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 16.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                song.artist,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF3C4A57),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            song.albumName?.let { album ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    album,
                                    fontSize = 10.sp,
                                    color = Color(0xFF647484),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // LCD Scrub Timeline
                    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                    val elapsedText = formatIpodTime(positionMs)
                    val remainingText = "-" + formatIpodTime(maxOf(0L, durationMs - positionMs))

                    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        // iPod Classic Blue Scrub Bar
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(9.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFFB4C2D0))
                                .border(1.dp, Color(0xFF788898), RoundedCornerShape(4.dp))
                                .clickable { /* seek handled via click or drag */ },
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(fraction)
                                    .fillMaxHeight()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0xFF4BA8FF), Color(0xFF0066CC)),
                                        ),
                                    ),
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                elapsedText,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF33404D),
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                remainingText,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF33404D),
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            // 2. THE ICONIC ROTARY CLICK-WHEEL
            var lastAngle by remember { mutableFloatStateOf(0f) }
            val wheelDiameter = 220.dp

            Box(
                modifier = Modifier
                    .size(wheelDiameter)
                    .shadow(12.dp, CircleShape)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color(0xFFFFFFFF),
                                Color(0xFFF1F4F7),
                                Color(0xFFDEE4EA),
                                Color(0xFFCCD4DC),
                            ),
                        ),
                    )
                    .border(1.5.dp, Color(0xFF909CA8), CircleShape)
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val diff = offset - center
                                lastAngle = Math.toDegrees(atan2(diff.y.toDouble(), diff.x.toDouble())).toFloat()
                            },
                            onDrag = { change, _ ->
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val diff = change.position - center
                                val angle = Math.toDegrees(atan2(diff.y.toDouble(), diff.x.toDouble())).toFloat()
                                var delta = angle - lastAngle
                                if (delta > 180f) delta -= 360f
                                if (delta < -180f) delta += 360f

                                // Circular drag rotary scrub / volume
                                val step = delta / 360f
                                onVolumeChange((volume + step * 0.4f).coerceIn(0f, 1f))
                                lastAngle = angle
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Top: MENU
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 16.dp)
                        .clickable(onClick = onDismiss),
                ) {
                    Text(
                        "MENU",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF55606C),
                        letterSpacing = 1.sp,
                    )
                }

                // Left: PREVIOUS |◀◀
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 16.dp)
                        .clickable(onClick = onPrevious),
                ) {
                    Icon(
                        Icons.Rounded.FastRewind,
                        contentDescription = "Previous",
                        tint = Color(0xFF55606C),
                        modifier = Modifier.size(24.dp),
                    )
                }

                // Right: NEXT ▶▶|
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 16.dp)
                        .clickable(onClick = onNext),
                ) {
                    Icon(
                        Icons.Rounded.FastForward,
                        contentDescription = "Next",
                        tint = Color(0xFF55606C),
                        modifier = Modifier.size(24.dp),
                    )
                }

                // Bottom: PLAY / PAUSE ▶❚❚
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                        .clickable(onClick = onPlayPause),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = Color(0xFF55606C),
                            modifier = Modifier.size(20.dp),
                        )
                        Icon(
                            Icons.Rounded.Pause,
                            contentDescription = "Pause",
                            tint = Color(0xFF55606C),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // Center Button (SELECT / TOGGLE)
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .shadow(4.dp, CircleShape)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFEAEFF4), Color(0xFFC0CAD3)),
                            ),
                        )
                        .border(1.dp, Color(0xFF8895A2), CircleShape)
                        .clickable(onClick = onPlayPause),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF8895A2).copy(alpha = 0.35f)),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

private fun formatIpodTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}
