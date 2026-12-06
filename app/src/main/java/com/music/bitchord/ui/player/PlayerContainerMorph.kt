/*
 * Container, layer and spring choreography adapted from StormMusic's
 * ConvxPlayerMorph.kt (nimalanrao/StormMusic, c34d85351d14b39597ad3607035e3a4fd800fa94),
 * itself adapted from Convx. GPL-3.0; see LICENSE.
 */
package com.music.bitchord.ui.player

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.view.RoundedCorner
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.ui.components.MiniPlayerPull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.tanh

private const val MINI_FADE_END = 0.3f
private const val LAYER_HANDOFF = 0.2f
private const val PAGE_APPEAR_START = 0.1f
private const val PAGE_APPEAR_END = 0.6f
private const val FLING_THRESHOLD_PX = 250f
private const val FLING_DECELERATION = 0.998f
private const val SHEET_STIFFNESS = 380f
private const val COLLAPSE_DAMPING = 0.90f
private const val PREDICTIVE_BACK_TRAVEL = 0.35f
private const val SCREEN_CORNER_BAND = 0.02f

@Composable
internal fun rememberPlayerContainerMorph(): PlayerContainerMorph {
    val scope = rememberCoroutineScope()
    val expandedLayer = rememberGraphicsLayer()
    return remember(scope, expandedLayer) { PlayerContainerMorph(scope, expandedLayer) }
}

