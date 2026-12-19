package com.music.bitchord.ui.player

import com.music.bitchord.ui.components.rememberEpisodeMark
import com.music.bitchord.ui.components.episodeMarkSemantics
import com.music.bitchord.ui.components.episodeMarkDescription
import com.music.bitchord.ui.components.PlayedTick
import com.music.bitchord.ui.components.EpisodeProgressBar
import com.music.bitchord.ui.components.trackArtSize
import androidx.compose.ui.layout.ContentScale
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.ExplicitSongTitle

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd

import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.music.bitchord.ui.components.longPressMenuClickable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import coil3.compose.AsyncImage
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.autoplaySectionStart
import com.music.bitchord.ui.AppUi
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swallows whatever scroll the queue list itself didn't use. The player is a
 * ModalBottomSheet, and the sheet's own nested-scroll handler reads that
 * leftover as "drag me down" — so scrolling the queue would slide the player
 * away. Consuming it here keeps the gesture inside the list.
 *
 * A downward *fling* has to be caught in the pre-phase, before the sheet sees
 * it, but only at the top of the list — otherwise the queue could never fling.
 */
internal fun keepScrollInList(listState: LazyListState) = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = available

    override suspend fun onPreFling(available: Velocity): Velocity =
        if (available.y > 0f && !listState.canScrollBackward) available else Velocity.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/**
 * How a queue row moves when the running order changes under it.
 *
 * Placement only — the fades are off deliberately. A row Compose treats as
 * removed or inserted goes on being drawn at the slot it used to hold for as
 * long as it takes to fade, and a queue row's background is transparent: the
 * fading copy and whichever row is sliding through that slot both draw their
 * title and artist into the same few pixels, which reads as one song's name
 * printed over another's rather than as anything moving. Without the fades a
 * row that leaves is gone the moment it leaves, so movement is the only thing
 * left to see.
 *
 * Bounded rather than the default spring for a related reason: every track
 * change moves the section boundary — see [autoplaySectionStart] — so the
 * newly current row and the AutoPlay heading trade places, and a low-stiffness
 * spring is still visibly settling that trade long after the track changed.
 */
private val QUEUE_ROW_MOTION = queueHeadingTween<IntOffset>()

/** Keep a receding deck from pulling the current scroll back towards the start. */
@Composable
private fun queueDeckScrollInset(listState: LazyListState, visibleInset: Dp): Dp {
    val liveInset by rememberUpdatedState(visibleInset)
    var retainedInset by remember(listState) { mutableStateOf(visibleInset) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to liveInset }.collectLatest { (scrolling, inset) ->
            if (inset >= retainedInset) {
                retainedInset = inset
            } else if (!scrolling) {
                // Let the list settle to its true end gradually. A new scroll or
                // deck measurement interrupts this from its current value.
                animate(
                    initialValue = retainedInset.value,
                    targetValue = inset.value,
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                ) { value, _ -> retainedInset = value.dp }
            }
        }
    }
    return maxOf(visibleInset, retainedInset)
}

private val PLAYER_LIST_EDGE_FADE = 28.dp
private val QUEUE_PRIMARY_HEADING_TOP_PADDING = 2.dp

/** Softens the list where it meets the header and the scrubber. */
internal fun Modifier.fadingEdges(
    bottomInset: Dp = 0.dp,
    topFadePx: DrawScope.() -> Float = { PLAYER_LIST_EDGE_FADE.toPx() },
): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        val bottom = (size.height - bottomInset.toPx()).coerceAtLeast(0f)
        clipRect(bottom = bottom) {
            this@drawWithContent.drawContent()
            val fade = PLAYER_LIST_EDGE_FADE.toPx()
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startY = 0f,
                    endY = topFadePx(),
                ),
                blendMode = BlendMode.DstIn,
            )
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startY = bottom - fade,
                    endY = bottom,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** One track in [InlineQueue], and where it sits in the player's timeline. */
internal data class QueueTrack(
    val timelineIndex: Int,
    val song: Song,
    val key: String,
    val uniqueEntryId: String? = null,
    val uniqueSongReference: Boolean = false,
)

/** Native snapshots can copy metadata, but must retain a unique occurrence id. */
private fun QueueTrack.sameEntryAs(other: QueueTrack): Boolean =
    if (uniqueEntryId != null && other.uniqueEntryId != null) {
        uniqueEntryId == other.uniqueEntryId && song.videoId == other.song.videoId
    } else {
        uniqueSongReference && other.uniqueSongReference && song === other.song
    }

/** A queue row the user tapped to play, and where it sat in the viewport. */
private class QueueTap(val track: QueueTrack, val viewportOffset: Int, val fromHistory: Boolean) {
    /** Whether [playing] is the tapped entry, possibly after a jump re-created it. */
    fun matches(playing: QueueTrack): Boolean = track.sameEntryAs(playing) ||
        (track.song.videoId == playing.song.videoId && track.song.queueEntryId == playing.song.queueEntryId)
}

/** The groups a queue row can be dragged within; a drag never leaves its own. */
internal enum class QueueSection { USER, CONTEXT, AUTOPLAY }

/** Current-track metadata and the sections displayed by [InlineQueue] in running order. */
internal class QueueTracks(
    val nowPlaying: QueueTrack?,
    val user: List<QueueTrack>,
    val context: List<QueueTrack>,
    val autoplay: List<QueueTrack>,
    val history: List<QueueTrack> = emptyList(),
) {
    operator fun get(section: QueueSection): List<QueueTrack> = when (section) {
        QueueSection.USER -> user
        QueueSection.CONTEXT -> context
        QueueSection.AUTOPLAY -> autoplay
    }

    companion object {
        val EMPTY = QueueTracks(null, emptyList(), emptyList(), emptyList())
    }
}

internal fun splitQueue(queue: List<Song>, currentIndex: Int, showHistory: Boolean = false): QueueTracks {
    if (currentIndex !in queue.indices) return QueueTracks.EMPTY
    // Keyed by the entry's own id, so a row keeps its identity through a reorder.
    // Entries without one (a party's tracks, a queue restored from before ids
    // existed) fall back to the song plus how many times it has come up so far
    // — never its position, which changes on every swap and would end the drag.
    val seen = HashMap<String, Int>()
    val occurrence = IntArray(queue.size) { i ->
        val id = queue[i].videoId
        seen.getOrDefault(id, 0).also { seen[id] = it + 1 }
    }
    // A lazy list throws on a repeated key, and two rows can share an entry id
    // (a queue restored twice, an add replayed); the repeat gets a suffix
    // instead of taking the whole player down.
    val usedKeys = HashSet<String>()
    val entryCounts = queue.mapNotNull { it.queueEntryId }.groupingBy { it }.eachCount()
    val referenceCounts = java.util.IdentityHashMap<Song, Int>()
    queue.forEach { referenceCounts[it] = (referenceCounts[it] ?: 0) + 1 }
    fun track(index: Int, prefix: String): QueueTrack {
        val song = queue[index]
        val base = prefix + "_" + (song.queueEntryId ?: "${song.videoId}#${occurrence[index]}")
        var key = base
        var repeat = 1
        while (!usedKeys.add(key)) key = base + "~" + repeat++
        return QueueTrack(
            index, song, key,
            uniqueEntryId = song.queueEntryId?.takeIf { entryCounts[it] == 1 },
            uniqueSongReference = referenceCounts[song] == 1,
        )
    }
    val user = ArrayList<QueueTrack>()
    val context = ArrayList<QueueTrack>()
    val autoplay = ArrayList<QueueTrack>()
    for (index in currentIndex + 1 until queue.size) {
        when (queue[index].queueTier) {
            QueueTier.USER_QUEUE -> user += track(index, "user")
            QueueTier.CONTEXT -> context += track(index, "context")
            QueueTier.AUTOPLAY -> autoplay += track(index, "autoplay")
        }
    }
    val history = if (showHistory) (0 until currentIndex).map { track(it, "history") } else emptyList()
    return QueueTracks(track(currentIndex, "np"), user, context, autoplay, history)
}

