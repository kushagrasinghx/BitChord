package com.music.bitchord.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.player.PlayerPlatform

internal data class PlaylistDragCell(val key: String, val index: Int, val bounds: Rect)
internal data class PlaylistDragFrame(val size: IntSize, val cells: List<PlaylistDragCell>)

/** Both lazy layouts expose rest-slot geometry in the drag host's physical viewport pixels. */
internal class PlaylistDragViewport(
    val horizontal: Boolean,
    val rtl: Boolean,
    val measure: () -> PlaylistDragFrame,
    val keepScrollAnchor: (IntRange) -> Unit,
    val scroll: suspend (Float) -> Float,
)

private class LiftedPlaylist(val cell: PlaylistDragCell, val touchOrigin: Offset) {
    var touch by mutableStateOf(touchOrigin)
    var topLeft by mutableStateOf(cell.bounds.topLeft)
    var opacity by mutableFloatStateOf(1f)
    var rejectedTarget: String? = null
}

/** Pointer ownership and the lifted card live outside the lazy items that move or recycle. */
@Composable
internal fun PlaylistDragHost(
    session: LibraryPlaylistReorderSession?,
    viewport: PlaylistDragViewport,
    modifier: Modifier = Modifier,
    drawCard: @Composable (String, Modifier) -> Unit,
    content: @Composable (liftedKey: String?, scrollLocked: Boolean, animatePlacement: Boolean) -> Unit,
) {
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val reduceAnimation by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    val edgeZone = with(density) { 56.dp.toPx() }
    val maxSpeed = with(density) { 900.dp.toPx() }
    var lifted by remember(session, viewport) { mutableStateOf<LiftedPlaylist?>(null) }
    var edgeSpeed by remember(session, viewport) { mutableFloatStateOf(0f) }

    fun updateTarget(drag: LiftedPlaylist, draft: LibraryPlaylistReorderSession, frame: PlaylistDragFrame) {
        val center = drag.topLeft + (drag.cell.bounds.center - drag.cell.bounds.topLeft)
        val keys = draft.keys
        val from = keys.indexOf(drag.cell.key)
        if (from < 0) return
        val target = frame.cells.firstOrNull { cell ->
            // Ignore offsets from the measure before a swap; its key-index pairs are stale.
            cell.key != drag.cell.key && keys.getOrNull(cell.index) == cell.key &&
                cell.bounds.accepts(center, viewport.horizontal)
        }
        if (target == null) {
            drag.rejectedTarget = null
            return
        }
        if (target.key == drag.rejectedTarget) return
        if (draft.move(drag.cell.key, target.key)) {
            drag.rejectedTarget = null
            viewport.keepScrollAnchor(minOf(from, target.index)..maxOf(from, target.index))
            haptics.play(Haptic.Tick)
        } else {
            drag.rejectedTarget = target.key
        }
    }

    val input = if (session == null) Modifier else Modifier.pointerInput(session, viewport, edgeZone, maxSpeed) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (lifted != null) return@awaitEachGesture
            val cell = viewport.measure().cells.firstOrNull {
                down.position in it.bounds && session.keys.getOrNull(it.index) == it.key
            } ?: return@awaitEachGesture
            val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (hold.id != down.id || hold.position !in cell.bounds) return@awaitEachGesture
            val current = viewport.measure().cells.firstOrNull { it.key == cell.key && hold.position in it.bounds }
                ?: return@awaitEachGesture
            if (session.keys.getOrNull(current.index) != current.key || !session.canLift(current.key)) {
                return@awaitEachGesture
            }
            val original = session.keys
            val drag = LiftedPlaylist(current, hold.position)
            lifted = drag
            session.dragging = true
            haptics.play(Haptic.Select)
            var dropped = false
            try {
                val frame = viewport.measure()
                edgeSpeed = viewport.edgeVelocity(drag.touch, frame.size, edgeZone, maxSpeed)
                while (true) {
                    // Claim moves before the child scrollable's Main pass, even on the frame
                    // before userScrollEnabled has observed pickup. Synthesized cancels are consumed.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == hold.id } ?: break
                    if (change.isConsumed) break
                    change.consume()
                    // The carousel has one lane. Project before updating the overlay or hit tests.
                    val position = if (viewport.horizontal) {
                        Offset(change.position.x, drag.touchOrigin.y)
                    } else change.position
                    if (!viewport.horizontal || position != drag.touch) {
                        drag.touch = position
                        drag.topLeft = current.bounds.topLeft + (position - drag.touchOrigin)
                        val layout = viewport.measure()
                        updateTarget(drag, session, layout)
                        if (change.pressed) {
                            edgeSpeed = viewport.edgeVelocity(position, layout.size, edgeZone, maxSpeed)
                        }
                    }
                    if (!change.pressed) {
                        dropped = true
                        break
                    }
                }
            } finally {
                edgeSpeed = 0f
                if (dropped) {
                    if (session.finishDrop(original)) viewport.keepScrollAnchor(original.indices)
                } else if (session.keys != original) {
                    session.restore(original)
                    viewport.keepScrollAnchor(original.indices)
                }
                session.dragging = false
            }
        }
    }

    val drag = lifted
    val edgeScrolling = edgeSpeed != 0f
    LaunchedEffect(session, viewport, drag, edgeScrolling) {
        if (session == null || drag == null || !edgeScrolling) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (session.dragging && edgeSpeed != 0f) {
            val now = withFrameNanos { it }
            if (!session.dragging || edgeSpeed == 0f) break
            val seconds = ((now - last) / 1_000_000_000f).coerceAtMost(1f / 30f)
            last = now
            val consumed = viewport.scroll(edgeSpeed * seconds)
            if (!session.dragging) break
            if (consumed == 0f) {
                edgeSpeed = 0f
                break
            }
            updateTarget(drag, session, viewport.measure())
        }
    }
    val dragging = session?.dragging == true
    LaunchedEffect(session, viewport, drag, dragging) {
        if (session == null || drag == null || dragging) return@LaunchedEffect
        if (!reduceAnimation) {
            // Wait for a pending move or cancelled gesture's restored draft to be laid out.
            withFrameNanos { }
            val index = session.keys.indexOf(drag.cell.key)
            fun destination() = viewport.measure().cells.firstOrNull { it.key == drag.cell.key && it.index == index }
            val target = destination() ?: run {
                withFrameNanos { }
                destination()
            }
            val start = drag.topLeft
            Animatable(0f).animateTo(1f, tween(durationMillis = 180)) {
                if (target == null) drag.opacity = 1f - value
                else drag.topLeft = start + (target.bounds.topLeft - start) * value
            }
        }
        lifted = null
    }

    Box(modifier.then(input)) {
        content(drag?.cell?.key, drag != null, session != null && !reduceAnimation)
        if (drag != null) {
            val bounds = drag.cell.bounds
            val scale by animateFloatAsState(
                targetValue = if (dragging && !reduceAnimation) 1.045f else 1f,
                animationSpec = tween(durationMillis = 150),
                label = "playlist drag lift",
            )
            Box(
                Modifier.align(AbsoluteAlignment.TopLeft).zIndex(1f).graphicsLayer {
                    translationX = drag.topLeft.x
                    translationY = drag.topLeft.y
                    alpha = drag.opacity
                    scaleX = scale
                    scaleY = scale
                }.size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() }),
            ) {
                drawCard(drag.cell.key, Modifier)
            }
        }
    }
}

private fun Rect.accepts(center: Offset, horizontal: Boolean): Boolean {
    val insetX = width * 0.16f
    val insetY = if (horizontal) 0f else height * 0.16f
    return center.x in (left + insetX)..(right - insetX) && center.y in (top + insetY)..(bottom - insetY)
}

private fun PlaylistDragViewport.edgeVelocity(touch: Offset, size: IntSize, zone: Float, speed: Float): Float {
    val length = if (horizontal) size.width.toFloat() else size.height.toFloat()
    val at = if (horizontal) touch.x else touch.y
    val band = zone.coerceAtMost(length / 2f)
    if (band <= 0f) return 0f
    val near = ((band - at) / band).coerceIn(0f, 1f)
    val far = ((at - (length - band)) / band).coerceIn(0f, 1f)
    val physical = speed * (far * far - near * near)
    return if (horizontal && rtl) -physical else physical
}
