package com.music.bitchord.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Double-tap on the left half to rewind, on the right half to skip forward.
 *
 * Only takes taps nothing else wanted: a press a child has consumed, one that
 * moved past touch slop (a swipe or a drag), a long press and a second finger
 * are all left alone. Nothing is consumed unless [onSingleTap] is given, in
 * which case this node owns the single tap too and reports it once the
 * double-tap window has passed, so a double tap doesn't also fire it.
 */
@Composable
internal fun Modifier.doubleTapSeek(
    enabled: Boolean,
    onSingleTap: (() -> Unit)? = null,
    onDoubleTap: (forward: Boolean) -> Unit,
): Modifier {
    val currentDoubleTap = rememberUpdatedState(onDoubleTap)
    val currentSingleTap = rememberUpdatedState(onSingleTap)
    return pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            val firstUp = awaitPlainTap(first) ?: return@awaitEachGesture
            val singleTap = currentSingleTap.value
            if (singleTap != null) firstUp.consume()
            val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                awaitFirstDown(requireUnconsumed = false)
            }
            if (second == null) {
                singleTap?.invoke()
                return@awaitEachGesture
            }
            val secondUp = awaitPlainTap(second) ?: return@awaitEachGesture
            if (singleTap != null) secondUp.consume()
            val forward = second.position.x > size.width / 2f
            if (forward == (first.position.x > size.width / 2f)) {
                currentDoubleTap.value(forward)
            } else {
                singleTap?.invoke()
            }
        }
    }
}

/** The release of [down] if the press stayed a plain tap, else null. */
private suspend fun AwaitPointerEventScope.awaitPlainTap(down: PointerInputChange): PointerInputChange? {
    if (down.isConsumed) return null
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (change.isConsumed || event.changes.size > 1) return null
        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return null
        if (!change.pressed) {
            val held = change.uptimeMillis - down.uptimeMillis
            return change.takeIf { held < viewConfiguration.longPressTimeoutMillis }
        }
    }
}

/** What the "+5s" / "−5s" badge is showing. */
@Stable
internal class SeekFlashState {
    var forward by mutableStateOf(true)
        private set
    var seconds by mutableIntStateOf(0)
        private set
    var trigger by mutableIntStateOf(0)
        private set

    /** Skips in the same direction while the badge is up add together. */
    fun show(forward: Boolean, step: Int) {
        seconds = if (forward == this.forward) seconds + step else step
        this.forward = forward
        trigger++
    }

    fun clear() {
        seconds = 0
    }
}

/** Draws the badge on the side that was tapped. Takes no touches. */
@Composable
internal fun SeekFlash(state: SeekFlashState, modifier: Modifier = Modifier) {
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(state.trigger) {
        if (state.seconds == 0) return@LaunchedEffect
        alpha.snapTo(1f)
        scale.snapTo(0.8f)
        scale.animateTo(1f, tween(150))
        delay(SEEK_FLASH_HOLD_MS)
        alpha.animateTo(0f, tween(200))
        state.clear()
    }
    Box(modifier) {
        if (state.seconds > 0) {
            Text(
                text = if (state.forward) "+${state.seconds}s" else "\u2212${state.seconds}s",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(if (state.forward) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 32.dp)
                    .graphicsLayer {
                        this.alpha = alpha.value
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }
    }
}

private const val SEEK_FLASH_HOLD_MS = 600L
