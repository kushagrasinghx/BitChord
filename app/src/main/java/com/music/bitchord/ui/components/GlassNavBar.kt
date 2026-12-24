/*
 * The bar's structure and its inline/expanded behaviour are
 * EchoMusicApp/Echo-Music's AppFloatingNavBar + FloatingMiniPlayer (GPL-3.0),
 * over the FloatingTabBar vendored in [com.music.bitchord.ui.components.floatingtabbar].
 * BitChord's own tabs, song model, transport and haptics are wired through it in
 * place of Echo's Screens routing and PlayerConnection.
 */
@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.music.bitchord.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.floatingtabbar.FloatingTabBar
import com.music.bitchord.ui.components.floatingtabbar.FloatingTabBarDefaults
import com.music.bitchord.ui.components.floatingtabbar.FloatingTabBarScrollConnection
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.playback.MusicOnlyPlayback
import com.music.bitchord.ui.player.SongInfoTransition
import com.music.bitchord.ui.player.SlidingSongInfo
import com.music.bitchord.ui.player.songInfoNeighbour
import com.music.bitchord.ui.player.PlayerDock
import com.music.bitchord.ui.player.rememberPlayerSkipMotion
import com.music.bitchord.ui.player.PlayerPlayPauseGlyph
import com.music.bitchord.ui.player.rememberPlayerPlayPauseMotion
import com.music.bitchord.ui.player.AndroidMusicVideo
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.fillMaxSize
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * The liquid glass navigation bar: the iOS 26 shape where the now playing
 * controls and the tabs are one component rather than two stacked bars.
 *
 * Expanded, it is a full width now playing pill sitting over the tab pill, with
 * Search as the pill's last tab. Scrolling down collapses it inline — the tabs
 * fold down to just the selected one, the now playing controls narrow into the
 * gap between it and Search, and the whole thing becomes a single row the width
 * of the screen. Scrolling back up expands it. The fold is driven by
 * [scrollConnection], which the page's scroll has to be dispatched into for any
 * of this to move; see MainActivity's `nestedScroll`.
 *
 * Every surface here samples the app backdrop through [Modifier.liquidGlass], so
 * this is only ever used where that is supported and switched on — off either,
 * MainActivity draws [MiniPlayer] and [FloatingBottomBar] instead.
 *
 * [song] null means nothing is playing, and the accessory is simply absent: the
 * bar is then the tab pill and Search alone, and the collapse still works.
 */
