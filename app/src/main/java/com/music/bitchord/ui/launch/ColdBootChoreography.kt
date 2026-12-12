package com.music.bitchord.ui.launch

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Native splash ownership is independent of whether Compose runs the intro. */
internal class ColdBootSplashExit {
    private val gone = CompletableDeferred<Unit>()
    var released = false
        private set

    fun release(remove: () -> Unit) {
        if (released) return
        released = true
        try {
            remove()
        } finally {
            gone.complete(Unit)
        }
    }

    suspend fun awaitRemoval(removeOnTimeout: () -> Unit) {
        if (withTimeoutOrNull(1_500L) { gone.await() } == null) release(removeOnTimeout)
    }
}

// StormMusic v0.02-beta (4bf8069), LaunchIntro.kt: motion and Home rise curves.
internal object ColdBootChoreography {
    const val FlightMillis = 660
    private const val RiseDelayMillis = 80
    private const val RiseMillis = 520
    private const val RiseStaggerMillis = 50
    private const val LastRiseOrder = 3
    const val TotalMillis = RiseDelayMillis + RiseMillis + RiseStaggerMillis * LastRiseOrder

    private val MoveEasing = CubicBezierEasing(0.55f, 0f, 0.1f, 1f)
    private val ScaleEasing = CubicBezierEasing(0.45f, 0f, 0.1f, 1f)
    private val RiseEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun flight(millis: Float) = (millis / FlightMillis).coerceIn(0f, 1f)
    fun move(millis: Float) = MoveEasing.transform(flight(millis))
    fun scale(millis: Float) = ScaleEasing.transform(flight(millis))

    fun rise(millis: Float, order: Int): Float {
        val elapsed = millis - RiseDelayMillis - order * RiseStaggerMillis
        return RiseEasing.transform((elapsed / RiseMillis).coerceIn(0f, 1f))
    }

    fun smoothstep(from: Float, to: Float, x: Float): Float {
        val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun blur(flight: Float): Float {
        val t = ((flight - 0.04f) / 0.76f).coerceIn(0f, 1f)
        if (t == 0f || t == 1f) return 0f
        val s = sin(PI.toFloat() * t)
        return s * s
    }
}

@Stable
internal class ColdBootMotion {
    val time = Animatable(0f)
    val landed get() = time.value >= ColdBootChoreography.FlightMillis

    fun rise(order: Int, distance: Dp = 56.dp): Modifier = Modifier.graphicsLayer {
        val reveal = ColdBootChoreography.rise(time.value, order)
        alpha = reveal
        translationY = (1f - reveal) * distance.toPx()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