/** Heading visibility is owned by its live slot, never a detached lazy exit layer. */
private fun LazyItemScope.queueMotion(reduceAnimation: Boolean, animatePlacement: Boolean): Modifier =
    if (reduceAnimation) Modifier else Modifier.animateItem(
        fadeInSpec = queueHeadingTween(),
        fadeOutSpec = null,
        placementSpec = if (animatePlacement) QUEUE_ROW_MOTION else null,
    )

/**
 * Keep hidden headings only after a visible section. Zero-height leading slots
 * make the visible start differ from the lazy list's logical scroll boundary.
 * Keep the primary/history anchors in real slots. Standalone leading headings
 * keep a slot only while visible or transitioning. Later headings keep their
 * live visibility/height animations, never detached lazy exits.
 */
private fun LazyListScope.queueHeadingItem(
    key: String,
    visible: Boolean,
    reduceAnimation: Boolean,
    hasPreviousSection: Boolean,
    visibility: MutableTransitionState<Boolean>? = null,
    content: @Composable () -> Unit,
) {
    if (!hasPreviousSection && visibility == null) {
        if (visible) {
            item(key = key) {
                Box(Modifier.bleedHorizontally(PLAYER_GUTTER)) {
                    Box(Modifier.padding(horizontal = PLAYER_GUTTER)) { content() }
                }
            }
        }
        return
    }
    if (!hasPreviousSection && !visible && visibility?.isIdle != false) return
    item(key = key) {
        // Keep outward-aligned actions inside the heading's animated clip.
        val bleed = Modifier.bleedHorizontally(PLAYER_GUTTER)
        if (visibility != null) {
            AnimatedVisibility(visibility, bleed, queueHeadingEnter, queueHeadingExit, label = key) {
                Box(Modifier.padding(horizontal = PLAYER_GUTTER)) { content() }
            }
        } else {
            AnimatedVisibility(
                visible = visible,
                modifier = bleed,
                enter = if (reduceAnimation) EnterTransition.None else queueHeadingEnter,
                exit = if (reduceAnimation) ExitTransition.None else queueHeadingExit,
                label = key,
            ) {
                Box(Modifier.padding(horizontal = PLAYER_GUTTER)) { content() }
            }
        }
    }
}

/**
 * Lazy-list index of the first upcoming section's heading, mirroring the slots
 * [InlineQueue] emits. Without history, absent leading headings emit no slot, so
 * the first upcoming heading is index zero. After history, every later heading
 * keeps a slot (zero-height while hidden); a lazy list skips zero-height leading
 * items, so this targets the first heading that is actually shown.
 */
private fun upcomingStartIndex(tracks: QueueTracks, useSourceHeaders: Boolean): Int {
    if (tracks.history.isEmpty()) return 0
    val userHeading = 1 + tracks.history.size
    if (useSourceHeaders) return userHeading // The stable Continue Playing item.
    if (tracks.user.isNotEmpty()) return userHeading
    val contextHeading = userHeading + 1
    if (tracks.context.isNotEmpty()) return contextHeading
    // The last heading slot holds AutoPlay or the player's empty state.
    return contextHeading + 1
}