@Composable
fun GlassNavBar(
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    scrollConnection: FloatingTabBarScrollConnection,
    song: Song?,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpand: () -> Unit,
    /** @see com.music.bitchord.data.listentogether.ListenTogether.State.controlsLocked */
    controlsLocked: Boolean = false,
    onBlockedControl: () -> Unit = {},
    /** Where the player's artwork lands when it closes into this bar. */
    dock: PlayerDock? = null,
    /** Dragging the bar's player up into the full player. */
    pull: MiniPlayerPull? = null,
    /** False while the expanded player covers either accessory density. */
    animationsActive: Boolean = true,
    modifier: Modifier = Modifier,
    /** Called when the user taps the currently active tab (scroll-to-top). */
    onActiveTabTap: () -> Unit = {},
    autoMixArtwork: (@Composable (String?, Modifier) -> Unit)? = null,
    canStartSwipe: () -> Boolean = { true },
    infoTransition: SongInfoTransition? = null,
    queue: List<Song> = emptyList(),
    queueIndex: Int = 0,
    hasNext: Boolean = false,
    currentPlaybackSong: () -> Song? = { null },
    previousRestarts: () -> Boolean = { true },
    liveNeighbour: (Boolean) -> Song? = { null },
) {
    // Held for the same reason [tabs] is. The glass factory below closes over
    // this shape, and a fresh RoundedCornerShape each pass means a fresh factory
    // lambda, which the tab bar sees as a changed argument and recomposes on.
    val pillShape = remember { RoundedCornerShape(percent = 50) }
    val contentColor = glassContentColor()
    val selectedColor = contentColor
    val unselectedColor = contentColor.copy(alpha = 0.65f)
    val haptics = rememberHaptics()
    DisposableEffect(infoTransition) {
        onDispose { infoTransition?.cancelUncommittedDrag() }
    }
    val fold = updateTransition(scrollConnection.isInline, label = "barFold")
    val foldRunning = fold.isRunning || fold.currentState != fold.targetState ||
        fold.currentState != scrollConnection.isInline
    val foldEpoch = remember { intArrayOf(0) }
    val foldWasRunning = remember { booleanArrayOf(false) }
    val lastFoldTarget = remember { booleanArrayOf(scrollConnection.isInline) }
    SideEffect {
        if (foldRunning && (!foldWasRunning[0] || lastFoldTarget[0] != scrollConnection.isInline)) {
            foldEpoch[0]++
            infoTransition?.cancelUncommittedDrag()
        }
        foldWasRunning[0] = foldRunning
        lastFoldTarget[0] = scrollConnection.isInline
    }

    // The tab content lambdas below are captured once per contentKey and held
    // until it changes, so a click handler that reached back to this call's
    // `onTabSelected` would go stale the moment anything it closes over moved.
    // Held through a state that is always current instead, which also keeps the
    // handler out of the key.
    val currentOnTabSelected by rememberUpdatedState(onTabSelected)

    // Search is the odd one out when collapsed: a circle of its own at the end
    // of the row. It is the last tab in BitChord's order, which is where the
    // shape wants it anyway. Expanded, it is folded back into the pill.
    val standaloneIndex = tabs.lastIndex

    // A factory, not a value — see the note in FloatingTabBar's header. Each of
    // the three surfaces gets its own glass modifier and so its own shape cache.
    // The theme's own glass tint, as the liquid top bar has it — no white wash.
    val glassSurface: @Composable () -> Modifier = { Modifier.liquidGlass(shape = pillShape) }

    FloatingTabBar(
        selectedTabKey = selectedIndex,
        scrollConnection = scrollConnection,
        foldTransition = fold,
        modifier = modifier
            .windowInsetsPadding(floatingBarInsets)
            .padding(horizontal = NAV_BAR_GUTTER)
            .padding(bottom = NAV_BAR_LIFT)
            .fillMaxWidth(),
        tabBarContentModifier = glassSurface,
        inlineAccessory = song?.let { current ->
            { accessoryModifier, _ ->
                GlassNowPlaying(
                    song = current,
                    isInline = true,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    animationsActive = animationsActive,
                    contentColor = contentColor,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onExpand = onExpand,
                    controlsLocked = controlsLocked,
                    onBlockedControl = onBlockedControl,
                    canStartSwipe = canStartSwipe,
                    foldRunning = foldRunning,
                    foldTarget = scrollConnection.isInline == true,
                    swipeEpoch = { foldEpoch[0] * 2 + if (scrollConnection.isInline) 1 else 0 },
                    infoTransition = infoTransition,
                    queue = queue,
                    queueIndex = queueIndex,
                    hasNext = hasNext,
                    currentPlaybackSong = currentPlaybackSong,
                    previousRestarts = previousRestarts,
                    liveNeighbour = liveNeighbour,
                    dock = dock,
                    pull = pull,
                    modifier = accessoryModifier.then(glassSurface()),
                    autoMixArtwork = autoMixArtwork,
                )
            }
        },
        expandedAccessory = song?.let { current ->
            { accessoryModifier, _ ->
                GlassNowPlaying(
                    song = current,
                    isInline = false,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    animationsActive = animationsActive,
                    contentColor = contentColor,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onExpand = onExpand,
                    controlsLocked = controlsLocked,
                    onBlockedControl = onBlockedControl,
                    canStartSwipe = canStartSwipe,
                    foldRunning = foldRunning,
                    foldTarget = scrollConnection.isInline == false,
                    swipeEpoch = { foldEpoch[0] * 2 + if (scrollConnection.isInline) 1 else 0 },
                    infoTransition = infoTransition,
                    queue = queue,
                    queueIndex = queueIndex,
                    hasNext = hasNext,
                    currentPlaybackSong = currentPlaybackSong,
                    previousRestarts = previousRestarts,
                    liveNeighbour = liveNeighbour,
                    dock = dock,
                    pull = pull,
                    modifier = accessoryModifier.fillMaxWidth().then(glassSurface()),
                    autoMixArtwork = autoMixArtwork,
                )
            }
        },
        // Transparent: the glass surface underneath is the background, and a
        // colour over it would be the thing you saw instead of the backdrop.
        colors = FloatingTabBarDefaults.colors(
            backgroundColor = Color.Transparent,
            accessoryBackgroundColor = Color.Transparent,
            indicatorColor = glassIndicatorColor(),
        ),
        // Flat, because the glass is not. Every surface here already draws its
        // own [Shadow.Default] as part of the backdrop pass, and the library's
        // Modifier.shadow on top of that is a second offscreen layer and a
        // second shadow render for each of them — three at rest, six mid-fold,
        // paying twice for a shadow you can only see once.
        elevations = FloatingTabBarDefaults.elevations(
            inlineElevation = 0.dp,
            expandedElevation = 0.dp,
        ),
        // Expanded, this is meant to be the plain [FloatingBottomBar] with a
        // different material — same outer width, same pill inset, same tab
        // padding, same glyph — so the two bars measure identically and the
        // toggle changes the surface rather than the layout. The horizontal tab
        // padding is gone with it: the tabs divide the pill by weight now, the
        // way the plain bar's do, so a per-tab horizontal padding would only
        // inset the ripple.
        sizes = FloatingTabBarDefaults.sizes(
            tabBarContentPadding = PaddingValues(PILL_INSET),
            tabExpandedContentPadding = PaddingValues(vertical = TAB_VERTICAL_PADDING),
            // Collapsed, Apple's row is narrower and more spaced: 48pt circles
            // 28pt in from the screen's sides, 14pt apart, centred on the line
            // the expanded bar's middle runs along.
            inlineComponentSpacing = INLINE_SPACING,
            inlineBarPadding = PaddingValues(
                start = INLINE_GUTTER - NAV_BAR_GUTTER,
                end = INLINE_GUTTER - NAV_BAR_GUTTER,
                bottom = INLINE_LIFT,
            ),
        ),
        // Held too: this is declared `Any?`, so a fresh list every pass is a
        // changed argument by identity and defeats skipping on its own.
        contentKey = remember(selectedIndex, tabs, contentColor) {
            listOf(selectedIndex, tabs, contentColor)
        },
        // Expanded, Search shares the tab pill; collapsed, it is the circle at
        // the end of the row.
        mergeStandaloneWhenExpanded = true,
    ) {
        tabs.forEachIndexed { index, tab ->
            val isSelected = index == selectedIndex
            val tint = if (isSelected) selectedColor else unselectedColor
            val onClick = {
                if (isSelected) {
                    onActiveTabTap()
                } else {
                    haptics.play(Haptic.Select)
                }
                currentOnTabSelected(index)
            }
            val icon = @Composable {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.label,
                    tint = tint,
                    modifier = Modifier.size(TAB_ICON_SIZE),
                )
            }
            val title = @Composable {
                Text(
                    text = tab.label,
                    style = tabLabelStyle(),
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // The library's Tab stacks the glyph and the label
                    // with nothing between them; the plain bar spaces
                    // them, and this is where that gap goes.
                    modifier = Modifier.padding(top = TAB_ICON_LABEL_GAP),
                )
            }
            if (index == standaloneIndex) {
                // Titled for the expanded bar, where it is the pill's last tab.
                standaloneTab(key = index, icon = icon, onClick = onClick, title = title)
            } else {
                tab(key = index, icon = icon, title = title, onClick = onClick)
            }
        }
    }
}

