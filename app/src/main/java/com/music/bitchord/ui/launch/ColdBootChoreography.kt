package com.music.bitchord.ui.launch

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext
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
    var millis by mutableFloatStateOf(0f)
        private set
    val landed get() = millis >= ColdBootChoreography.FlightMillis

    suspend fun play(durationMillis: Int) {
        val scale = coroutineContext[MotionDurationScale]
        val end = durationMillis.toFloat()
        var previous = withFrameNanos { it }
        while (millis < end) {
            withFrameNanos { now ->
                // Keep real cadence down to 30 fps, but don't charge a startup stall
                // to the flight or catch up by skipping the stagger on the next frame.
                val step = ((now - previous) / 1_000_000f).coerceAtMost(1_000f / 30f)
                previous = now
                val factor = scale?.scaleFactor ?: 1f
                millis = if (factor == 0f) end else minOf(end, millis + step / factor)
            }
        }
    }

    fun rise(order: Int, distance: Dp = 56.dp): Modifier = Modifier.graphicsLayer {
        val reveal = ColdBootChoreography.rise(millis, order)
        alpha = reveal
        translationY = (1f - reveal) * distance.toPx()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