/** The live queue, in the player itself. */
@Composable
internal fun InlineQueue(
    queue: List<Song>,
    currentIndex: Int,
    autoplayEnabled: Boolean,
    /**
     * Read-only: the party's running order is the host's while this is set, so
     * the queue is here to be looked at and scrolled, not worked.
     */
    controlsLocked: Boolean,
    hazeState: HazeState,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onSongMenu: (Int, Song) -> Unit = { _, _ -> },
    /** Null where the host can't move a row into Next in queue: swipes then only remove. */
    onSwipeToQueue: (suspend (Int, Song) -> Boolean)? = null,
    undoNotice: @Composable (HazeState) -> Unit = {},
    selection: QueueSelectionState? = null,
    onBulkAction: suspend (List<Song>, QueueBulkAction) -> Boolean = { _, _ -> false },
    onRemoveSelected: suspend (List<QueueEntryIdentity>) -> Unit = {},
    /** Null hides the sections' Add all to playlist buttons rather than leaving them inert. */
    onAddAllToPlaylist: ((List<Song>) -> Unit)? = null,
    /** Prewarmed/offscreen queue panes must not accept or finish a swipe. */
    gesturesEnabled: Boolean = true,
    onScrollingChange: (Boolean) -> Unit = {},
    onDragActiveChange: (Boolean) -> Unit = {},
    /** Space occupied by the phone deck over the stable, full-height viewport. */
    playerDeckInset: Dp = 0.dp,
    /** Phone only: let queue scrolling dismiss/restore the lower half player. */
    collapsePlayerOnScroll: Boolean = false,
    onRevealPlayer: () -> Unit = {},
    onHidePlayer: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Android player only; standalone queues keep their current header. */
    playbackControls: (@Composable () -> Unit)? = null,
    repeatMode: Int = RepeatModes.OFF,
    presentationPending: Boolean = false,
    queueVisit: Int? = null,
) {
    val showHistory by PlayerSettings.showQueueHistory.collectAsStateWithLifecycle()
    val liveTracks = remember(queue, currentIndex, showHistory) { splitQueue(queue, currentIndex, showHistory) }
    val candidate = Triple(liveTracks, repeatMode, autoplayEnabled)
    val lastPresentation = remember { arrayOf(candidate) }
    val (tracks, headerRepeatMode, headerAutoplayEnabled) = if (presentationPending) lastPresentation[0] else candidate
    SideEffect { if (!presentationPending) lastPresentation[0] = candidate }
    val latestPresentationPending by rememberUpdatedState(presentationPending)
    val useSourceHeaders = playbackControls != null
    // The embedded queue stays mounted while closed. A new visit gets a fresh
    // scroll state at the same upcoming-section anchor used by the live list.
    val listState = if (queueVisit == null) rememberLazyListState() else remember(queueVisit) {
        LazyListState(firstVisibleItemIndex = upcomingStartIndex(tracks, useSourceHeaders))
    }
    val density = LocalDensity.current
    var footerHeight by remember { mutableStateOf(0.dp) }
    val scrollDeckInset = if (collapsePlayerOnScroll) queueDeckScrollInset(listState, playerDeckInset) else playerDeckInset
    val reduceDynamicBlur by PlayerSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect(onScrollingChange)
    }
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    val controlsOnScroll = rememberPlayerControlsOnScroll(
        enabled = collapsePlayerOnScroll,
        onReveal = onRevealPlayer,
        onHide = onHidePlayer,
    )
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val swipeToPlayNext by AppUi.host.swipeToPlayNext.collectAsStateWithLifecycle()
    // A host that hands in no selection gets no Select button; this one just stays inactive.
    val selectionState = selection ?: remember { QueueSelectionState() }
    val canAddAll = onAddAllToPlaylist != null
    val showEmptyHeader = useSourceHeaders &&
        tracks.user.isEmpty() && tracks.context.isEmpty() && tracks.autoplay.isEmpty()
    val showAutoplaySection = !showEmptyHeader && (headerAutoplayEnabled || tracks.autoplay.isNotEmpty())
    val primarySection = when {
        tracks.user.isNotEmpty() -> QueueSection.USER
        tracks.context.isNotEmpty() -> QueueSection.CONTEXT
        showAutoplaySection -> QueueSection.AUTOPLAY
        else -> null
    }
    val allTracks = remember(tracks) { tracks.rows }
    val latestTracks by rememberUpdatedState(tracks)
    val drag = rememberQueueDrag(listState, liveTracks, { from, to ->
        if (!latestPresentationPending) onMove(from, to)
    }, onDragActiveChange)
    // Reorder still uses the visible edge, not the temporary scroll reserve.
    drag.bottomReservePx = with(density) {
        (footerHeight + scrollDeckInset).roundToPx() - (footerHeight + playerDeckInset).roundToPx()
    }
    LaunchedEffect(tracks, selectionState.active) {
        selectionState.retain(allTracks)
        if (selectionState.active) drag.held?.let { drag.end(it.key) }
    }
    val swipesEnabled = !controlsLocked && !selectionState.active && gesturesEnabled && drag.held == null
    fun addAll(rows: List<QueueTrack>) {
        if (!latestPresentationPending && !selectionState.active && rows.isNotEmpty()) {
            onAddAllToPlaylist?.invoke(rows.map { it.song })
        }
    }
    fun resolveSwipeTrack(original: QueueTrack): QueueTrack? {
        val live = tracks.history.firstOrNull { it.key == original.key }
            ?: tracks.user.firstOrNull { it.key == original.key }
            ?: tracks.context.firstOrNull { it.key == original.key }
            ?: tracks.autoplay.firstOrNull { it.key == original.key }
        // Legacy/duplicate ids still require the same Song instance; only ids
        // unique in BOTH snapshots may survive native metadata copies.
        return live?.takeIf { it.sameEntryAs(original) }
    }
    val canCommitSwipe: (QueueTrack, QueueSwipeAction) -> Boolean = { original, action ->
        val live = resolveSwipeTrack(original)
        val destination = if (swipeToPlayNext) tracks.user.firstOrNull() else tracks.user.lastOrNull()
        !latestPresentationPending && swipesEnabled && live != null &&
            (action == QueueSwipeAction.REMOVE || (onSwipeToQueue != null &&
                live.key != destination?.key))
    }
    val commitSwipe: suspend (QueueTrack, QueueSwipeAction) -> Boolean = { original, action ->
        val live = resolveSwipeTrack(original)
        if (live != null && canCommitSwipe(original, action)) {
            when (action) {
                QueueSwipeAction.REMOVE -> {
                    onRemove(live.timelineIndex)
                    true
                }
                QueueSwipeAction.QUEUE -> {
                    val moveToHead = swipeToPlayNext
                    if (onSwipeToQueue?.invoke(live.timelineIndex, live.song) == true) {
                        // Native acknowledgement can precede the UI snapshot.
                        // A same-key manual row stays hidden until arrival is real.
                        withTimeoutOrNull(2_000) {
                            snapshotFlow {
                                val rows = latestTracks.user
                                val destination = if (moveToHead) rows.firstOrNull() else rows.lastOrNull()
                                destination != null && destination.sameEntryAs(live)
                            }.first { it }
                        } == true
                    } else false
                }
            }
        } else false
    }
    val nowPlaying = tracks.nowPlaying
    val contextSong = tracks.context.firstOrNull()?.song

    // Start at what plays next; history stays above, reachable by scrolling up.
    // Include the entry key because trimming history can leave the index unchanged.
    var hasScrolledOnce by remember(listState) { mutableStateOf(false) }
    // A tapped row becomes Now playing and leaves the list. Its successors take
    // its place on screen instead of the list scrolling back to the top. Plain
    // holders: written from a click and from apply, never read by composition.
    val pendingTap = remember(listState) { arrayOfNulls<QueueTap>(1) }
    val anchoredTapKey = remember(listState) { arrayOfNulls<String>(1) }
    val jumpTo: (Int) -> Unit = jump@{ index ->
        if (latestPresentationPending) return@jump
        val row = latestTracks.rows.firstOrNull { it.timelineIndex == index }
        val offset = row?.let { r -> listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == r.key }?.offset }
        pendingTap[0] = if (row != null && offset != null) {
            QueueTap(row, offset, fromHistory = latestTracks.history.any { it.key == row.key })
        } else null
        onJumpTo(index)
    }
    // During apply, so the list lays the new rows out at the anchor in the
    // same frame instead of showing a jump first.
    SideEffect {
        val tap = pendingTap[0] ?: return@SideEffect
        val playing = nowPlaying ?: return@SideEffect
        if (!tap.matches(playing)) return@SideEffect
        pendingTap[0] = null
        if (selectionState.active || drag.held != null) return@SideEffect
        anchoredTapKey[0] = playing.key
        // A replayed history row only trades places with the old current track
        // at the end of history; the rows on screen keep their keys and stay put.
        if (tap.fromHistory) return@SideEffect
        // Hidden history leaves nothing above, so this clamps to the top.
        listState.requestScrollToItem(upcomingStartIndex(tracks, useSourceHeaders), -tap.viewportOffset)
    }
    LaunchedEffect(listState, currentIndex, nowPlaying?.key, showHistory) {
        val target = upcomingStartIndex(latestTracks, useSourceHeaders)
        val scrolledAway = listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0
        val anchoredByTap = nowPlaying != null && anchoredTapKey[0] == nowPlaying.key
        anchoredTapKey[0] = null
        // A change that isn't the tapped song (the track ended first) drops the tap.
        pendingTap[0]?.let { tap -> if (nowPlaying == null || !tap.matches(nowPlaying)) pendingTap[0] = null }
        if (!selectionState.active && drag.held == null && nowPlaying != null) {
            if (scrolledAway && !anchoredByTap) {
                if (hasScrolledOnce) {
                    listState.animateScrollToItem(target)
                } else {
                    listState.scrollToItem(target)
                }
            }
            hasScrolledOnce = true
        }
    }

    val selectInHeader = useSourceHeaders && selection != null && !selectionState.active
    // A measured heading/section resize already moves following items on each frame.
    // Don't feed those offsets into a second lazy placement animation. Keep placement
    // for queue order edits within an unchanged set of headings (including Shuffle).
    val headingGeometry = listOf(
        tracks.history.isNotEmpty(), tracks.user.isNotEmpty(), tracks.context.isNotEmpty(), tracks.autoplay.isNotEmpty(),
        contextSourceName(contextSong, nowPlaying?.song), showAutoplaySection, headerRepeatMode, headerAutoplayEnabled,
        selectionState.active, canAddAll,
    )
    val lastLayout = remember(listState) { arrayOf(tracks to headingGeometry) }
    val animateRowPlacement = remember(listState, tracks, headingGeometry) {
        val (previousTracks, previousGeometry) = lastLayout[0]
        previousTracks !== tracks && previousGeometry == headingGeometry
    } || drag.held != null
    SideEffect { lastLayout[0] = tracks to headingGeometry }
    val sectionRows = key(listState, nowPlaying?.key) {
        mapOf(
            QueueSection.USER to rememberQueueSectionRows(tracks.user, reduceAnimation),
            QueueSection.CONTEXT to rememberQueueSectionRows(tracks.context, reduceAnimation),
            QueueSection.AUTOPLAY to rememberQueueSectionRows(
                tracks.autoplay, reduceAnimation,
                animateExit = headerRepeatMode == RepeatModes.ALL || !headerAutoplayEnabled,
            ),
        )
    }
    val visibleHeadings = QueueSection.entries.associateWith { section ->
        (if (section == QueueSection.AUTOPLAY) showAutoplaySection else tracks[section].isNotEmpty()) &&
            (!useSourceHeaders || section != primarySection)
    }
    val standaloneVisibility = if (!useSourceHeaders && !reduceAnimation) {
        remember(listState) { visibleHeadings.mapValues { MutableTransitionState(it.value) } }
            .also { states -> states.forEach { (section, state) -> state.targetState = visibleHeadings.getValue(section) } }
    } else emptyMap()
    val sectionHeading: @Composable (QueueSection?, Boolean, Boolean) -> Unit = { section, primary, visible ->
        val rows = section?.let { tracks[it] }.orEmpty()
        val actionable = visible && !selectionState.active
        val userSection = section == QueueSection.USER
        val actions: @Composable (Boolean) -> Unit = { animate ->
            QueueSectionHeadingActions(
                select = actionable && primary && selectInHeader && rows.isNotEmpty(),
                clear = actionable && userSection && rows.isNotEmpty(),
                add = actionable && canAddAll && rows.isNotEmpty(),
                reserveAddSpace = userSection && canAddAll,
                locked = controlsLocked,
                enabled = !presentationPending,
                animate = animate,
                onSelect = selectionState::start,
                onClear = onClear,
                onAdd = { addAll(rows) },
            )
        }
        if (useSourceHeaders) {
            val source = when (section) {
                QueueSection.USER -> stringResource(Res.string.queue_from_queue)
                QueueSection.CONTEXT -> contextSourceName(contextSong, nowPlaying?.song)?.let {
                    stringResource(Res.string.queue_from_source, it)
                } ?: stringResource(Res.string.queue_from_queue)
                QueueSection.AUTOPLAY -> stringResource(when (if (primary) headerRepeatMode else RepeatModes.OFF) {
                    RepeatModes.ALL -> Res.string.queue_from_autoplay_repeat_all
                    RepeatModes.ONE -> Res.string.queue_from_autoplay_repeat_one
                    else -> Res.string.queue_from_autoplay
                })
                null -> stringResource(if (nowPlaying != null && headerAutoplayEnabled && headerRepeatMode == RepeatModes.ALL) {
                    Res.string.queue_from_autoplay_repeat_all
                } else Res.string.queue_is_empty)
            }
            QueueSourceHeading(
                source = retainVisibleHeading(source, visible),
                primary = primary,
                reduceAnimation = reduceAnimation,
                trailing = actions,
                clearAtEnd = userSection && !canAddAll,
                subtitleMaxLines = if (section == null || section == QueueSection.AUTOPLAY) Int.MAX_VALUE else 2,
            )
        } else if (section == QueueSection.AUTOPLAY) {
            StandaloneAutoplayHeading(retainVisibleHeading(rows.isNotEmpty(), visible), reduceAnimation, trailing = actions)
        } else {
            val contextTitle = contextSong?.playbackSource?.takeIf { it.isNotBlank() }
                ?: contextSong?.albumName?.takeIf { it.isNotBlank() }
                ?: nowPlaying?.song?.playbackSource?.takeIf { it.isNotBlank() }
                ?: nowPlaying?.song?.albumName?.takeIf { it.isNotBlank() }
            val title = if (userSection) stringResource(Res.string.next_in_queue)
                else if (contextTitle != null) stringResource(Res.string.next_from, contextTitle)
                else stringResource(Res.string.queue)
            QueueHeading(
                title = retainVisibleHeading(title, visible),
                reduceAnimation = reduceAnimation,
                modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
                clearAtEnd = userSection && !canAddAll,
                trailing = actions,
            )
        }
    }
    Column(modifier.fillMaxWidth()) {
        playbackControls?.invoke()
        QueueSelectionHeading(!useSourceHeaders, selection, selectionState, allTracks, controlsLocked, reduceAnimation)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .bleedHorizontally(PLAYER_GUTTER),
        ) {
            LazyColumn(
                state = listState,
                // Keep queue content at its scroll bounds without a separate elastic translation.
                overscrollEffect = null,
                modifier = (if (collapsePlayerOnScroll) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                    .fadingEdges(
                        bottomInset = playerDeckInset,
                        topFadePx = {
                            val fullFade = PLAYER_LIST_EDGE_FADE.toPx()
                            val heading = if (useSourceHeaders) {
                                val headingIndex = upcomingStartIndex(tracks, useSourceHeaders)
                                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == headingIndex }
                            } else null
                            // Keep the heading clear at its anchor, and restore the original
                            // fade as the list moves away from it in either direction.
                            if (heading == null) fullFade else {
                                (QUEUE_PRIMARY_HEADING_TOP_PADDING.toPx() + abs(heading.offset.toFloat()))
                                    .coerceAtMost(fullFade)
                            }
                        },
                    )
                    .then(
                        if (!reduceDynamicBlur) {
                            // Composite queue rows above the sibling player artwork.
                            Modifier.hazeSource(hazeState, zIndex = 1f)
                        } else Modifier,
                    )
                    // Without this the sheet treats the list's leftover scroll as a
                    // drag on itself and slides the whole player away.
                    .nestedScroll(keepScroll)
                    .then(if (collapsePlayerOnScroll) Modifier.nestedScroll(controlsOnScroll) else Modifier),
                contentPadding = PaddingValues(start = PLAYER_GUTTER, end = PLAYER_GUTTER, bottom = footerHeight + scrollDeckInset),
            ) {
                queueHeadingItem(
                    "header-history", tracks.history.isNotEmpty(), reduceAnimation,
                    hasPreviousSection = false,
                ) {
                    QueueHeading(
                        title = stringResource(Res.string.previously_played),
                        reduceAnimation = reduceAnimation,
                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                    ) { animate ->
                        QueueHeadingAction(!selectionState.active && canAddAll, animate) { interactive ->
                            QueueAddAllButton(controlsLocked, interactive && !presentationPending) { addAll(tracks.history) }
                        }
                    }
                }
                if (tracks.history.isNotEmpty()) {
                    items(tracks.history, key = { it.key }) { track ->
                        SwipeableQueueRow(
                            track = track,
                            onClick = { jumpTo(track.timelineIndex) },
                            onLongPress = { onSongMenu(track.timelineIndex, track.song) },
                            locked = controlsLocked,
                            selection = selectionState,
                            ready = !presentationPending,
                            swipesEnabled = swipesEnabled,
                            reduceAnimation = reduceAnimation,
                            canCommitSwipe = canCommitSwipe,
                            commitSwipe = commitSwipe,
                            modifier = queueMotion(reduceAnimation, animateRowPlacement),
                        )
                    }
                }
                if (useSourceHeaders) {
                    queueHeadingItem("header-primary", true, reduceAnimation, hasPreviousSection = false) {
                        sectionHeading(primarySection, true, true)
                    }
                }
                var hasPreviousSection = useSourceHeaders || tracks.history.isNotEmpty()
                for (section in QueueSection.entries) {
                    val visible = visibleHeadings.getValue(section)
                    queueHeadingItem("header-${section.name}", visible, reduceAnimation, hasPreviousSection,
                        visibility = standaloneVisibility[section]) {
                        sectionHeading(section, false, visible)
                    }
                    queueSection(sectionRows.getValue(section), section, drag, controlsLocked, jumpTo, onSongMenu,
                        swipesEnabled, reduceAnimation, animateRowPlacement, canCommitSwipe, commitSwipe,
                        selectionState, ready = !presentationPending)
                    hasPreviousSection = hasPreviousSection || visible
                }
            }
            // The held row, drawn over the list where the finger is. Positioned
            // from the finger alone, so nothing the list does underneath — a
            // swap, a relayout, a scroll — can move it.
            drag.held?.let { held ->
                Box(
                    Modifier.matchParentSize()
                        .then(if (playbackControls != null) Modifier.clipToBounds() else Modifier)
                        .padding(horizontal = PLAYER_GUTTER),
                ) {
                    InlineQueueRow(
                        song = held.song,
                        onClick = {},
                        draggable = true,
                        lifted = true,
                        modifier = Modifier.offset { IntOffset(0, drag.heldTop.roundToInt()) },
                    )
                }
            }
            // A sibling of the source: the list scrolls behind the bar, never captures it.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = PLAYER_GUTTER)
                    .padding(bottom = playerDeckInset)
                    .onSizeChanged { footerHeight = with(density) { it.height.toDp() } },
            ) {
                undoNotice(hazeState)
                QueueSelectionBar(
                    selectionState,
                    liveTracks.rows,
                    queue,
                    reduceAnimation,
                    onBulkAction,
                    onRemoveSelected,
                    hazeState,
                )
            }
        }
    }
}