/** Owns the presentation only; playback state and renderers stay in the existing player. */
@Stable
internal class PlayerContainerMorph(
    private val scope: CoroutineScope,
    private val expandedLayer: GraphicsLayer,
) : MiniPlayerPull {
    private val position = Animatable(0f).apply { updateBounds(lowerBound = 0f) }
    private val landing = Animatable(0f)
    private var landingActive by mutableStateOf(false)
    private var dragOwner by mutableStateOf<DragOwner?>(null)
    private var gestureToken by mutableStateOf<Any?>(null)
    private var settle: Job? = null
    private var backAllowed = false
    private var revision = 0L
    private var travelPx = 0f
    private var threshold = 0.001f
    private var expandingFrom by mutableStateOf<MiniPose?>(null)
    private var targetOpen by mutableStateOf(false)
    private var enabled by mutableStateOf(true)
    private var expandedReady by mutableStateOf(false)
    private val minis = mutableStateOf<List<MiniCapture>>(emptyList())
    private var pageCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    private var preferInline by mutableStateOf<() -> Boolean>({ false })

    val progress: Float get() = position.value.coerceIn(0f, 1f)
    // At either endpoint or when the input owner changes; do not recompose the app per frame.
    val shown by derivedStateOf { targetOpen || progress > 0f || dragOwner != null }
    val drawSheet by derivedStateOf { shown || landingActive }
    val miniOwnsInput by derivedStateOf {
        dragOwner == DragOwner.Mini || (dragOwner == null && !targetOpen && progress <= LAYER_HANDOFF)
    }
    private val expanded by derivedStateOf { progress >= 1f }
    val blocksPageInput by derivedStateOf { (shown && !miniOwnsInput) || expanded }

    private val backCallback = object : OnBackPressedCallback(false) {
        private var gesture: BackGesture? = null

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            gesture = BackGesture(revision)
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val current = gesture ?: return
            if (!isEnabled || current.revision != revision) return
            if (current.previewStart == null && targetOpen && progress > 0f && dragOwner == null) {
                current.previewStart = progress
                beginDrag(DragOwner.Back)
            }
            val start = current.previewStart ?: return
            val f = backEvent.progress.coerceIn(0f, 1f)
            snapPosition(start * (1f - PREDICTIVE_BACK_TRAVEL * (1f - (1f - f) * (1f - f))))
        }

        override fun handleOnBackPressed() {
            val current = gesture
            gesture = null
            if (isEnabled && (current == null || current.revision == revision)) close()
        }

        override fun handleOnBackCancelled() {
            val current = gesture
            gesture = null
            if (current?.revision == revision && dragOwner == DragOwner.Back) settleTo(open = targetOpen)
        }
    }

    @Composable
    fun HandleBack(allowed: Boolean) {
        val dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
        val lifecycle = LocalLifecycleOwner.current
        DisposableEffect(dispatcher, lifecycle) {
            dispatcher.addCallback(lifecycle, backCallback)
            onDispose { backCallback.remove() }
        }
        SideEffect {
            if (backAllowed && !allowed) {
                backAllowed = false
                if (dragOwner == DragOwner.Back) settleTo(open = targetOpen)
                else revision++
            }
            backAllowed = allowed
            updateBackCallback()
        }
    }

    private fun updateBackCallback() {
        // Match enablement to the input mutation, not the next Compose frame.
        val shouldHandleBack = enabled && backAllowed && shown
        if (backCallback.isEnabled != shouldHandleBack) backCallback.isEnabled = shouldHandleBack
    }

    fun configure(reduceMotion: Boolean, heightPx: Float, visibilityThresholdPx: Float, isInline: () -> Boolean) {
        travelPx = heightPx
        if (heightPx > 0f) threshold = visibilityThresholdPx / heightPx
        preferInline = isInline
        if (enabled == !reduceMotion) return
        enabled = !reduceMotion
        snap(open = targetOpen)
    }

    fun openFromMini() {
        if (targetOpen && dragOwner == null) return
        if (enabled) settleTo(open = true, captureStart = true) else snap(open = true)
    }

    fun openDirectly() = snap(open = true)

    fun close() {
        if (!shown || (!targetOpen && dragOwner == null)) return
        if (enabled) settleTo(open = false) else snap(open = false)
    }

    fun reset() {
        snap(open = false)
    }

    private fun snap(open: Boolean) {
        revision++
        dragOwner = null
        gestureToken = null
        targetOpen = open
        landingActive = false
        expandingFrom = null
        updateBackCallback()
        snapPosition(if (open) 1f else 0f)
    }

    override fun startPull(delta: Float): MiniPlayerPull.Gesture? {
        if (!enabled || travelPx <= 0f || delta >= 0f || !miniOwnsInput || dragOwner != null) return null
        val token = beginDrag(DragOwner.Mini)
        move(delta, token)
        return object : MiniPlayerPull.Gesture {
            override val isActive: Boolean get() = gestureToken === token
            override fun drag(delta: Float) = move(delta, token)
            override fun finish(velocity: Float?) = finishDrag(token, velocity)
        }
    }

    private fun beginDrag(owner: DragOwner): Any {
        if (owner != DragOwner.Back) revision++
        settle?.cancel()
        landingActive = false
        if (owner == DragOwner.Mini) expandingFrom = miniPose()
        dragOwner = owner
        updateBackCallback()
        return Any().also { gestureToken = it }
    }

    private fun move(delta: Float, token: Any) {
        if (gestureToken !== token || travelPx <= 0f) return
        val next = (progress - delta / travelPx).coerceIn(0f, 1f)
        snapPosition(next)
    }

    private fun snapPosition(value: Float) {
        settle?.cancel()
        settle = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            position.snapTo(value)
            updateBackCallback()
        }
    }

    private fun finishDrag(token: Any, velocity: Float?) {
        if (gestureToken !== token) return
        if (velocity == null) {
            settleTo(open = targetOpen, velocity = 0f)
            return
        }
        val upward = -velocity
        val projected = progress * travelPx + (upward / 1000f) * FLING_DECELERATION / (1f - FLING_DECELERATION)
        val halfway = travelPx / 2f
        val open = when {
            upward > FLING_THRESHOLD_PX -> true
            upward < -FLING_THRESHOLD_PX -> false
            else -> projected > halfway || (projected == halfway && upward > 0f)
        }
        val initialVelocity = if (travelPx > 0f && abs(upward) > FLING_THRESHOLD_PX) upward / travelPx else 0f
        settleTo(open, initialVelocity)
    }

    private fun settleTo(open: Boolean, velocity: Float? = null, captureStart: Boolean = false) {
        revision++
        val incoming = velocity ?: position.velocity
        settle?.cancel()
        landingActive = false
        if (captureStart && progress == 0f) expandingFrom = miniPose()
        dragOwner = null
        gestureToken = null
        targetOpen = open
        updateBackCallback()
        settle = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Unlike StormMusic, don't keep a hidden full player (and its video surfaces) mounted.
            // Give a first tap from the pill a recorded frame before starting the spring.
            if (open && progress == 0f && expandingFrom != null) {
                withTimeoutOrNull(300L) { snapshotFlow { expandedReady }.first { it } }
            }
            val result = position.animateTo(
                targetValue = if (open) 1f else 0f,
                animationSpec = spring(
                    dampingRatio = if (!open && miniPose() != null) COLLAPSE_DAMPING else Spring.DampingRatioNoBouncy,
                    stiffness = SHEET_STIFFNESS,
                    visibilityThreshold = threshold,
                ),
                initialVelocity = incoming,
            ) { if (!open && value > 0f && expandedReady && !landingActive) landingActive = miniPose() != null }
            updateBackCallback()
            expandingFrom = null
            val impact = result.endState.velocity
            if (!open && landingActive && result.endReason == AnimationEndReason.BoundReached && impact < 0f) {
                landing.snapTo(0f)
                landing.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 280f), initialVelocity = impact)
            }
            landingActive = false
        }
    }

    fun recordPageCoordinates(coordinates: LayoutCoordinates) {
        pageCoordinates = coordinates
    }

    internal fun attach(capture: MiniCapture) {
        minis.value += capture
    }

    internal fun detach(capture: MiniCapture) {
        minis.value -= capture
    }

    private fun miniPose(): MiniPose? {
        val page = pageCoordinates?.takeIf { it.isAttached } ?: return null
        val inline = preferInline()
        val captures = minis.value
        fun MiniCapture.canDraw() = ready && !surface.isReleased && !content.isReleased && coordinates?.isAttached == true
        val capture = captures.lastOrNull { it.inline == inline && it.canDraw() }
            ?: captures.lastOrNull { it.canDraw() } ?: return null
        val coordinates = capture.coordinates?.takeIf { it.isAttached } ?: return null
        // The page has its own depth transform. Use its local space, so that the pill's
        // endpoints do not move with that transform. The page and player cover the same Box.
        val bounds = page.localBoundingBoxOf(coordinates, clipBounds = false)
        if (bounds.isEmpty || !bounds.width.isFinite() || !bounds.height.isFinite()) return null
        val title = capture.title?.takeIf { it.isAttached }?.let {
            coordinates.localBoundingBoxOf(it, clipBounds = false)
        }
        return MiniPose(capture, bounds, title)
    }

    private fun overlayPose(): MiniPose? {
        if (!enabled) return null
        val p = progress
        if (p == 0f && landingActive) return miniPose()
        if (p <= 0f || p >= 1f || !expandedReady) return null
        // A pull and the resulting settle use the same anchor, even while the bar lifts.
        return expandingFrom?.takeIf { !it.capture.content.isReleased && !it.capture.surface.isReleased }
            ?: miniPose()
    }

    internal fun drawMiniInPlace(): Boolean = overlayPose() == null

    @Composable
    fun Sheet(content: @Composable BoxScope.() -> Unit) {
        val corner = screenCornerRadius()
        val fullControlsAvailable = expanded && dragOwner == null
        if (shown) {
            DisposableEffect(Unit) { onDispose { expandedReady = false } }
            val cornerExpansion = remember { Animatable(if (expanded) 1f else 0f) }
            LaunchedEffect(expanded) {
                cornerExpansion.animateTo(if (expanded) 1f else 0f, spring(dampingRatio = 1f, stiffness = 550f))
            }
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val p = progress
                        val hasOverlay = overlayPose() != null
                        // Without a captured flight, move the sheet itself like StormMusic.
                        // During a mini-owned flight, park its live input offscreen instead.
                        translationY = when {
                            p >= 1f -> 0f
                            !hasOverlay -> size.height * (1f - p)
                            miniOwnsInput -> size.height
                            else -> 0f
                        }
                        val cornerBand = ((p - (1f - SCREEN_CORNER_BAND)) / SCREEN_CORNER_BAND).coerceIn(0f, 1f)
                        val radius = lerp(16.dp.toPx(), corner.toPx(), p) * (1f - cornerExpansion.value * cornerBand)
                        if (!hasOverlay && p > 0f && radius > 0.5f) {
                            shape = RoundedCornerShape(topStart = radius.toDp(), topEnd = radius.toDp())
                            clip = true
                        }
                    }
                    .then(if (!miniOwnsInput) fullDrag() else Modifier)
                    .then(if (fullControlsAvailable) Modifier else Modifier.clearAndSetSemantics {})
                    .drawWithContent {
                        expandedLayer.record { this@drawWithContent.drawContent() }
                        if (!expandedReady) expandedReady = expandedLayer.size.width > 0 && expandedLayer.size.height > 0
                        if (overlayPose() == null && progress > 0f) {
                            expandedLayer.alpha = 1f
                            drawLayer(expandedLayer)
                        }
                    },
                content = content,
            )
        }
        // The flight is draw-only. Existing drags keep their hit path, but a new press
        // must not reach an invisible control at the expanded player's resting location.
        val inputShield = if (blocksPageInput && !fullControlsAvailable) Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                down.consume()
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
            }
        } else Modifier
        Spacer(Modifier.fillMaxSize().then(inputShield).drawWithCache {
            val path = Path()
            onDrawBehind {
                val pose = overlayPose() ?: return@onDrawBehind
                val p = progress
                val mini = pose.bounds
                val travel = mini.center.y - size.height / 2f
                val maxDip = 6.dp.toPx()
                val dip = if (p == 0f && maxDip > 0f) maxDip * tanh(-landing.value.coerceAtMost(0f) * travel / maxDip) else 0f
                val box = if (p == 0f) {
                    val squash = if (maxDip > 0f) (dip / maxDip).coerceIn(-1f, 1f) else 0f
                    val width = mini.width * (1f + 0.015f * squash)
                    val height = mini.height * (1f - 0.04f * squash)
                    Rect(mini.center.x - width / 2f, mini.bottom + dip - height, mini.center.x + width / 2f, mini.bottom + dip)
                } else {
                    Rect(lerp(mini.left, 0f, p), lerp(mini.top, 0f, p), lerp(mini.right, size.width, p), lerp(mini.bottom, size.height, p))
                }
                val radius = if (p == 0f) box.height / 2f else lerp(mini.height / 2f, corner.toPx(), p)
                path.reset()
                path.addRoundRect(RoundRect(box, CornerRadius(radius, radius)))
                val background = cubic((p / LAYER_HANDOFF).coerceIn(0f, 1f))
                clipPath(path) {
                    translate(left = box.left, top = box.top) {
                        if (p < MINI_FADE_END) drawMini(pose, box, p, 1f - background)
                        if (p > 0f) {
                            drawRect(color = Color(0xFF0A0A0A), size = box.size, alpha = background)
                            val page = cubic(((p - PAGE_APPEAR_START) / (PAGE_APPEAR_END - PAGE_APPEAR_START)).coerceIn(0f, 1f))
                            expandedLayer.alpha = maxOf(background, page)
                            val pageScale = box.width / size.width
                            scale(pageScale, pivot = Offset.Zero) { drawLayer(expandedLayer) }
                        }
                    }
                }
            }
        })
    }

    private fun fullDrag() = Modifier.pointerInput(this) {
        val tracker = VelocityTracker()
        var token: Any? = null
        fun finish(velocity: Float?) {
            token?.let { finishDrag(it, velocity) }
            token = null
            tracker.resetTracking()
        }
        try {
            detectVerticalDragGestures(
                onDragStart = { if (expanded && dragOwner == null) token = beginDrag(DragOwner.Full) },
                onVerticalDrag = { change, amount ->
                    tracker.addPointerInputChange(change)
                    token?.let { move(amount, it) }
                },
                onDragCancel = { finish(null) },
                onDragEnd = { finish(tracker.calculateVelocity().y) },
            )
        } finally {
            finish(null)
        }
    }

    private enum class DragOwner { Mini, Full, Back }
    private class BackGesture(val revision: Long, var previewStart: Float? = null)
    private data class MiniPose(val capture: MiniCapture, val bounds: Rect, val title: Rect?)

    private fun DrawScope.drawMini(pose: MiniPose, box: Rect, progress: Float, surfaceAlpha: Float) {
        val mini = pose.bounds
        val surface = pose.capture.surface
        val content = pose.capture.content
        if (surfaceAlpha > 0f && surface.size.width > 0 && surface.size.height > 0) {
            surface.alpha = surfaceAlpha
            scale(box.width / surface.size.width, box.height / surface.size.height, Offset.Zero) { drawLayer(surface) }
        }
        if (progress >= MINI_FADE_END || content.size.width <= 0 || content.size.height <= 0) return
        content.alpha = cubic(1f - (progress / MINI_FADE_END).coerceIn(0f, 1f))
        if (progress == 0f) {
            scale(box.width / content.size.width, box.height / content.size.height, Offset.Zero) { drawLayer(content) }
            return
        }
        val sx = mini.width / content.size.width
        val sy = mini.height / content.size.height
        val title = pose.title
        fun DrawScope.drawAt(x: Float) = translate(left = x) {
            scale(sx, sy, Offset.Zero) { drawLayer(content) }
        }
        if (title == null || title.isEmpty) {
            drawAt(0f)
        } else {
            val left = mini.left - box.left
            val right = mini.right - box.right
            val split = (if (layoutDirection == LayoutDirection.Ltr) title.right else title.left) * sx
            clipRect(right = left + split) { drawAt(left) }
            clipRect(left = split - right) { drawAt(-right) }
        }
    }
}

