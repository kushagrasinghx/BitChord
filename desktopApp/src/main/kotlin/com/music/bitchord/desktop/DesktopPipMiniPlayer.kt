package com.music.bitchord.desktop

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import hemu.desktopapp.generated.resources.Res
import hemu.desktopapp.generated.resources.logo_mark
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.painterResource
import java.awt.GraphicsEnvironment
import java.awt.Point
import kotlin.math.sin

/**
 * State holder for the Desktop Mini Floating PiP Player widget.
 */
internal object DesktopPipMiniPlayerState {
    val visible = MutableStateFlow(false)
    val alwaysOnTop = MutableStateFlow(true)

    fun show() {
        visible.value = true
    }

    fun hide() {
        visible.value = false
    }

    fun toggle() {
        visible.value = !visible.value
    }
}

/**
 * Secondary floating borderless PiP widget window that snaps to screen edges.
 */
@Composable
internal fun DesktopPipMiniPlayerWindow(
    song: Song?,
    isPlaying: Boolean,
    progress: Float,
    durationMs: Long,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onRestoreMainWindow: () -> Unit,
) {
    val windowState = rememberWindowState(
        width = 340.dp,
        height = 125.dp,
        position = WindowPosition(Alignment.BottomEnd),
    )
    val isPinned by DesktopPipMiniPlayerState.alwaysOnTop.collectAsState()

    Window(
        onCloseRequest = { DesktopPipMiniPlayerState.hide() },
        state = windowState,
        alwaysOnTop = isPinned,
        undecorated = true,
        transparent = true,
        resizable = false,
        title = "Hemu Mini Player",
    ) {
        val composeWindow = window
        var dragOffset by remember { mutableStateOf(Point(0, 0)) }

        val pipShape = RoundedCornerShape(16.dp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp)
                .clip(pipShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xF018181C),
                            Color(0xF50D0D10),
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.22f),
                            Color(0xFF00E5FF).copy(alpha = 0.35f),
                            Color.White.copy(alpha = 0.08f),
                        )
                    ),
                    shape = pipShape,
                )
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragOffset = Point(offset.x.toInt(), offset.y.toInt())
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val curLoc = composeWindow.location
                            var newX = curLoc.x + dragAmount.x.toInt()
                            var newY = curLoc.y + dragAmount.y.toInt()

                            // Snap to screen edges (left, right, top, bottom within 30px)
                            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment()
                                .defaultScreenDevice.defaultConfiguration.bounds
                            val snapMargin = 30
                            val edgePadding = 12

                            if (newX < bounds.x + snapMargin) {
                                newX = bounds.x + edgePadding
                            } else if (newX + composeWindow.width > bounds.x + bounds.width - snapMargin) {
                                newX = bounds.x + bounds.width - composeWindow.width - edgePadding
                            }

                            if (newY < bounds.y + snapMargin) {
                                newY = bounds.y + edgePadding
                            } else if (newY + composeWindow.height > bounds.y + bounds.height - snapMargin - 48) {
                                // 48px allowance for Windows Taskbar
                                newY = bounds.y + bounds.height - composeWindow.height - 48 - edgePadding
                            }

                            composeWindow.setLocation(newX, newY)
                        }
                    )
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                // Header: Logo mark, Snap indicator, Pin toggle, Close
                Row(
                    modifier = Modifier.fillMaxWidth().height(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(Res.drawable.logo_mark),
                        contentDescription = "Hemu",
                        modifier = Modifier
                            .height(18.dp)
                            .clickable { onRestoreMainWindow() },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "MINI",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF00E5FF),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF00E5FF).copy(alpha = 0.15f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    // Pin toggle
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable { DesktopPipMiniPlayerState.alwaysOnTop.value = !isPinned },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.PushPin,
                            contentDescription = if (isPinned) "Unpin" else "Pin on top",
                            tint = if (isPinned) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    // Close button
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable { DesktopPipMiniPlayerState.hide() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close Mini Player",
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Middle: Artwork + Song info + Transport buttons
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Artwork
                    DesktopArtwork(
                        url = song?.thumbnailUrl,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(0.5.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(8.dp))
                            .clickable { onRestoreMainWindow() },
                        px = 96,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = song?.title ?: "No Song Playing",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = song?.artist ?: "Hemu Music",
                            color = Color.White.copy(alpha = 0.60f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Transport controls
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onPrevious),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.FastRewind,
                                contentDescription = "Previous",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.15f))
                                .clickable(onClick = onPlayPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onNext),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.FastForward,
                                contentDescription = "Next",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Bottom: Animated Waveform Seekbar
                PipAnimatedWaveformSeekbar(
                    progress = progress,
                    isPlaying = isPlaying,
                    onSeekFraction = onSeekFraction,
                )
            }
        }
    }
}

/**
 * Animated Waveform Seekbar: draws rhythmic interactive waveform bars
 * that breathe dynamically when playing and support drag/click seeking.
 */
@Composable
private fun PipAnimatedWaveformSeekbar(
    progress: Float,
    isPlaying: Boolean,
    onSeekFraction: (Float) -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition()
    val pulsePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.28318f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        )
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDrag = { change, _ ->
                        change.consume()
                        val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeekFraction(fraction)
                    }
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                // Clicking is handled through pointer or click position
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barCount = 38
            val barSpacing = 2.dp.toPx()
            val totalSpacing = barSpacing * (barCount - 1)
            val barWidth = ((size.width - totalSpacing) / barCount).coerceAtLeast(1.5f)
            val centerY = size.height / 2f
            val maxBarHeight = size.height * 0.85f

            val playedBars = (progress.coerceIn(0f, 1f) * barCount).toInt()

            for (i in 0 until barCount) {
                val x = i * (barWidth + barSpacing)
                val isPlayed = i <= playedBars

                // Generate rhythmic dynamic waveform height
                val base = 0.35f + 0.45f * sin((i * 0.45f)).let { if (it < 0) -it else it }
                val modulation = if (isPlaying) 0.20f * sin(pulsePhase + i * 0.3f) else 0f
                val h = ((base + modulation).coerceIn(0.2f, 1.0f) * maxBarHeight)

                val barColor = if (isPlayed) {
                    Color(0xFF00E5FF)
                } else {
                    Color.White.copy(alpha = 0.20f)
                }

                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, centerY - h / 2f),
                    size = Size(barWidth, h),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
    }
}