/**
 * One section's rows. The row being dragged stays in the list as an invisible
 * stand-in: it keeps the gesture and trades slots with its neighbours, which
 * slide aside, while the copy the user sees is drawn over the list by
 * [InlineQueue].
 */
private fun LazyListScope.queueSection(
    rows: QueueSectionRows,
    section: QueueSection,
    drag: QueueDrag,
    locked: Boolean,
    onJumpTo: (Int) -> Unit,
    onSongMenu: (Int, Song) -> Unit,
    swipesEnabled: Boolean,
    reduceAnimation: Boolean,
    animateRowPlacement: Boolean,
    canCommitSwipe: (QueueTrack, QueueSwipeAction) -> Boolean,
    commitSwipe: suspend (QueueTrack, QueueSwipeAction) -> Boolean,
    selection: QueueSelectionState,
    ready: Boolean,
) {
    items(rows.rendered, key = { it.key }) { track ->
        val presence = if (rows.changing) Modifier.queueSectionPresence(rows.presence) else Modifier
        if (rows.retiring) {
            InlineQueueRow(
                song = track.song,
                onClick = {},
                locked = locked,
                draggable = !locked && !selection.active,
                selectionChecked = if (selection.active) selection.isSelected(track) else null,
                interactive = false,
                modifier = presence.clearAndSetSemantics {},
            )
            return@items
        }
        val held = drag.held?.key == track.key
        if (held) {
            // Scrolled far enough to be disposed, the row takes its gesture
            // with it and neither drag-end callback runs — end the drag here.
            DisposableEffect(Unit) { onDispose { drag.end(track.key) } }
        }
        SwipeableQueueRow(
            track = track,
            onClick = { onJumpTo(track.timelineIndex) },
            onLongPress = { onSongMenu(track.timelineIndex, track.song) },
            locked = locked,
            selection = selection,
            ready = ready,
            draggable = !locked,
            onDragStart = { drag.start(track.key, section) },
            onDrag = drag::drag,
            onDragEnd = { drag.end(track.key) },
            swipesEnabled = swipesEnabled && !held,
            reduceAnimation = reduceAnimation,
            canCommitSwipe = canCommitSwipe,
            commitSwipe = commitSwipe,
            modifier = when {
                held -> Modifier.alpha(0f)
                rows.changing -> presence
                else -> queueMotion(reduceAnimation, animateRowPlacement)
            },
        )
    }
}

