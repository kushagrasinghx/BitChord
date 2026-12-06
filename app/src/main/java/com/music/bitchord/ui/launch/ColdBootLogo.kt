package com.music.bitchord.ui.launch

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.ic_logo
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource

/** A single instance in MainActivity's companion is shared by all activity instances. */
internal class ColdBootLogoGate {
    private var claimed = false

    // Activity creation calls this on the main thread, never from composition.
    fun claim(): Boolean {
        if (claimed) return false
        claimed = true
        return true
    }
}

/** Measure the existing logo before hiding its drawing, without changing its slot. */
internal fun Modifier.coldBootLogoTarget(bounds: MutableState<Rect?>): Modifier =
    then(ColdBootLogoTargetElement(bounds)).graphicsLayer { alpha = 0f }

private data class ColdBootLogoTargetElement(val bounds: MutableState<Rect?>) :
    ModifierNodeElement<ColdBootLogoTargetNode>() {
    override fun create() = ColdBootLogoTargetNode(bounds)

    override fun update(node: ColdBootLogoTargetNode) {
        node.bounds = bounds
    }
}

private class ColdBootLogoTargetNode(var bounds: MutableState<Rect?>) :
    Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val unclipped = coordinates.boundsInWindow(clipBounds = false)
        val visible = coordinates.boundsInWindow(clipBounds = true)
        bounds.value = unclipped.takeIf { it == visible && it.width > 4f && it.height > 4f }
    }

    override fun onDetach() {
        bounds.value = null
    }
}

// Motion ported from StormMusic's StormBootLogoOverlay (nimalanrao, c34d8535).
@Composable
internal fun ColdBootLogoOverlay(
    targetBounds: State<Rect?>,
    logoTint: Color,
    background: Color,
    onFinished: () -> Unit,
) {
    val entrance = remember { Animatable(0f) }
    val flight = remember { Animatable(0f) }
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
    var flyingToLogo by remember { mutableStateOf(false) }
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        entrance.animateTo(1f, tween(durationMillis = 320, easing = FastOutSlowInEasing))
        delay(140)
        // A restored scroll position can leave no heading to fly into. Keep it
        // untouched and dissolve the mark in place instead of faking a target.
        flyingToLogo = targetBounds.value != null
        flight.animateTo(
            1f,
            tween(durationMillis = 560, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
        )
        onFinished()
    }

    val destination = targetBounds.value.takeIf { flyingToLogo }
    LaunchedEffect(flyingToLogo, destination != null) {
        if (flyingToLogo && destination == null) onFinished()
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOrigin = it.positionInWindow() },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - (flight.value / 0.72f).coerceIn(0f, 1f) }
                .background(background),
        )

        // The target is measured in physical window coordinates, even in RTL.
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            val windowWidth = constraints.maxWidth.toFloat()
            val windowHeight = constraints.maxHeight.toFloat()
            val startWidth = with(density) { 92.dp.toPx() }
            val startHeight = startWidth * LOGO_HEIGHT_RATIO
            val startCenterX = windowWidth / 2f
            val startCenterY = windowHeight / 2f
            val endCenterX = destination?.center?.x?.minus(overlayOrigin.x) ?: startCenterX
            val endCenterY = destination?.center?.y?.minus(overlayOrigin.y) ?: startCenterY

            val f = flight.value.coerceIn(0f, 1f)
            val e = entrance.value.coerceIn(0f, 1f)
            val width = lerp(startWidth, destination?.width ?: startWidth, f)
            val height = lerp(startHeight, destination?.height ?: startHeight, f)
            val centerX = lerp(startCenterX, endCenterX, f)
            val centerY = lerp(startCenterY, endCenterY, f)
            val scale = lerp(0.76f, 1f, e)
            val blurPx = with(density) {
                val entranceBlur = (1f - e) * 14.dp.toPx()
                val flightBlur = if (destination != null) sin(f * PI).toFloat() * 4.dp.toPx() else 0f
                entranceBlur + flightBlur
            }

            Icon(
                painter = painterResource(Res.drawable.ic_logo),
                contentDescription = null,
                tint = logoTint,
                modifier = Modifier
                    .size(with(density) { width.toDp() }, with(density) { height.toDp() })
                    .graphicsLayer {
                        // Size is rounded to layout pixels; keep that same box centered.
                        translationX = centerX - size.width / 2f
                        translationY = centerY - size.height / 2f
                        scaleX = scale
                        scaleY = scale
                        alpha = when {
                            destination != null -> e
                            flyingToLogo -> 0f // The destination left layout during flight.
                            else -> e * (1f - f)
                        }
                        renderEffect = if (blurPx > 0.5f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            BlurEffect(blurPx, blurPx, TileMode.Decal)
                        } else {
                            null
                        }
                    },
            )
        }
    }
}

// The original BitChord vector's viewport is 730 × 484, not Storm's square.
private const val LOGO_HEIGHT_RATIO = 484f / 730f
