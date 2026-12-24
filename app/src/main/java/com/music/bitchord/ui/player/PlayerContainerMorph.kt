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
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp as lerpRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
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

private const val LAYER_HANDOFF = 0.2f
private const val MINI_TITLE_END = 0.35f
private const val MINI_TRANSPORT_END = 0.57f
private const val FLING_THRESHOLD_PX = 250f
private const val FLING_DECELERATION = 0.998f
// From rest: half travel in ~94 ms, then one small (~0.45%) elastic return.
private const val SHEET_FREQUENCY = 16.7f
private const val SHEET_DAMPING = 0.865f
private const val RELEASE_LIMIT = 0.55f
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
    // Clamp layout and ownership, not the integrator. Only the painted endpoint
    // consumes the small residual; a crossing never starts a second animation.
    private val position = Animatable(0f)
    internal val landingOffset: Float get() = -position.value.coerceAtMost(0f) * travelPx
    // Only a flight from the full player has a fold anchor. Keep it on
    // interruption: changing paths mid-flight would jump the moving cover.
    private var fullSizeAt by mutableStateOf<Float?>(null)
    private var sheetCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    private var sleeveCoordinates by mutableStateOf<LayoutCoordinates?>(null)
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
    val openingFromMini: Boolean get() = expandingFrom != null && (targetOpen || dragOwner == DragOwner.Mini)
    // At either endpoint or when the input owner changes; do not recompose the app per frame.
    val shown by derivedStateOf { targetOpen || progress > 0f || dragOwner != null }
    val miniOwnsInput by derivedStateOf {
        dragOwner == DragOwner.Mini || (dragOwner == null && !targetOpen && progress <= LAYER_HANDOFF)
    }
    private val expanded by derivedStateOf { progress >= 1f }
    val miniTransportEnabled by derivedStateOf { miniOwnsInput && foldFraction() < MINI_TRANSPORT_END }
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
        fullSizeAt = null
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
        if (owner == DragOwner.Mini && expandingFrom == null) expandingFrom = miniPose()
        if (owner == DragOwner.Back && expanded) fullSizeAt = 1f
        dragOwner = owner
        updateBackCallback()
        return Any().also { gestureToken = it }
    }

    private fun move(delta: Float, token: Any) {
        if (gestureToken !== token || travelPx <= 0f) return
        val next = (progress - delta / travelPx).coerceIn(0f, 1f)
        // Pull the intact sheet first. Freeze this anchor on release, or start
        // folding under the finger on a long drag so it can reach the pill.
        if (dragOwner == DragOwner.Full) fullSizeAt = next.coerceAtLeast(0.5f)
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
        // Compose divides frame time by the system scale. Keep short nonzero
        // scales from compressing the flight into a flick. Leave disabled and
        // deliberately slower animation settings to Compose. Interrupted spring
        // velocity is already in animation time; finger velocity is in wall time.
        val scale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val rate = if (scale > 0f) scale.coerceAtMost(1f) else 1f
        val frequency = SHEET_FREQUENCY * rate
        val limit = frequency * RELEASE_LIMIT
        val incoming = velocity?.times(rate) ?: position.velocity
        settle?.cancel()
        if (!open && expanded) fullSizeAt = 1f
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
            position.animateTo(
                targetValue = if (open) 1f else 0f,
                animationSpec = spring(
                    dampingRatio = SHEET_DAMPING,
                    stiffness = frequency * frequency,
                    visibilityThreshold = threshold,
                ),
                initialVelocity = incoming.coerceIn(-limit * progress, limit * (1f - progress)),
            )
            updateBackCallback()
            expandingFrom = null
            fullSizeAt = null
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
        fun MiniCapture.canDraw() = ready && !surface.isReleased && !content.isReleased && !cover.isReleased && coordinates?.isAttached == true
        val capture = captures.lastOrNull { it.inline == inline && it.canDraw() }
            ?: captures.lastOrNull { it.canDraw() } ?: return null
        val coordinates = capture.coordinates?.takeIf { it.isAttached } ?: return null
        // The page and player fill the same Box, so page-local bounds also locate the mini in the overlay.
        val bounds = page.localBoundingBoxOf(coordinates, clipBounds = false)
        if (bounds.isEmpty || !bounds.width.isFinite() || !bounds.height.isFinite()) return null
        val title = capture.title?.takeIf { it.isAttached }?.let {
            coordinates.localBoundingBoxOf(it, clipBounds = false)
        }
        val art = capture.artwork?.takeIf { it.isAttached }?.let {
            coordinates.localBoundingBoxOf(it, clipBounds = false)
        }?.takeUnless { it.isEmpty || !it.isFinite }
        return MiniPose(capture, bounds, title, art)
    }

    private fun overlayPose(): MiniPose? {
        if (!enabled) return null
        val p = progress
        if (p <= 0f || p >= 1f || !expandedReady) return null
        // A pull and the resulting settle use the same anchor, even while the bar lifts.
        return expandingFrom?.takeIf {
            it.capture.coordinates?.isAttached == true && !it.capture.content.isReleased &&
                !it.capture.surface.isReleased && !it.capture.cover.isReleased
        } ?: miniPose()
    }

    internal fun drawMiniInPlace(): Boolean = overlayPose() == null

    @Composable
    fun Sheet(content: @Composable BoxScope.() -> Unit) {
        val corner = screenCornerRadius()
        val fullControlsAvailable = expanded && dragOwner == null
        if (shown) {
            DisposableEffect(Unit) {
                onDispose {
                    expandedReady = false
                    sheetCoordinates = null
                    sleeveCoordinates = null
                }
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
                        val radius = sheetRadius(16.dp.toPx(), corner.toPx(), p)
                        if (!hasOverlay && p > 0f && radius > 0.5f) {
                            shape = RoundedCornerShape(topStart = radius.toDp(), topEnd = radius.toDp())
                            clip = true
                        }
                    }
                    .then(if (!miniOwnsInput) fullDrag() else Modifier)
                    .then(if (fullControlsAvailable) Modifier else Modifier.clearAndSetSemantics {})
                    .onPlaced { sheetCoordinates = it }
                    .drawWithContent {
                        expandedLayer.record { this@drawWithContent.drawContent() }
                        if (!expandedReady) expandedReady = expandedLayer.size.width > 0 && expandedLayer.size.height > 0
                        if (overlayPose() == null && progress > 0f) {
                            expandedLayer.alpha = 1f
                            // Grow upward from the bottom without exposing the page.
                            val stretch = position.value.coerceAtLeast(1f)
                            // Progress clamps at one before the spring finishes. Resolve the
                            // mask before scaling until the last subpixel stretch is gone.
                            expandedLayer.compositingStrategy = if (stretch > 1f) {
                                CompositingStrategy.Offscreen
                            } else {
                                CompositingStrategy.Auto
                            }
                            scale(stretch, pivot = Offset(size.width / 2f, size.height)) { drawLayer(expandedLayer) }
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
            val coverPath = Path()
            onDrawBehind {
                val pose = overlayPose() ?: return@onDrawBehind
                val p = progress
                val mini = pose.bounds
                val fold = foldFraction()
                val sleeve = sleeveBounds()
                val top = mini.top * (1f - p)
                val box = Rect(
                    lerp(mini.left, 0f, fold), top, lerp(mini.right, size.width, fold),
                    lerp(mini.bottom, size.height, fold),
                )
                val radius = sheetRadius(mini.height / 2f, corner.toPx(), p)
                path.reset()
                path.addRoundRect(RoundRect(box, CornerRadius(radius, radius)))
                clipPath(path) {
                    // A single source-over blend keeps the aligned covers visible
                    // and lets the mini transport outlast its title.
                    val alpha = phase(fold, 0f, 0.65f)
                    if (alpha < 1f) drawMini(pose, box, sleeve, coverPath)
                    if (alpha > 0f) {
                        // Resolve the artwork mask in player pixels before translating the
                        // sheet by a fractional offset, even after its alpha reaches one.
                        expandedLayer.compositingStrategy = CompositingStrategy.Offscreen
                        expandedLayer.alpha = alpha
                        translate(top = box.top) { drawLayer(expandedLayer) }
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
    private data class MiniPose(val capture: MiniCapture, val bounds: Rect, val title: Rect?, val art: Rect?)

    private fun foldFraction() = (progress / (fullSizeAt ?: 1f)).coerceIn(0f, 1f)

    fun handleAlpha(): Float {
        if (overlayPose() == null) return 1f
        // Keep the same curve on reversal until this captured mini flight settles.
        if (expandingFrom != null) return phase(foldFraction(), 0.82f, 0.99f)
        // Full-player drags translate at full width until halfway. A short fling
        // or Back can fold sooner, so also cap visibility by the remaining width.
        return minOf(phase(progress, 0.78f, 0.98f), phase(foldFraction(), 0.95f, 1f))
    }

    // Measuring relative to the sheet excludes input parking but includes
    // the sleeve's pause scale. Never infer the cover from display dimensions.
    private fun sleeveBounds(): Rect? {
        val sheet = sheetCoordinates?.takeIf { it.isAttached } ?: return null
        val sleeve = sleeveCoordinates?.takeIf { it.isAttached } ?: return null
        return sheet.localBoundingBoxOf(sleeve, clipBounds = false).takeUnless { it.isEmpty || !it.isFinite }
    }

    // X is page-local; Y is relative to the moving top of the sheet.
    private fun MiniPose.artworkBounds(full: Rect): Rect? {
        val thumb = art ?: return null
        val layer = capture.content.size
        if (layer.width <= 0 || layer.height <= 0) return null
        val sx = bounds.width / layer.width
        val sy = bounds.height / layer.height
        val start = Rect(
            bounds.left + thumb.left * sx, thumb.top * sy,
            bounds.left + thumb.right * sx, thumb.bottom * sy,
        )
        return lerpRect(start, full, foldFraction())
    }

    // The square video lives inside the sleeve. The live banner is a separate
    // top-aligned sibling: use the same target, never register it as the sleeve.
    fun artworkModifier(hero: Boolean = false): Modifier {
        val anchor = if (hero) Modifier else Modifier.onPlaced { sleeveCoordinates = it }
        return anchor.drawWithCache {
            val path = Path()
            onDrawWithContent {
                val pose = overlayPose()
                val full = if (pose != null) sleeveBounds() else null
                val target = if (full != null) pose?.artworkBounds(full) else null
                if (pose == null || full == null || target == null || foldFraction() >= 1f || size.width <= 0f) {
                    drawContent()
                    return@onDrawWithContent
                }
                // Convert back through the paused card's scale. A portrait video
                // retains its own height and native crop/fade within the mask.
                val unit = if (hero) 1f else size.width / full.width
                val dx = if (hero) target.left else (target.left - full.left) * unit
                val dy = if (hero) target.top else (target.top - full.top) * unit
                val width = target.width * unit
                val height = if (hero) target.height + (size.height - full.height) * foldFraction()
                    else target.height * unit
                val radius = coverRadius(pose, full) * unit
                path.reset()
                path.addRoundRect(RoundRect(dx, dy, dx + width, dy + height, CornerRadius(radius, radius)))
                clipPath(path) {
                    translate(dx, dy) {
                        scale(width / size.width, pivot = Offset.Zero) { this@onDrawWithContent.drawContent() }
                    }
                }
            }
        }
    }

    // Interpolate physical radii, not percentages of a growing thumbnail.
    // Only an edge-to-edge sleeve loses its own corners as it meets the sheet.
    private fun Density.coverRadius(pose: MiniPose, full: Rect): Float {
        val t = foldFraction()
        val radius = lerp(pose.capture.corner.toPx(), 8.dp.toPx(), t)
        val bleed = phase(full.width / expandedLayer.size.width.coerceAtLeast(1), 0.94f, 1f)
        return radius * (1f - bleed * phase(t, 0.7f, 1f))
    }

    fun controlsModifier(): Modifier = Modifier.graphicsLayer {
        // The full deck is still dim at 80% of travel and brightens on approach.
        val t = if (overlayPose() == null) 1f else foldFraction()
        val square = t * t
        alpha = square * square * square * t
    }

    internal fun miniTitleAlpha() = if (drawMiniInPlace()) 1f else 1f - phase(foldFraction(), 0f, MINI_TITLE_END)

    private fun DrawScope.drawMini(pose: MiniPose, box: Rect, sleeve: Rect?, coverPath: Path) {
        val mini = pose.bounds
        val surface = pose.capture.surface
        val content = pose.capture.content
        if (surface.size.width > 0 && surface.size.height > 0) {
            translate(box.left, box.top) {
                scale(box.width / surface.size.width, box.height / surface.size.height, Offset.Zero) { drawLayer(surface) }
            }
        }
        if (content.size.width <= 0 || content.size.height <= 0) return
        // Only the transport remains once the title column is transparent. Finish
        // its fade here, without dimming the separate cover or surface captures.
        content.alpha = 1f - phase(foldFraction(), MINI_TITLE_END, MINI_TRANSPORT_END)
        val sx = mini.width / content.size.width
        val sy = mini.height / content.size.height
        val thumb = pose.art
        val target = sleeve?.let { pose.artworkBounds(it) }
        val title = pose.title
        val ltr = layoutDirection == LayoutDirection.Ltr
        val rowLeft = if (ltr) box.right - mini.width else box.left
        val rowY = box.top
        if (thumb == null || sleeve == null || target == null || title == null || title.isEmpty) {
            translate(rowLeft, rowY) { scale(sx, sy, Offset.Zero) { drawLayer(content) } }
            return
        }

        // Use the raw thumbnail, not a magnified crop of the rounded row.
        val radius = coverRadius(pose, sleeve)
        val art = target.translate(0f, rowY)
        // Fill a tall banner without stretching the square or exposing its bottom edge.
        val zoom = maxOf(art.width / thumb.width, art.height / thumb.height)
        coverPath.reset()
        coverPath.addRoundRect(RoundRect(art, CornerRadius(radius, radius)))
        clipPath(coverPath) {
            translate(art.center.x - thumb.width * zoom / 2f, art.center.y - thumb.height * zoom / 2f) {
                scale(zoom, pivot = Offset.Zero) {
                    drawLayer(pose.capture.cover)
                }
            }
        }
        val split = if (ltr) title.right else title.left
        val edge = rowLeft + split * sx
        val titleX = if (ltr) target.right - thumb.right * sx else target.left - thumb.left * sx
        clipRect(left = if (ltr) box.left else edge, right = if (ltr) edge else box.right) {
            translate(titleX, rowY) {
                scale(sx, sy, Offset.Zero) {
                    clipRect(left = title.left, right = title.right) { drawLayer(content) }
                }
            }
        }
        translate(rowLeft, rowY) {
            scale(sx, sy, Offset.Zero) {
                clipRect(left = if (ltr) split else 0f, right = if (ltr) content.size.width.toFloat() else split) {
                    drawLayer(content)
                }
            }
        }
    }
}

private fun phase(progress: Float, start: Float, end: Float): Float {
    val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun sheetRadius(pill: Float, screen: Float, progress: Float): Float =
    lerp(pill, screen, progress) * (1f - phase(progress, 1f - SCREEN_CORNER_BAND, 1f))

@Composable
internal fun rememberMiniMorphCapture(morph: PlayerContainerMorph?, corner: Dp, inline: Boolean = false): MiniCapture? {
    if (morph == null) return null
    val surface = rememberGraphicsLayer()
    val content = rememberGraphicsLayer()
    val cover = rememberGraphicsLayer()
    val capture = remember(morph, surface, content, cover, corner, inline) {
        MiniCapture(morph, inline, surface, content, cover, corner)
    }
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
    val cover: GraphicsLayer,
    val corner: Dp,
) {
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)
        private set
    var title by mutableStateOf<LayoutCoordinates?>(null)
        private set
    var artwork by mutableStateOf<LayoutCoordinates?>(null)
        private set
    var ready by mutableStateOf(false)
        private set

    fun surfaceModifier(): Modifier = Modifier.onGloballyPositioned { coordinates = it }.drawWithContent {
        surface.record { this@drawWithContent.drawContent() }
        if (morph.drawMiniInPlace()) {
            surface.alpha = 1f
            // The live pill owns the return after crossing zero. Draw only:
            // neither its measured anchor nor the navigation bar moves.
            translate(top = morph.landingOffset) { drawLayer(surface) }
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

    fun artworkModifier(): Modifier = Modifier.onPlaced { artwork = it }.drawWithContent {
        cover.record { this@drawWithContent.drawContent() }
        drawLayer(cover)
    }

    fun titleModifier(): Modifier = Modifier.onGloballyPositioned { title = it }
        .graphicsLayer { alpha = morph.miniTitleAlpha() }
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