/**
 * The now playing controls docked into [GlassNavBar] as its accessory.
 *
 * Two densities of the same row rather than two components, so the shared
 * element carrying it between the bar's states has one thing to interpolate:
 * [isInline] drops the skip button and draws the play button smaller. The
 * artwork and the type are the same at both, as they are in Apple's accessory,
 * which only changes width between its two placements.
 *
 * The content is [MiniPlayer]'s — same artwork, same transport, same haptics —
 * and not Echo's, which reaches into a player connection this app doesn't have.
 * The press response is Echo's, and belongs to the glass rather than the row:
 * a surface you can push on is the whole point of the material.
 */
@Composable
private fun GlassNowPlaying(
    song: Song,
    isInline: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean,
    animationsActive: Boolean,
    contentColor: Color,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpand: () -> Unit,
    controlsLocked: Boolean,
    onBlockedControl: () -> Unit,
    canStartSwipe: () -> Boolean,
    foldRunning: Boolean,
    foldTarget: Boolean,
    swipeEpoch: () -> Int,
    infoTransition: SongInfoTransition?,
    queue: List<Song>,
    queueIndex: Int,
    hasNext: Boolean,
    currentPlaybackSong: () -> Song?,
    previousRestarts: () -> Boolean,
    liveNeighbour: (Boolean) -> Song?,
    dock: PlayerDock?,
    pull: MiniPlayerPull?,
    modifier: Modifier = Modifier,
    autoMixArtwork: (@Composable (String?, Modifier) -> Unit)?,
) {
    val haptics = rememberHaptics()
    val pressSource = remember { MutableInteractionSource() }
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val nextMotion = rememberPlayerSkipMotion(active = animationsActive, reduceMotion = reduceAnimation)
    val playPauseMotion = rememberPlayerPlayPauseMotion(
        isPlaying = isPlaying,
        active = animationsActive && !isLoading,
        reduceMotion = reduceAnimation,
    )
    val scope = rememberCoroutineScope()
    val stretch = if (animationsActive && foldTarget && !foldRunning && !reduceAnimation &&
        scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f
    ) {
        remember { mutableFloatStateOf(0f) }
    } else null
    val expansion = stretch?.let { glassSwipeExpansion(it.floatValue) }
    val isPressed by pressSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 1.04f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "accessoryPressScale",
    )

    val titleStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = ACCESSORY_TITLE_SIZE,
        fontWeight = ACCESSORY_TITLE_WEIGHT,
        letterSpacing = ACCESSORY_TITLE_TRACKING,
    )
    val artistStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = ACCESSORY_ARTIST_SIZE,
        letterSpacing = ACCESSORY_ARTIST_TRACKING,
    )
    val glyphSlot = if (isInline) 32.dp else 40.dp
    val glyphSize = if (isInline) 24.dp else EXPANDED_GLYPH_SIZE

    Box(
        // Inline, the accessory is stretched to the row's height by the tab bar
        // (`fillMaxHeight` on a row measured at IntrinsicSize.Max), and this row
        // is shorter than that — the tab pill beside it, with a 28dp glyph in
        // 10dp of padding, is the tallest thing in the row and sets the height.
        // A Box defaults to TopStart, so the artwork and the transport sat a
        // couple of dp above the pill's centre line. Expanded the Box wraps its
        // content, so centring is a no-op there.
        contentAlignment = Alignment.Center,
        // The gestures and the tap belong to the whole glass surface, not the
        // row centred in it. Inline, that row is shorter than the pill it sits
        // in, and a pull started in the strip above or below it went nowhere —
        // on a bar only 48dp tall to begin with.
        modifier = Modifier
            // Outside the press scale, which it lifts along with everything else.
            .miniPlayerGestures(
                pull = pull,
                onNext = {
                    haptics.play(Haptic.SkipNext)
                    onNext()
                },
                onPrevious = {
                    haptics.play(Haptic.SkipPrevious)
                    onPrevious()
                },
                locked = controlsLocked,
                onBlocked = onBlockedControl,
                canStartSwipe = { !foldRunning && foldTarget && canStartSwipe() },
                canExpand = { infoTransition?.isSlideActive != true },
                swipeEpoch = swipeEpoch,
                onSwipeProgress = stretch?.let { target ->
                    { progress -> target.floatValue = tanh(abs(progress ?: 0f)) }
                },
                onSwipeStart = if (foldRunning || !foldTarget || infoTransition == null ||
                    song.queueEntryId == null || queue.isEmpty()) null else {
                    { infoTransition.beginDrag(
                        song,
                        songInfoNeighbour(queue, queueIndex, true, hasNext),
                        songInfoNeighbour(queue, queueIndex, false, !previousRestarts()),
                    ) }
                },
                onSwipeDrag = { infoTransition?.dragBy(it) },
                onSwipeEnd = { direction ->
                    if (direction == 0) infoTransition?.cancelDrag()
                    else if (direction > 0) {
                        haptics.play(Haptic.SkipNext)
                        infoTransition?.finishDrag(true, currentPlaybackSong, { true }, { liveNeighbour(true) }, onNext)
                    } else {
                        haptics.play(Haptic.SkipPrevious)
                        infoTransition?.finishDrag(false, currentPlaybackSong, { !previousRestarts() }, { liveNeighbour(false) }, onPrevious)
                    }
                },
            )
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            },
    ) {
        // Scale the glass and cover separately so neither moves the other's centre.
        Spacer(
            Modifier.matchParentSize().then(
                if (isInline) Modifier.glassSwipeScale(expansion, maxScaleDelta = 0.075f, maxGrowth = 16.dp)
                else Modifier.expandedGlassSwipe(expansion),
            ).then(modifier),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .then(if (isInline) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                .clip(RoundedCornerShape(percent = 50))
                .clickable(
                    interactionSource = pressSource,
                    indication = null,
                    onClick = { if (infoTransition?.isSlideActive != true) onExpand() },
                )
                .padding(
                    // The artwork sits in the end of a capsule, which curves
                    // away from it; at 8dp its corner met the curve.
                    start = 16.dp,
                    end = if (isInline) 8.dp else 12.dp,
                    // Expanded, the 40dp play button and these come to the 48dp
                    // Apple's accessory is.
                    top = 4.dp,
                    bottom = 4.dp,
                ),
        ) {
            // A music video plays in the cover's place at its own 16:9, as in
            // the floating mini player; the full player takes it over when up.
            val showsPicture = song.isVideo && MusicOnlyPlayback.showsPicture(song.videoId)
            val artWidth by animateDpAsState(
                targetValue = if (showsPicture && !VideoThumbnails.square) ACCESSORY_ART_SIZE * (16f / 9f) else ACCESSORY_ART_SIZE,
                label = "glassMiniArtWidth",
            )
            val art: @Composable () -> Unit = {
                Box(
                    modifier = Modifier
                        .size(width = artWidth, height = ACCESSORY_ART_SIZE)
                        .then(if (foldTarget) Modifier.playerDockArt(dock, ACCESSORY_ART_CORNER) else Modifier.graphicsLayer {
                            alpha = if (dock?.coversMiniArt == true) 0f else 1f
                        })
                        .glassSwipeScale(expansion, maxScaleDelta = 0.11f)
                        .clip(RoundedCornerShape(ACCESSORY_ART_CORNER))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    MiniPlayerArtwork(song, autoMixArtwork)
                    if (showsPicture) {
                        AndroidMusicVideo(
                            videoId = song.videoId,
                            fit = false,
                            onRenderedChanged = {},
                            modifier = Modifier.fillMaxSize(),
                            priority = 0,
                        )
                    }
                }
            }
            // Title and artist at both densities, as Apple Music has them, in its
            // small, openly spaced type (see [ACCESSORY_TITLE_SIZE]). The inline
            // row shares its width with the tab pill and the Search circle, so
            // a long line fades out at its end, as Apple's does.
            val infoContent: @Composable (Song) -> Unit = { displayedSong ->
                Column {
                    val secondary = contentColor.copy(alpha = 0.7f)
                    ExplicitSongTitle(
                        song = displayedSong,
                        style = titleStyle,
                        color = contentColor,
                        badgeColor = secondary,
                        fadeOverflow = true,
                    )
                    FadingLine(
                        text = displayedSong.artist,
                        style = artistStyle,
                        color = secondary,
                    )
                }
            }
            art()
            Spacer(Modifier.width(if (isInline) 8.dp else 9.dp))
            if (foldTarget && infoTransition != null) {
                SlidingSongInfo(song, infoTransition, Modifier.weight(1f), infoContent)
            } else {
                Box(Modifier.weight(1f)) { infoContent(song) }
            }
            if (isLoading) {
                Box(Modifier.size(glyphSlot), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = contentColor,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(if (isInline) 18.dp else 20.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = {
                        haptics.play(if (isPlaying) Haptic.Pause else Haptic.Resume)
                        playPauseMotion.onTap()
                        onPlayPause()
                    },
                    modifier = Modifier.size(glyphSlot),
                ) {
                    PlayerPlayPauseGlyph(
                        motion = playPauseMotion,
                        play = Icons.Rounded.PlayArrow,
                        pause = Icons.Rounded.Pause,
                        playPainter = rememberVectorPainter(Icons.Rounded.PlayArrow),
                        pausePainter = rememberVectorPainter(Icons.Rounded.Pause),
                        contentDescription = stringResource(if (isPlaying) R.string.pause else R.string.play),
                        tint = contentColor,
                        modifier = Modifier.size(glyphSize),
                    )
                }
            }
            // Dropped inline: the collapsed row is sharing its width with the
            // tab pill and the Search circle, and the title is what has to
            // survive that, not a second transport button.
            if (!isInline) {
                // Glyph centres 44dp apart, as Apple's are.
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        if (!canStartSwipe()) return@IconButton
                        haptics.play(Haptic.SkipNext)
                        nextMotion.onTap()
                        onNext()
                    },
                    enabled = !controlsLocked,
                    modifier = Modifier.size(glyphSlot),
                ) {
                    MiniPlayerNextGlyph(
                        motion = nextMotion,
                        tint = contentColor.copy(alpha = if (controlsLocked) 0.3f else 1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun glassSwipeExpansion(target: Float): State<Float> = animateFloatAsState(
    targetValue = target,
    animationSpec = if (target == 0f) {
        spring(dampingRatio = 0.52f, stiffness = 285f)
    } else {
        spring(dampingRatio = 0.78f, stiffness = 1100f)
    },
    visibilityThreshold = 0.001f,
    label = "glassSwipeExpansion",
)

// Give the straight section the extra width instead of stretching the rounded ends.
// Only the glass spacer is remeasured; its parent and the player row stay fixed.
private fun Modifier.expandedGlassSwipe(expansion: State<Float>?): Modifier {
    if (expansion == null) return this
    return layout { measurable, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val progress = expansion.value
        val targetWidth = width + minOf(width * 0.08f, 24.dp.toPx()) * progress
        val scale = 1f + minOf(0.064f, 19.dp.toPx() / width.coerceAtLeast(1)) * progress
        val inset = ((targetWidth / scale - width) / 2f).roundToInt()
        val glass = measurable.measure(Constraints.fixed(width + 2 * inset, height))
        layout(width, height) {
            glass.placeWithLayer(-inset, 0) {
                // Keep fractional edge motion smooth between whole-pixel measurements.
                scaleX = if (glass.width > 0) targetWidth / glass.width else 1f
                scaleY = scale
            }
        }
    }
}

private fun Modifier.glassSwipeScale(
    expansion: State<Float>?,
    maxScaleDelta: Float,
    maxGrowth: Dp? = null,
): Modifier {
    if (expansion == null) return this
    return graphicsLayer {
        val limit = if (maxGrowth != null && size.width > 0f) {
            minOf(maxScaleDelta, maxGrowth.toPx() / size.width)
        } else maxScaleDelta
        val scale = 1f + limit * expansion.value
        scaleX = scale
        scaleY = scale
    }
}

/** The collapsed row's margin at either side of the screen, and its items' spacing. */
private val INLINE_GUTTER = 28.dp
private val INLINE_SPACING = 14.dp

/**
 * Half the difference between the expanded tab row, 62dp, and the collapsed
 * one, 48 — a 28dp glyph in 10dp of padding — so the one folds onto the
 * other's centre line.
 */
private val INLINE_LIFT = 7.dp

/**
 * The accessory's type, measured off Apple's, collapsed and expanded alike:
 * 13pt over 12pt, set looser than the scale's 16 and 14 as SF Pro Text spaces
 * these sizes — the title less so than measured, tuned by eye on device: in
 * Semibold +0.4 read loose and the cut's own spacing tight.
 */
private val ACCESSORY_TITLE_SIZE = 13.sp

/**
 * W700, which in this app's family draws the Semibold cut (see SFProDisplay):
 * Apple's accessory sets its title in Semibold, and the scale's W600 — the
 * Medium cut — read thin at 13sp.
 */
private val ACCESSORY_TITLE_WEIGHT = FontWeight.W700
private val ACCESSORY_TITLE_TRACKING = 0.15.sp
private val ACCESSORY_ARTIST_SIZE = 12.sp
private val ACCESSORY_ARTIST_TRACKING = 0.35.sp

/** The accessory's artwork, about Apple's 30pt at both densities, and its corner. */
private val ACCESSORY_ART_SIZE = 30.4.dp
private val ACCESSORY_ART_CORNER = 5.7.dp

/** The expanded play glyph: its triangle about Apple's 15pt tall. */
private val EXPANDED_GLYPH_SIZE = 29.dp
