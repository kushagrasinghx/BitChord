package com.music.azmusic.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.azmusic.ui.rememberIsForeground
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.sin

/** Move the recorded layer, not a fullscreen blur's input, on every animation frame. */
@Composable
internal fun rememberPlayerBackdropMotion(running: Boolean, video: Boolean): Modifier {
    val foreground = rememberIsForeground()
    val reduceMotion by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val phase = remember { Animatable(0f) }
    val amplitude = animateFloatAsState(
        targetValue = if (reduceMotion) 0f else if (video) 0.022f else 0.010f,
        animationSpec = tween(if (reduceMotion) 0 else 1400),
        label = "playerBackdropAmplitude",
    )
    LaunchedEffect(running, foreground, reduceMotion) {
        // Leave phase where it was on pause/background; resume without a jump.
        if (!running || !foreground || reduceMotion) return@LaunchedEffect
        while (isActive) {
            phase.animateTo(phase.value + (2 * PI).toFloat(), tween(48_000, easing = LinearEasing))
        }
    }
    return Modifier.graphicsLayer {
        // Read animation state in the layer block so lyrics/controls don't recompose.
        val amount = amplitude.value
        val angle = phase.value
        // Overscan prevents translated edges from revealing the canvas underneath.
        scaleX = 1.06f
        scaleY = 1.06f
        translationX = playerBackdropDrift(angle, vertical = false) * size.width * amount
        translationY = playerBackdropDrift(angle, vertical = true) * size.height * amount * 0.6f
    }
}

/** Both axes close the same slow orbit; no positional jump at the loop boundary. */
internal fun playerBackdropDrift(phase: Float, vertical: Boolean): Float =
    sin(phase.toDouble() * if (vertical) 2.0 else 1.0).toFloat()
