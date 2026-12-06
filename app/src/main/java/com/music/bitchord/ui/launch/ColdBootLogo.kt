package com.music.bitchord.ui.launch

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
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
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
internal fun Modifier.coldBootLogoTarget(bounds: MutableState<Rect?>, motion: ColdBootMotion): Modifier =
    then(ColdBootLogoTargetElement(bounds)).graphicsLayer { alpha = if (motion.landed) 1f else 0f }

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

// StormMusic v0.02-beta LaunchIntroOverlay, using BitChord's existing painter and target slot.
@Composable
internal fun ColdBootLogoOverlay(
    targetBounds: MutableState<Rect?>,
    splashHandoff: ColdBootSplashHandoff,
    motion: ColdBootMotion,
    expectTarget: () -> Boolean,
    logoTint: Color,
    background: Color,
    blurEnabled: Boolean,
    withHomeRise: Boolean,
    onFinished: () -> Unit,
) {
    val nativeSplash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val startTint = if (nativeSplash) Color.White else logoTint
    val startBackground = if (nativeSplash) Color.Black else background
    var measuredOrigin by remember { mutableStateOf<Offset?>(null) }
    var flyingToLogo by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val host = LocalView.current
    val painter = painterResource(Res.drawable.ic_logo)
    val changesTint = startTint != logoTint
    val needsContrast = changesTint && background.luminance() > 0.5f
    val outline = remember { ColorFilter.tint(Color.Black) }
    val blurCache = remember { mutableMapOf<Int, BlurEffect>() }

    LaunchedEffect(motion) {
        coroutineScope {
            if (nativeSplash) launch { splashHandoff.awaitRemoval() }
            if (targetBounds.value == null && expectTarget()) {
                withTimeoutOrNull(2_500L) {
                    snapshotFlow { targetBounds.value != null }.first { it }
                }
            }
        }
        // Give the already laid-out Home its first draw before animating, as Storm does.
        withFrameNanos { }
        withFrameNanos { }
        flyingToLogo = targetBounds.value != null
        val duration = if (withHomeRise) ColdBootChoreography.TotalMillis else ColdBootChoreography.FlightMillis
        motion.time.animateTo(duration.toFloat(), tween(duration, easing = LinearEasing))
        onFinished()
    }

    // If a gesture scrolls the real header out of layout during takeoff, don't
    // redirect the moving mark to a made-up endpoint. Finish the Home reveal.
    LaunchedEffect(flyingToLogo) {
        if (flyingToLogo) {
            snapshotFlow { targetBounds.value }.first { it == null }
            if (!motion.landed) onFinished()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { measuredOrigin = it.positionInWindow() },
    ) {
        Spacer(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val flight = ColdBootChoreography.flight(motion.time.value)
                    val opacity = 1f - ColdBootChoreography.smoothstep(0.18f, 0.7f, flight)
                    if (opacity > 0f) drawRect(startBackground.copy(alpha = opacity))
                },
        )

        // The target is measured in physical window coordinates, even in RTL.
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            val measured = measuredOrigin
            val overlayOrigin = measured ?: Offset.Zero
            val windowWidth = constraints.maxWidth.toFloat()
            val windowHeight = constraints.maxHeight.toFloat()
            val start = splashHandoff.startBounds
            val startWidth = start?.width ?: with(density) { 92.dp.toPx() }
            val startHeight = start?.height ?: startWidth * LOGO_HEIGHT_RATIO
            val startCenterX = start?.center?.x?.minus(overlayOrigin.x) ?: windowWidth / 2f
            val startCenterY = start?.center?.y?.minus(overlayOrigin.y) ?: windowHeight / 2f
            val artWidth = minOf(startWidth, startHeight * LOGO_PAINTER_ASPECT)
            val artHeight = artWidth / LOGO_PAINTER_ASPECT

            // Fixed, padded layer for the vector and blur, transformed without
            // updating layout or reallocating the layer as the logo shrinks.
            Spacer(
                modifier = Modifier
                    .size(with(density) { artWidth.toDp() + 64.dp }, with(density) { artHeight.toDp() + 64.dp })
                    .graphicsLayer {
                        val millis = motion.time.value
                        val destination = if (flyingToLogo) targetBounds.value else null
                        val move = ColdBootChoreography.move(millis)
                        val endX = destination?.center?.x?.minus(overlayOrigin.x) ?: startCenterX
                        val endY = destination?.center?.y?.minus(overlayOrigin.y) ?: startCenterY
                        translationX = lerp(startCenterX, endX, move) - size.width / 2f
                        translationY = lerp(startCenterY, endY, move) - size.height / 2f
                        val endWidth = destination?.let { minOf(it.width, it.height * LOGO_PAINTER_ASPECT) }
                        val ratio = endWidth?.div(artWidth) ?: 0.6f
                        scaleX = ratio.pow(ColdBootChoreography.scale(millis))
                        scaleY = scaleX
                        val flight = ColdBootChoreography.flight(millis)
                        alpha = when {
                            motion.landed || (flyingToLogo && destination == null) -> 0f
                            destination != null -> 1f
                            else -> 1f - ColdBootChoreography.smoothstep(0.55f, 1f, flight)
                        }
                        val blur = (ColdBootChoreography.blur(flight) * 10.dp.toPx() * 2f).roundToInt()
                        renderEffect = if (blurEnabled && nativeSplash && destination != null && blur > 1) {
                            blurCache.getOrPut(blur) { BlurEffect(blur / 2f, blur / 2f, TileMode.Decal) }
                        } else {
                            null
                        }
                    }
                    .drawBehind {
                        val flight = if (changesTint) ColdBootChoreography.flight(motion.time.value) else 0f
                        val tintProgress = ColdBootChoreography.smoothstep(0.18f, 0.7f, flight)
                        val tint = if (startTint == Color.White && tintProgress == 0f) null
                        else ColorFilter.tint(lerpColor(startTint, logoTint, tintProgress))
                        val logoSize = Size(artWidth, artHeight)
                        translate((size.width - artWidth) / 2f, (size.height - artHeight) / 2f) {
                            if (needsContrast) {
                                // Preserve contrast as the black splash gives way to a light page.
                                val edgeAlpha = ColdBootChoreography.blur(flight) * 0.6f
                                val edge = 1.5.dp.toPx()
                                if (edgeAlpha > 0f) with(painter) {
                                    translate(-edge, 0f) { draw(logoSize, edgeAlpha, outline) }
                                    translate(edge, 0f) { draw(logoSize, edgeAlpha, outline) }
                                    translate(0f, -edge) { draw(logoSize, edgeAlpha, outline) }
                                    translate(0f, edge) { draw(logoSize, edgeAlpha, outline) }
                                }
                            }
                            with(painter) { draw(logoSize, colorFilter = tint) }
                        }
                        if (nativeSplash && (start == null || measured != null) && size.width > 0f && size.height > 0f) {
                            splashHandoff.onPoseDrawn(host, start)
                        }
                    },
            )
        }
    }
}

// The original BitChord vector's viewport is 730 × 484, not Storm's square.
private const val LOGO_HEIGHT_RATIO = 484f / 730f
private const val LOGO_PAINTER_ASPECT = 28f / 18f