private fun cubic(fraction: Float): Float = fraction * fraction * fraction

@Composable
internal fun rememberMiniMorphCapture(morph: PlayerContainerMorph?, inline: Boolean = false): MiniCapture? {
    if (morph == null) return null
    val surface = rememberGraphicsLayer()
    val content = rememberGraphicsLayer()
    val capture = remember(morph, surface, content, inline) { MiniCapture(morph, inline, surface, content) }
    DisposableEffect(capture) {
        morph.attach(capture)
        onDispose { morph.detach(capture) }
    }
    return capture
}

/** Each glass density has its own layers; a departing accessory cannot replace the incoming frame. */
@Stable
internal class MiniCapture(
    private val morph: PlayerContainerMorph,
    val inline: Boolean,
    val surface: GraphicsLayer,
    val content: GraphicsLayer,
) {
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)
        private set
    var title by mutableStateOf<LayoutCoordinates?>(null)
        private set
    var ready by mutableStateOf(false)
        private set

    fun surfaceModifier(): Modifier = Modifier.onGloballyPositioned { coordinates = it }.drawWithContent {
        surface.record { this@drawWithContent.drawContent() }
        if (morph.drawMiniInPlace()) {
            surface.alpha = 1f
            drawLayer(surface)
        }
    }

    fun contentModifier(): Modifier = Modifier.drawWithContent {
        content.record { this@drawWithContent.drawContent() }
        if (!ready) ready = content.size.width > 0 && content.size.height > 0
        if (morph.drawMiniInPlace()) {
            content.alpha = 1f
            drawLayer(content)
        }
    }

    fun titleModifier(): Modifier = Modifier.onGloballyPositioned { title = it }
}

@Composable
private fun screenCornerRadius(): Dp {
    val view = LocalView.current
    val density = LocalDensity.current
    var context = LocalContext.current
    while (context is ContextWrapper && context !is Activity) context = context.baseContext
    val activity = context as? Activity
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && activity != null) {
        val wm = activity.windowManager
        val bounds = wm.currentWindowMetrics.bounds
        val max = wm.maximumWindowMetrics.bounds
        if (activity.isInMultiWindowMode || activity.isInPictureInPictureMode || bounds.width() < max.width() || bounds.height() < max.height()) return 0.dp
    }
    val px = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val insets = view.rootWindowInsets
        maxOf(
            insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0,
            insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0,
        )
    } else 0
    return if (px > 0) with(density) { px.toDp() } else 28.dp
}

/** The reference uses the spring's Dp visibility threshold for its sheet travel. */
internal fun Density.playerMorphVisibilityThresholdPx(): Float = Dp.VisibilityThreshold.toPx()