private data class QueueSectionRows(
    val rendered: List<QueueTrack>,
    val presence: State<Float>,
    val changing: Boolean,
    val retiring: Boolean,
)

@Composable
private fun rememberQueueSectionRows(
    rows: List<QueueTrack>,
    reduceAnimation: Boolean,
    animateExit: Boolean = false,
): QueueSectionRows {
    if (reduceAnimation) return QueueSectionRows(rows, remember { mutableStateOf(1f) }, false, false)
    val live = rows.isNotEmpty()
    val presence = animateFloatAsState(if (live) 1f else 0f, queueHeadingRowsTween(entering = live), label = "queue section rows")
    val hasHeight by remember(presence) { derivedStateOf { presence.value > 0f } }
    val fullyVisible by remember(presence) { derivedStateOf { presence.value >= 1f } }
    // Repeat/AutoPlay can take away a full tail. A gesture already animates its own removal;
    // do not bring a swiped row back just to fade it out a second time.
    val lastRows = remember { arrayOf(emptyList<QueueTrack>()) }
    val retiring = !live && animateExit && hasHeight
    SideEffect { if (!retiring) lastRows[0] = rows }
    return QueueSectionRows(if (retiring) lastRows[0] else rows, presence, !live || !fullyVisible, retiring)
}

/** The wrapper owns swipe motion; the original row and its handle detector stay intact. */
@Composable
private fun SwipeableQueueRow(
    track: QueueTrack,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    locked: Boolean,
    swipesEnabled: Boolean,
    reduceAnimation: Boolean,
    canCommitSwipe: (QueueTrack, QueueSwipeAction) -> Boolean,
    commitSwipe: suspend (QueueTrack, QueueSwipeAction) -> Boolean,
    modifier: Modifier = Modifier,
    selection: QueueSelectionState? = null,
    ready: Boolean = true,
    draggable: Boolean = false,
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    if (selection?.active == true) {
        InlineQueueRow(
            song = track.song,
            onClick = { selection.toggle(track) },
            locked = locked || selection.busy,
            interactive = ready,
            selectionChecked = selection.isSelected(track),
            modifier = modifier,
        )
        return
    }
    QueueSwipeRow(
        track = track,
        enabled = swipesEnabled,
        reduceAnimation = reduceAnimation,
        canCommit = canCommitSwipe,
        onCommit = commitSwipe,
        modifier = modifier,
    ) { interactive ->
        // The handle survives ordinary recomposition; swipe visibility also
        // gates its detector. Its callbacks read live gates, not captured ones.
        val currentInteractive by rememberUpdatedState(interactive && ready)
        val currentDragStart by rememberUpdatedState(onDragStart)
        val currentDrag by rememberUpdatedState(onDrag)
        val currentDragEnd by rememberUpdatedState(onDragEnd)
        var handleDragging by remember(track.key) { mutableStateOf(false) }
        InlineQueueRow(
            song = track.song,
            onClick = { if (interactive) onClick() },
            onLongPress = { if (interactive) onLongPress() },
            locked = locked,
            interactive = ready,
            controlsVisible = interactive,
            draggable = draggable,
            onDragStart = {
                handleDragging = currentInteractive
                if (handleDragging) currentDragStart()
            },
            onDrag = { if (handleDragging) currentDrag(it) },
            onDragEnd = {
                if (handleDragging) currentDragEnd()
                handleDragging = false
            },
        )
    }
}

