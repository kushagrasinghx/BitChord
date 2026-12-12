package com.music.bitchord.ui.navigation

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsPageSwitcher(
    targetState: AppDestination,
    libraryTab: AppDestination.Tab,
    reduceMotion: Boolean,
    reduceDynamicBlur: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedContentScope.(AppDestination) -> Unit,
) {
    val pageTransition = updateTransition(targetState, label = "content")
    val reducedMotion by rememberUpdatedState(reduceMotion)
    val reducedBlur by rememberUpdatedState(reduceDynamicBlur)
    pageTransition.AnimatedContent(
        modifier = modifier,
        contentKey = { it.key },
        transitionSpec = { pageTransform(initialState, targetState, libraryTab, reducedMotion) },
    ) { destination ->
        // Read the live segment in the retained slot. Compose retargets this from
        // the preceding target on interruption, not the last fully drawn page.
        val segment = pageTransition.segment
        val settingsNavigation = pageTransition.currentState != pageTransition.targetState &&
            involvesSettings(segment.initialState, segment.targetState)
        val blockOutgoing = destination.key != segment.targetState.key &&
            (settingsNavigation || destination.isSettingsPage())
        val blurPages = settingsNavigation && !reducedMotion && !reducedBlur &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val blurProgress = if (blurPages) {
            transition.animateFloat(
                transitionSpec = { tween(260, easing = FastOutSlowInEasing) },
                label = "settingsPageBlurFade",
            ) { state -> if (state == EnterExitState.Visible) 0f else 1f }
        } else {
            null
        }
        var pageModifier: Modifier = Modifier
        if (blurProgress != null) {
            pageModifier = pageModifier.graphicsLayer {
                val progress = blurProgress.value
                renderEffect = if (progress > 0.01f) pageBlur(progress * 14.dp.toPx()) else null
            }
        }
        if (blockOutgoing) {
            pageModifier = pageModifier
                .clearAndSetSemantics { hideFromAccessibility() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
        }
        Box(pageModifier, propagateMinConstraints = true) { content(destination) }
    }
}

private fun pageTransform(
    initial: AppDestination,
    target: AppDestination,
    libraryTab: AppDestination.Tab,
    reduceMotion: Boolean,
): ContentTransform {
    val tabSwap = initial is AppDestination.Tab && target is AppDestination.Tab
    fun AppDestination.isShowAll() = (this as? AppDestination.Route)?.entry?.route is AppRoute.LibraryShowAll
    val libraryShowAllSwap = (initial.isShowAll() && target == libraryTab) ||
        (target.isShowAll() && initial == libraryTab)
    // Tabs and Library's own expanded shelf still switch without a fade.
    if (tabSwap || libraryShowAllSwap) return EnterTransition.None togetherWith ExitTransition.None
    if (!involvesSettings(initial, target) || reduceMotion) {
        return fadeIn(tween(180)) togetherWith fadeOut(tween(180))
    }

    // Storm v0.03's slide/fade. IDs also give the correct direction for pages
    // shared with other entry points, e.g. Spotify opened from Scrobbling.
    val opening = when {
        initial is AppDestination.Route && target is AppDestination.Route -> target.entry.id >= initial.entry.id
        else -> target.isSettingsPage()
    }
    val enterOffset = if (opening) 0.24f else -0.12f
    val exitOffset = if (opening) -0.12f else 0.24f
    return (slideInHorizontally(
        animationSpec = tween(300, easing = FastOutSlowInEasing),
        initialOffsetX = { (it * enterOffset).toInt() },
    ) + fadeIn(tween(260, easing = FastOutSlowInEasing))) togetherWith
        (slideOutHorizontally(
            animationSpec = tween(300, easing = FastOutSlowInEasing),
            targetOffsetX = { (it * exitOffset).toInt() },
        ) + fadeOut(tween(220, easing = FastOutSlowInEasing)))
}

private fun involvesSettings(initial: AppDestination, target: AppDestination): Boolean =
    initial.key != target.key && (initial.isSettingsPage() || target.isSettingsPage())

private fun AppDestination.isSettingsPage(): Boolean = when ((this as? AppDestination.Route)?.entry?.route) {
    AppRoute.Settings,
    is AppRoute.SettingsSection,
    is AppRoute.SettingsChoice,
    AppRoute.AccountScrobbling,
    AppRoute.Sources,
    AppRoute.ListenTogether,
    AppRoute.WearOs,
    AppRoute.Equalizer,
    AppRoute.EqualizerPresets,
    AppRoute.DriveBackup,
    AppRoute.DriveDevices,
    AppRoute.Discord -> true
    // Spotify and Replay still animate to/from Settings, not from Library.
    else -> false
}

private fun pageBlur(radiusPx: Float): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !radiusPx.isFinite() || radiusPx < 0.5f) return null
    return runCatching {
        AndroidRenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.DECAL).asComposeRenderEffect()
    }.getOrNull()
}
