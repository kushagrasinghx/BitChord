package com.music.bitchord.desktop

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The phone's player sheet, for a window: the shared player rises over the page
 * the way Android's full-screen bottom sheet brings it up, and goes back down
 * the same ways — a downward drag anywhere the player does not claim for
 * itself, a click on the handle it draws at the top, or Escape (which the
 * window routes through [com.music.bitchord.ui.player.PlayerBack] first, so the
 * lyrics or the queue close before the sheet does).
 *
 * Drawn inside the window rather than as Material's modal sheet: that one is a
 * focusable popup on the desktop, and would take the media keys and the
 * window's shortcuts away for as long as the player was up.
 */
@Composable
internal fun DesktopPlayerSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    dragToDismiss: Boolean = true,
    onOpenPip: (() -> Unit)? = null,
    content: @Composable BoxScope.(windowWidth: Dp, windowHeight: Dp) -> Unit,
) {
    // Mounted while it animates out, so the slide down is seen.
    val reduceAnimation by DesktopAppearanceSettings.reduceAnimation.collectAsState()
    var mounted by remember { mutableStateOf(visible) }
    if (visible) mounted = true
    if (!mounted) return

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowWidth = maxWidth
        val windowHeight = maxHeight
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
        val offset = remember { Animatable(1f) }
        var dragPosition by remember { mutableStateOf<Float?>(null) }

        LaunchedEffect(visible, reduceAnimation, dragToDismiss) {
            if (visible) {
                if (dragToDismiss && !reduceAnimation) offset.animateTo(0f, sheetSpring())
                else offset.snapTo(0f)
            } else {
                dragPosition?.let { offset.snapTo(it) }
                dragPosition = null
                if (dragToDismiss && !reduceAnimation) {
                    offset.animateTo(1f, tween(SHEET_CLOSE_MS, easing = FastOutSlowInEasing))
                } else {
                    offset.snapTo(1f)
                }
                mounted = false
            }
        }

        val dragState = rememberDraggableState { delta ->
            if (heightPx > 0f) {
                dragPosition = ((dragPosition ?: offset.value) + delta / heightPx).coerceIn(0f, 1f)
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val fraction = (dragPosition ?: offset.value).coerceIn(0f, 1f)
                    translationY = fraction * heightPx
                    if (dragToDismiss && !reduceAnimation) {
                        val scale = 1f - fraction * 0.055f
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        clip = fraction > 0f
                        shape = RoundedCornerShape((fraction * 34f).dp)
                    }
                }
                .draggable(
                    enabled = dragToDismiss && visible,
                    state = dragState,
                    orientation = Orientation.Vertical,
                    onDragStarted = {
                        offset.stop()
                        dragPosition = offset.value
                    },
                    onDragStopped = { velocity ->
                        val released = dragPosition ?: offset.value
                        offset.snapTo(released)
                        dragPosition = null
                        if (released > DISMISS_FRACTION || velocity > DISMISS_VELOCITY) {
                            onDismiss()
                        } else if (reduceAnimation) {
                            offset.snapTo(0f)
                        } else {
                            offset.animateTo(0f, sheetSpring(), initialVelocity = velocity / heightPx.coerceAtLeast(1f))
                        }
                    },
                ),
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.music.bitchord.ui.player.LocalCenteredLyrics provides true,
            ) { content(windowWidth, windowHeight) }
            val fullscreen by DesktopWindowMode.fullScreen.collectAsState()
            Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                DesktopToolbarButton(onClick = onDismiss, size = 32.dp) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Minimize player", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                if (onOpenPip != null) DesktopPipLauncher(onOpenPip, tint = Color.White)
                DesktopToolbarButton(onClick = { DesktopWindowMode.toggle() }, size = 32.dp) {
                    Icon(if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "Toggle fullscreen", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            // The handle the landscape player draws at its top edge, made to do
            // on a click what it promises for a drag.
            if (dragToDismiss) Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(HANDLE_HIT_WIDTH_FRACTION)
                    .height(HANDLE_HIT_HEIGHT)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
    }
}

private const val SHEET_CLOSE_MS = 280
private fun sheetSpring() = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
private const val DISMISS_FRACTION = 0.25f
private const val DISMISS_VELOCITY = 1_600f
private const val HANDLE_HIT_WIDTH_FRACTION = 0.2f
private val HANDLE_HIT_HEIGHT = 24.dp