@Composable
private fun QueueHeading(
    title: String,
    reduceAnimation: Boolean,
    modifier: Modifier = Modifier,
    clearAtEnd: Boolean = false,
    trailing: @Composable (Boolean) -> Unit,
) {
    QueueHeadingLayout(modifier.fillMaxWidth(), reduceAnimation, actions = { animate ->
        QueueHeadingActions(clearAtEnd = clearAtEnd, animate = animate) { trailing(animate) }
    }) { width ->
        QueueHeadingText(title, width, MaterialTheme.typography.titleMedium, Color.White.copy(alpha = 0.75f), reduceAnimation)
    }
}

/** Only borrow a current-track display name when its recorded origin is the same. */
private fun contextSourceName(first: Song?, current: Song?): String? {
    if (first == null || first.playbackSourceType == PlaybackSourceType.QUEUE) return null
    fun displayName(song: Song): String? =
        song.playbackSource?.takeIf { it.isNotBlank() && it != song.playbackSourceId }
    val sourceId = first.playbackSourceId?.takeIf { it.isNotBlank() }
    return displayName(first) ?: current?.takeIf {
        sourceId != null && it.playbackSourceId == sourceId &&
            it.playbackSourceType == first.playbackSourceType
    }?.let(::displayName)
}

/** Keep the last visible copy during exit instead of animating through a fallback. */
@Composable
private fun <T> retainVisibleHeading(value: T, visible: Boolean): T {
    var last by remember { mutableStateOf(value) }
    SideEffect { if (visible) last = value }
    return if (visible) value else last
}

@Composable
private fun QueueSelectionHeading(
    standalone: Boolean,
    selection: QueueSelectionState?,
    state: QueueSelectionState,
    tracks: List<QueueTrack>,
    locked: Boolean,
    reduceAnimation: Boolean,
) {
    val visible = standalone || state.active
    AnimatedVisibility(
        visible = visible,
        enter = if (reduceAnimation) EnterTransition.None else queueHeadingEnter,
        exit = if (reduceAnimation) ExitTransition.None else queueHeadingExit,
        label = "queue selection heading",
    ) {
        QueueHeadingLayout(Modifier.fillMaxWidth().padding(bottom = 4.dp), reduceAnimation, actions = { animate ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueHeadingAction(state.active, animate) { interactive ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { state.selectAll(tracks) }, enabled = interactive && !state.busy && tracks.isNotEmpty()) {
                            Text(stringResource(Res.string.queue_select_all), color = Color.White)
                        }
                        IconButton(onClick = state::clear, enabled = interactive) {
                            Icon(Icons.Rounded.Close, stringResource(Res.string.queue_close_selection), tint = Color.White)
                        }
                    }
                }
                QueueHeadingAction(standalone && !state.active && selection != null, animate) { interactive ->
                    QueueSelectButton(locked, state::start, interactive)
                }
            }
        }) { width ->
            val title = if (state.active) stringResource(Res.string.queue_selected_count, state.selected(tracks).size)
            else stringResource(Res.string.queue)
            QueueHeadingText(retainVisibleHeading(title, visible), width, MaterialTheme.typography.titleLarge, Color.White, reduceAnimation)
        }
    }
}

