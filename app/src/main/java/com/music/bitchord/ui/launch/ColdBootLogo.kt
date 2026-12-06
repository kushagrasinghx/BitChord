package com.music.bitchord.ui.launch

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.ic_logo
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.graphics.lerp as lerpColor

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
    splashHandoff: ColdBootSplashHandoff,
    logoTint: Color,
    background: Color,
    onFinished: () -> Unit,
) {
    val nativeSplash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val entrance = remember { Animatable(if (nativeSplash) 1f else 0f) }
    val flight = remember { Animatable(0f) }
    val startTint = if (nativeSplash) Color.White else logoTint
    val startBackground = if (nativeSplash) Color.Black else background
    var measuredOrigin by remember { mutableStateOf<Offset?>(null) }
    val overlayOrigin = measuredOrigin ?: Offset.Zero
    var flyingToLogo by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val host = LocalView.current
    val painter = painterResource(Res.drawable.ic_logo)
    val needsContrast = startTint != logoTint
    val outline = remember { ColorFilter.tint(Color.Black) }

    LaunchedEffect(Unit) {
        if (nativeSplash) {
            if (!splashHandoff.reveal()) {
                onFinished()
                return@LaunchedEffect
            }
        } else {
            entrance.animateTo(1f, tween(durationMillis = 320, easing = FastOutSlowInEasing))
            delay(140)
        }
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
            .onGloballyPositioned { measuredOrigin = it.positionInWindow() },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - (flight.value / 0.72f).coerceIn(0f, 1f) }
                .background(startBackground),
        )

        // The target is measured in physical window coordinates, even in RTL.
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            val windowWidth = constraints.maxWidth.toFloat()
            val windowHeight = constraints.maxHeight.toFloat()
            val start = splashHandoff.startBounds
            val startWidth = start?.width ?: with(density) { 92.dp.toPx() }
            val startHeight = start?.height ?: startWidth * LOGO_HEIGHT_RATIO
            val startCenterX = start?.center?.x?.minus(overlayOrigin.x) ?: windowWidth / 2f
            val startCenterY = start?.center?.y?.minus(overlayOrigin.y) ?: windowHeight / 2f
            val endCenterX = destination?.center?.x?.minus(overlayOrigin.x) ?: startCenterX
            val endCenterY = destination?.center?.y?.minus(overlayOrigin.y) ?: startCenterY

            // Keep layout and the vector's drawing size fixed during the flight.
            // Read flight progress in the layer and draw phases, not layout.
            Image(
                painter = painter,
                contentDescription = null,
                modifier = Modifier
                    .size(with(density) { startWidth.toDp() }, with(density) { startHeight.toDp() })
                    .graphicsLayer {
                        val f = flight.value.coerceIn(0f, 1f)
                        val e = entrance.value.coerceIn(0f, 1f)
                        val width = lerp(startWidth, destination?.width ?: startWidth, f)
                        val height = lerp(startHeight, destination?.height ?: startHeight, f)
                        val centerX = lerp(startCenterX, endCenterX, f)
                        val centerY = lerp(startCenterY, endCenterY, f)
                        val scale = lerp(0.76f, 1f, e)
                        translationX = centerX - size.width / 2f
                        translationY = centerY - size.height / 2f
                        // The resting Icon uses Fit. Keep the drawing uniform
                        // even when its target slot and painter ratios differ.
                        val fitWidth = minOf(width, height * LOGO_PAINTER_ASPECT)
                        val baseFitWidth = minOf(size.width, size.height * LOGO_PAINTER_ASPECT)
                        val layerScale = if (baseFitWidth > 0f) fitWidth / baseFitWidth * scale else 1f
                        scaleX = layerScale
                        scaleY = layerScale
                        colorFilter = when {
                            !needsContrast && logoTint != Color.White -> ColorFilter.tint(logoTint)
                            else -> null
                        }
                        alpha = when {
                            destination != null -> e
                            flyingToLogo -> 0f // The destination left layout during flight.
                            else -> e * (1f - f)
                        }
                        val entranceBlur = (1f - e) * 14.dp.toPx()
                        val flightBlur = if (destination != null) sin(f * PI).toFloat() * 4.dp.toPx() else 0f
                        val blurPx = entranceBlur + flightBlur
                        renderEffect = if (blurPx > 0.5f && nativeSplash) {
                            // The layer now scales instead of remeasuring, so
                            // compensate to keep the original screen-space blur.
                            BlurEffect(blurPx / layerScale, blurPx / layerScale, TileMode.Decal)
                        } else {
                            null
                        }
                    }
                    .drawWithContent {
                        if (needsContrast) {
                            // The white native mark lands in a black Light-theme
                            // heading. Keep a dark edge while the page brightens,
                            // then remove it once the fill has become dark itself.
                            val f = flight.value.coerceIn(0f, 1f)
                            val tintProgress = ((f - 0.38f) / 0.40f).coerceIn(0f, 1f)
                            val outlineAlpha = minOf(
                                ((f - 0.16f) / 0.20f).coerceIn(0f, 1f),
                                ((0.95f - f) / 0.17f).coerceIn(0f, 1f),
                            )
                            val width = minOf(size.width, size.height * LOGO_PAINTER_ASPECT)
                            val height = width / LOGO_PAINTER_ASPECT
                            val logoSize = Size(width, height)
                            translate((size.width - width) / 2f, (size.height - height) / 2f) {
                                if (outlineAlpha > 0f) {
                                    val edge = 1.5.dp.toPx()
                                    with(painter) {
                                        translate(-edge, 0f) { draw(logoSize, outlineAlpha, outline) }
                                        translate(edge, 0f) { draw(logoSize, outlineAlpha, outline) }
                                        translate(0f, -edge) { draw(logoSize, outlineAlpha, outline) }
                                        translate(0f, edge) { draw(logoSize, outlineAlpha, outline) }
                                    }
                                }
                                val tint = if (tintProgress == 0f) null
                                else ColorFilter.tint(lerpColor(startTint, logoTint, tintProgress))
                                with(painter) { draw(logoSize, colorFilter = tint) }
                            }
                        } else {
                            drawContent()
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            start != null && measuredOrigin != null && size.width > 0f && size.height > 0f
                        ) {
                            splashHandoff.onPoseDrawn(host)
                        }
                    },
            )
        }
    }
}

// The original BitChord vector's viewport is 730 × 484, not Storm's square.
private const val LOGO_HEIGHT_RATIO = 484f / 730f
private const val LOGO_PAINTER_ASPECT = 28f / 18f