/** The large heading belongs only to the first upcoming group, never to history. */
@Composable
private fun QueueSourceHeading(
    source: String,
    primary: Boolean,
    reduceAnimation: Boolean,
    clearAtEnd: Boolean = false,
    subtitleMaxLines: Int = 2,
    trailing: @Composable (Boolean) -> Unit,
) {
    QueueHeadingLayout(
        modifier = Modifier.fillMaxWidth().padding(
            top = if (primary) QUEUE_PRIMARY_HEADING_TOP_PADDING else 12.dp,
            bottom = 6.dp,
        ),
        reduceAnimation = reduceAnimation,
        textEndGap = 8.dp,
        anchorTextToTop = primary,
        actions = { animate -> QueueHeadingActions(clearAtEnd = clearAtEnd, animate = animate) { trailing(animate) } },
    ) { width ->
        Column {
            if (primary) {
                QueueHeadingText(
                    text = stringResource(Res.string.queue_continue_playing),
                    width = width,
                    // The title's weight at the subtitle's size, so the two read as one block.
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight,
                        letterSpacing = MaterialTheme.typography.bodyMedium.letterSpacing,
                    ),
                    color = Color.White,
                    reduceAnimation = reduceAnimation,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            QueueHeadingText(
                text = source,
                width = width,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.62f),
                reduceAnimation = reduceAnimation,
                maxLines = subtitleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QueueSectionHeadingActions(
    select: Boolean,
    clear: Boolean,
    add: Boolean,
    reserveAddSpace: Boolean,
    locked: Boolean,
    enabled: Boolean,
    animate: Boolean,
    onSelect: () -> Unit,
    onClear: () -> Unit,
    onAdd: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        QueueHeadingAction(select, animate) { interactive ->
            QueueSelectButton(locked, onSelect, interactive && enabled)
        }
        QueueHeadingAction(clear, animate, if (reserveAddSpace) Modifier.weight(1f, fill = false) else Modifier) { interactive ->
            val modifier = if (reserveAddSpace) Modifier.widthIn(max = 88.dp) else Modifier
            QueueClearButton(MaterialTheme.typography.labelLarge, locked, onClear, modifier, interactive && enabled)
        }
        QueueHeadingAction(add, animate) { interactive ->
            Box(if (reserveAddSpace) Modifier.padding(start = 4.dp) else Modifier) {
                QueueAddAllButton(locked, interactive && enabled, onAdd)
            }
        }
    }
}

@Composable
private fun QueueSelectButton(locked: Boolean, onSelect: () -> Unit, interactive: Boolean = true) {
    Box(
        modifier = Modifier.widthIn(max = 88.dp).heightIn(min = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = !locked && interactive, role = Role.Button, onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.queue_select),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = if (locked) 0.25f else 0.75f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Align the visible action edge without changing its touch target or a pair's spacing. */
@Composable
private fun QueueHeadingActions(
    clearAtEnd: Boolean = false,
    animate: Boolean = false,
    content: @Composable () -> Unit,
) {
    // Match the row's 20.dp handle: a 4.dp slot, relative offset, and 4/24 vector inset.
    val handleOffset = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 4.dp else (-4).dp
    val handleEndInset = 4.dp - handleOffset + 20.dp * (4f / 24f)
    val actionEndInset = if (clearAtEnd) {
        8.dp
    } else {
        // The add-all vector ends 3/24 inside its 20.dp box, centered in the button.
        val minimumSize = LocalMinimumInteractiveComponentSize.current
        val buttonSize = if (minimumSize.value > 40f) minimumSize else 40.dp
        (buttonSize - 20.dp) / 2 + 20.dp * (3f / 24f)
    }
    val targetOffset = actionEndInset - handleEndInset
    val offset = if (animate) animateDpAsState(targetOffset, queueHeadingTween(), label = "queue action edge").value
    else targetOffset
    Box(Modifier.offset(x = offset)) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueAddAllButton(locked: Boolean, interactive: Boolean, onClick: () -> Unit) {
    val label = stringResource(Res.string.queue_add_all_to_playlist)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip(containerColor = Color(0xFF282828), contentColor = Color.White) {
                Text(label, color = Color.White)
            }
        },
        state = rememberTooltipState(),
        focusable = false,
        enableUserInput = !locked && interactive,
    ) {
        IconButton(onClick = onClick, enabled = !locked && interactive) {
            Icon(
                Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = label,
                tint = Color.White.copy(alpha = if (locked) 0.25f else 0.75f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun QueueClearButton(style: TextStyle, locked: Boolean, onClear: () -> Unit, modifier: Modifier, interactive: Boolean) {
    Text(
        text = stringResource(Res.string.clear),
        style = style,
        color = Color.White.copy(alpha = if (locked) 0.25f else 0.75f),
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = !locked && interactive, onClick = onClear)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun StandaloneAutoplayHeading(
    hasTracks: Boolean,
    reduceAnimation: Boolean,
    trailing: @Composable (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            BitChordIcons.Infinity,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        QueueHeadingLayout(Modifier.weight(1f), reduceAnimation, actions = { animate ->
            QueueHeadingActions { trailing(animate) }
        }) { width ->
            Column {
                QueueHeadingText(stringResource(Res.string.autoplay), width, MaterialTheme.typography.titleMedium,
                    Color.White, reduceAnimation)
                QueueHeadingText(
                    text = stringResource(
                        if (hasTracks) Res.string.autoplay_queue_description else Res.string.autoplay_empty_description,
                    ),
                    width = width,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.55f),
                    reduceAnimation = reduceAnimation,
                )
            }
        }
    }
}

/**
 * How far in from either end of the queue a held row starts scrolling the list,
 * and how fast it scrolls once it is all the way at the edge.
 *
 * The zone is a shade deeper than the 28.dp the list fades out over, so the
 * list is already moving by the time the row begins to disappear into the fade
 * rather than only once it has. The speed at the edge is about six rows a
 * second: quick enough to cross a long queue without waiting on it, slow
 * enough to still read the titles going past and stop on the right one.
 */
private val QUEUE_EDGE_SCROLL_ZONE = 40.dp
private val QUEUE_EDGE_SCROLL_SPEED = 340.dp

/**
 * The pace, in pixels a second, to scroll a list at while a row occupying
 * [top] to [bottom] is held in a viewport spanning [viewportStart] to
 * [viewportEnd] — negative towards the start of the list, positive towards its
 * end, and zero while the row is clear of both edges.
 *
 * Ramped by how far into the [zone] the row has reached, so how fast the queue
 * goes by stays the user's to choose — but from a fifth of [speed] rather than
 * from nothing, since a row just inside the zone should visibly move the list
 * instead of creeping a pixel a second until it is pushed further. A viewport
 * too short to hold the row clear of both edges at once scrolls neither way,
 * rather than picking one arbitrarily and running away with it.
 */
fun edgeScrollSpeed(
    top: Float,
    bottom: Float,
    viewportStart: Int,
    viewportEnd: Int,
    zone: Float,
    speed: Float,
): Float {
    if (zone <= 0f) return 0f
    val intoStart = (viewportStart + zone) - top
    val intoEnd = bottom - (viewportEnd - zone)
    val reach = when {
        intoStart > 0f && intoEnd <= 0f -> -intoStart
        intoEnd > 0f && intoStart <= 0f -> intoEnd
        else -> return 0f
    }
    val ramp = speed * (0.2f + 0.8f * (abs(reach) / zone).coerceAtMost(1f))
    return if (reach < 0f) -ramp else ramp
}

@Composable
private fun rememberQueueDrag(
    listState: LazyListState,
    tracks: QueueTracks,
    onMove: (Int, Int) -> Unit,
    onActiveChange: (Boolean) -> Unit,
): QueueDrag {
    val drag = remember(listState) { QueueDrag(listState) }
    drag.tracks = tracks
    drag.onMove = onMove
    drag.onActiveChange = onActiveChange
    with(LocalDensity.current) {
        drag.edgeZone = QUEUE_EDGE_SCROLL_ZONE.toPx()
        drag.edgeSpeed = QUEUE_EDGE_SCROLL_SPEED.toPx()
    }
    // Held near either edge, the row scrolls the list under itself. The finger
    // stays put, so each frame's scroll is settled as if the list had moved and
    // the row hadn't — it swaps through the rows going past on the same terms.
    val direction = drag.autoScrollDir
    LaunchedEffect(drag, direction) {
        if (direction == 0) return@LaunchedEffect
        listState.scroll {
            var previous = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                // A dropped frame paid back in full lands as a lurch, so it isn't.
                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30f)
                previous = now
                // Nowhere left to scroll: let go of the list rather than spin.
                if (scrollBy(drag.autoScrollSpeed * seconds) == 0f) break
                drag.scrolled()
            }
        }
    }
    return drag
}

/**
 * The one drag [InlineQueue] can have at a time.
 *
 * Everything turns on [heldCenter], where the finger holds the row's centre in
 * the list's viewport. Only the finger moves it. Swaps are read off the live
 * layout against it, each sent to the player the moment the row crosses a
 * neighbour, and the row itself is drawn at [heldTop] by an overlay — never
 * from its own slot, which jumps a whole row the frame a swap lands.
 */
private class QueueDrag(private val listState: LazyListState) {
    var tracks = QueueTracks.EMPTY
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** See [PartySync.beginQueueDrag]: a jam hears about the reorder once, on drop. */
    var onActiveChange: (Boolean) -> Unit = {}

    /** [QUEUE_EDGE_SCROLL_ZONE] and [QUEUE_EDGE_SCROLL_SPEED], in pixels. */
    var edgeZone = 0f
    var edgeSpeed = 0f
    var bottomReservePx = 0

    /** The row being moved; null at rest. */
    var held by mutableStateOf<QueueTrack?>(null)
        private set

    /** Where the held row is drawn: its top in the viewport, kept on screen. */
    var heldTop by mutableFloatStateOf(0f)
        private set

    /** -1, 0 or 1 — state, because it starts and stops the scroll loop. */
    var autoScrollDir by mutableIntStateOf(0)
        private set

    /** Signed, px a second. Not state: only the loop reads it, once a frame. */
    var autoScrollSpeed = 0f
        private set

    private var section = QueueSection.USER
    private var heldCenter = 0f
    private var heldSize = 0

    /** Where the last swap sent will put the row, until the list shows it there. */
    private var awaiting: Int? = null

    fun start(key: String, section: QueueSection) {
        val track = tracks[section].firstOrNull { it.key == key } ?: return
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        this.section = section
        heldSize = item.size
        heldCenter = item.offset + item.size / 2f
        heldTop = item.offset.toFloat()
        awaiting = null
        held = track
        onActiveChange(true)
    }

    fun drag(deltaY: Float) = settle(deltaY)

    fun scrolled() = settle(0f)

    fun end(key: String) {
        if (held?.key != key) return
        held = null
        awaiting = null
        setAutoScroll(0f)
        onActiveChange(false)
    }

    private fun settle(deltaY: Float) {
        val key = held?.key ?: return
        val rows = tracks[section]
        val info = listState.layoutInfo
        val items = info.visibleItemsInfo
        val half = heldSize / 2f

        // Stopped at the ends of its own section where those are on screen,
        // rather than running on past them into rows it can't trade with.
        var center = heldCenter + deltaY
        rows.firstOrNull()?.let { first ->
            items.firstOrNull { it.key == first.key }?.let { center = center.coerceAtLeast(it.offset + half) }
        }
        rows.lastOrNull()?.let { last ->
            items.firstOrNull { it.key == last.key }?.let { center = center.coerceAtMost(it.offset + it.size - half) }
        }
        heldCenter = center
        val top = center - half
        val minTop = info.viewportStartOffset.toFloat()
        val viewportEnd = info.viewportEndOffset - info.afterContentPadding + bottomReservePx
        heldTop = top.coerceIn(minTop, (viewportEnd - heldSize).toFloat().coerceAtLeast(minTop))

        // Its slot is out of view: nothing to swap against until the list brings it back.
        val dragged = items.firstOrNull { it.key == key } ?: return setAutoScroll(0f)
        aimAutoScroll(top, key, rows)

        // A swap already sent but not laid out yet — deciding another off the
        // old layout would send the same one twice.
        awaiting?.let {
            if (dragged.index != it) return
            awaiting = null
        }
        val target = items
            .filter { item -> item.key != key && rows.any { it.key == item.key } }
            .minByOrNull { abs(it.offset + it.size / 2f - center) }
            ?: return
        // Half a row of overlap per swap, so a row isn't traded back and forth
        // over a single pixel of travel.
        if (abs(center - (target.offset + target.size / 2f)) > target.size / 2f) return
        // LazyColumn keeps its place by the key of its first visible row; move
        // that row while there's list above it and the whole list follows it
        // along by a row. Waiting a few frames for the scroll to bring in the
        // next row up avoids it.
        if (target.index == listState.firstVisibleItemIndex && listState.canScrollBackward) return
        val from = rows.firstOrNull { it.key == key }?.timelineIndex ?: return
        val to = rows.firstOrNull { it.key == target.key }?.timelineIndex ?: return
        onMove(from, to)
        awaiting = target.index
    }

    /** Only while there's a row that way to trade with, and list left to scroll. */
    private fun aimAutoScroll(top: Float, key: String, rows: List<QueueTrack>) {
        val info = listState.layoutInfo
        val speed = edgeScrollSpeed(
            top = top,
            bottom = top + heldSize,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset - info.afterContentPadding + bottomReservePx,
            zone = edgeZone,
            speed = edgeSpeed,
        )
        val blocked = when {
            speed < 0f -> rows.firstOrNull()?.key == key || !listState.canScrollBackward
            speed > 0f -> rows.lastOrNull()?.key == key || !listState.canScrollForward
            else -> true
        }
        setAutoScroll(if (blocked) 0f else speed)
    }

    private fun setAutoScroll(speed: Float) {
        autoScrollSpeed = speed
        val direction = when {
            speed > 0f -> 1
            speed < 0f -> -1
            else -> 0
        }
        if (autoScrollDir != direction) autoScrollDir = direction
    }
}

/** The held menu keeps the row's metadata, but not its queue editing controls. */
@Composable
fun QueueSongPreview(song: Song) {
    InlineQueueRow(song = song, onClick = {}, preview = true)
}

@Composable
private fun InlineQueueRow(
    song: Song,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    selectionChecked: Boolean? = null,
    preview: Boolean = false,
    modifier: Modifier = Modifier,
    /** @see InlineQueue */
    locked: Boolean = false,
    /** Reserve control slots while this row swipes, but hide and disable them. */
    controlsVisible: Boolean = true,
    /** Shows the handle; drags on it go to the callbacks below. */
    draggable: Boolean = false,
    /** The copy drawn under the finger while the row is being moved. */
    lifted: Boolean = false,
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
    interactive: Boolean = true,
) {
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr

    val handle: @Composable () -> Unit = {
        if (draggable) {
            Icon(
                Icons.Rounded.DragHandle,
                contentDescription = stringResource(Res.string.drag_to_reorder),
                tint = Color.White.copy(alpha = 0.4f),
                modifier = Modifier
                    .size(20.dp)
                    .alpha(if (controlsVisible) 1f else 0f)
                    .then(if (controlsVisible) Modifier else Modifier.clearAndSetSemantics {})
                    .offset(x = if (ltr) 4.dp else (-4).dp)
                    .pointerInput(controlsVisible, interactive) {
                        if (!controlsVisible || !interactive) return@pointerInput
                        detectDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                            onDrag = { change, amount ->
                                change.consume()
                                onDrag(amount.y)
                            },
                        )
                    },
            )
            Spacer(Modifier.width(4.dp))
        } else if (ltr) {
            Spacer(Modifier.width(24.dp))
        }
    }
    val mark = rememberEpisodeMark(song)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .episodeMarkSemantics(episodeMarkDescription(mark))
            .clip(RoundedCornerShape(8.dp))
            .background(if (lifted || selectionChecked == true) Color.White.copy(alpha = 0.06f) else Color.Transparent)
            // Disabled rather than ignored: a tap that ripples and then does
            // nothing reads as the app having missed it.
            .then(
                if (!interactive) Modifier
                else if (selectionChecked != null) Modifier.clickable(enabled = !locked, onClick = onClick)
                else Modifier.longPressMenuClickable(enabled = !locked, onClick = onClick, onLongClick = onLongPress),
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionChecked != null) {
            Checkbox(
                checked = selectionChecked,
                onCheckedChange = { onClick() },
                enabled = !locked && interactive,
                modifier = Modifier.size(32.dp),
            )
        } else if (!preview && !ltr) {
            handle()
        }
        Box(Modifier.trackArtSize(44.dp, song.isVideo)) {
            AsyncImage(
                model = rememberRemoteArtworkUrl(song),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(6.dp))
                    .thumbnailBorder(RoundedCornerShape(6.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
            )
            EpisodeProgressBar(mark)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ExplicitSongTitle(
                song = song,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.92f),
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PlayedTick(mark, Color.White.copy(alpha = 0.55f))
        when {
            selectionChecked != null -> Spacer(Modifier.width(24.dp))
            !preview -> handle()
        }
    }
}
