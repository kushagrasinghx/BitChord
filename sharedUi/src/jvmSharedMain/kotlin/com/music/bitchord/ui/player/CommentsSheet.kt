package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.data.comments.CommentPage
import com.music.bitchord.data.comments.CommentSort
import com.music.bitchord.data.comments.YtComment
import com.music.bitchord.data.comments.YouTubeCommentsRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/**
 * Read-only YouTube comments for the track that is playing, in the same
 * frosted drawer as the player's other sheets.
 *
 * A song with no linked video, and a video that simply has no comments, both
 * land on the empty line.
 */
@Composable
internal fun CommentsSheet(
    song: Song,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val videoId = YouTubeCommentsRepository.videoIdFor(song)
    val scope = rememberCoroutineScope()
    val model = remember(videoId) { CommentsModel(videoId, scope) }
    DisposableEffect(model) {
        onDispose { model.close() }
    }
    val ui = model.ui
    val reduceMotion by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val title = ui.countLabel?.let { stringResource(Res.string.comments_with_count, it) }
        ?: stringResource(Res.string.comments)

    PlayerDrawer(
        hazeState = hazeState,
        title = title,
        onDismiss = onDismiss,
        maxHeight = 680.dp,
        contentOwnsScroll = true,
        modifier = modifier,
    ) {
        AnimatedVisibility(
            visible = ui.sorts.isNotEmpty(),
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(220)) + expandVertically(),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(140)) + shrinkVertically(),
        ) {
            SortRow(
                sorts = ui.sorts,
                selectedToken = ui.selectedToken,
                onSelect = model::selectSort,
            )
        }
        AnimatedContent(
            targetState = ui.phase,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                if (reduceMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    (fadeIn(tween(240)) + slideInVertically { it / 12 }) togetherWith
                        (fadeOut(tween(160)) + slideOutVertically { -it / 14 })
                }
            },
            label = "commentsPhase",
        ) { phase ->
            when (phase) {
                CommentsPhase.Loading -> CommentSkeleton(reduceMotion)
                CommentsPhase.Error -> CenteredNotice {
                    Text(
                        text = stringResource(Res.string.comments_error),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    GlassTextButton(
                        label = stringResource(Res.string.comments_retry),
                        onClick = model::retry,
                    )
                }
                CommentsPhase.Empty -> CenteredNotice {
                    Text(
                        text = stringResource(Res.string.comments_empty),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                }
                CommentsPhase.Ready -> CommentList(
                    ui = ui,
                    reduceMotion = reduceMotion,
                    onToggleReplies = model::toggleReplies,
                    onLoadMoreReplies = model::loadMoreReplies,
                    onLoadMore = model::loadMore,
                )
            }
        }
    }
}

@Composable
private fun SortRow(
    sorts: List<CommentSort>,
    selectedToken: String?,
    onSelect: (CommentSort) -> Unit,
) {
    val haptics = rememberHaptics()
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        sorts.forEach { sort ->
            val selected = sort.token == selectedToken
            val fill by animateFloatAsState(
                targetValue = if (selected) 0.18f else 0.07f,
                animationSpec = tween(220),
                label = "sortChip",
            )
            Text(
                text = sort.label,
                color = Color.White.copy(alpha = if (selected) 1f else 0.7f),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .clip(ROW_SHAPE)
                    .background(Color.White.copy(alpha = fill))
                    .clickable {
                        haptics.play(Haptic.Select)
                        onSelect(sort)
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentList(
    ui: CommentsUi,
    reduceMotion: Boolean,
    onToggleReplies: (YtComment) -> Unit,
    onLoadMoreReplies: (String) -> Unit,
    onLoadMore: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(ui.comments, key = { it.id }) { comment ->
            CommentRow(
                comment = comment,
                replies = ui.replies[comment.id],
                reduceMotion = reduceMotion,
                onToggleReplies = { onToggleReplies(comment) },
                onLoadMoreReplies = { onLoadMoreReplies(comment.id) },
                modifier = if (reduceMotion) Modifier else Modifier.animateItem(),
            )
        }
        item(key = "footer") {
            when {
                ui.loadingMore -> SkeletonCard(shimmerBrush(false))
                ui.moreError -> Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.comments_load_more_error),
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    GlassTextButton(
                        label = stringResource(Res.string.comments_retry),
                        onClick = onLoadMore,
                    )
                }
                ui.nextToken != null -> GlassTextButton(
                    label = stringResource(Res.string.comments_load_more),
                    onClick = onLoadMore,
                    fillWidth = true,
                )
            }
        }
    }
}

@Composable
private fun CommentRow(
    comment: YtComment,
    replies: ThreadReplies?,
    reduceMotion: Boolean,
    onToggleReplies: () -> Unit,
    onLoadMoreReplies: () -> Unit,
    modifier: Modifier = Modifier,
    nested: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = if (nested) 16.dp else 0.dp)
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = if (nested) 0.045f else 0.07f))
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Avatar(comment.author, comment.avatarUrl)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = comment.author,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (comment.text.isNotBlank()) {
                Text(
                    text = comment.text,
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Row(
                modifier = Modifier.padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (comment.published.isNotBlank()) {
                    Text(
                        text = comment.published,
                        color = Color.White.copy(alpha = 0.5f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Icon(
                    imageVector = Icons.Rounded.ThumbUp,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = comment.likeCount,
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            val canExpand = comment.repliesToken != null || replies != null
            if (canExpand || comment.replyLabel != null) {
                val open = replies?.open == true && replies.comments.isNotEmpty()
                val label = when {
                    open -> stringResource(Res.string.comments_hide_replies)
                    else -> comment.replyLabel ?: stringResource(Res.string.comments_show_replies)
                }
                Text(
                    text = label,
                    color = Color.White.copy(alpha = if (canExpand) 0.9f else 0.55f),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .clip(ROW_SHAPE)
                        .clickable(enabled = canExpand, onClick = onToggleReplies)
                        .padding(vertical = 2.dp),
                )
            }
            if (replies?.loading == true) {
                Spacer(Modifier.height(8.dp))
                SkeletonCard(shimmerBrush(reduceMotion), compact = true)
            }
            if (replies?.error == true && replies.comments.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                GlassTextButton(
                    label = stringResource(Res.string.comments_retry),
                    onClick = onToggleReplies,
                )
            }
            AnimatedVisibility(
                visible = replies?.open == true && replies.comments.isNotEmpty(),
                enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(120)) + shrinkVertically(tween(180)),
            ) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    replies?.comments.orEmpty().forEach { reply ->
                        CommentRow(
                            comment = reply,
                            replies = null,
                            reduceMotion = reduceMotion,
                            onToggleReplies = {},
                            onLoadMoreReplies = {},
                            nested = true,
                        )
                    }
                    val thread = replies
                    if (thread != null && thread.nextToken != null && !thread.loadingMore) {
                        GlassTextButton(
                            label = stringResource(Res.string.comments_load_more),
                            onClick = onLoadMoreReplies,
                            fillWidth = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Avatar(author: String, url: String?) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = author.removePrefix("@").take(1).uppercase(),
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.labelLarge,
        )
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(40.dp).clip(CircleShape),
            )
        }
    }
}

@Composable
private fun CenteredNotice(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        content()
    }
}

@Composable
private fun GlassTextButton(
    label: String,
    onClick: () -> Unit,
    fillWidth: Boolean = false,
) {
    val haptics = rememberHaptics()
    Text(
        text = label,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = 0.08f))
            .clickable {
                haptics.play(Haptic.Tap)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

@Composable
private fun CommentSkeleton(reduceMotion: Boolean) {
    val brush = shimmerBrush(reduceMotion)
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(6) {
            SkeletonCard(brush)
        }
    }
}

@Composable
private fun SkeletonCard(brush: Brush, compact: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(if (compact) 28.dp else 40.dp)
                .clip(CircleShape)
                .background(brush),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(0.38f).height(12.dp).clip(ROW_SHAPE).background(brush))
            Box(Modifier.fillMaxWidth().height(12.dp).clip(ROW_SHAPE).background(brush))
            if (!compact) {
                Box(Modifier.fillMaxWidth(0.72f).height(12.dp).clip(ROW_SHAPE).background(brush))
            }
        }
    }
}

@Composable
private fun shimmerBrush(reduceMotion: Boolean): Brush {
    if (reduceMotion) return SolidColor(Color.White.copy(alpha = 0.10f))
    val transition = rememberInfiniteTransition(label = "commentShimmer")
    val shift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1100, easing = LinearEasing)),
        label = "commentShimmerShift",
    )
    return Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.05f),
            Color.White.copy(alpha = 0.20f),
            Color.White.copy(alpha = 0.05f),
        ),
        start = Offset(shift - 320f, 0f),
        end = Offset(shift, 48f),
    )
}

private enum class CommentsPhase { Loading, Ready, Empty, Error }

private data class ThreadReplies(
    val open: Boolean = true,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val comments: List<YtComment> = emptyList(),
    val nextToken: String? = null,
    val error: Boolean = false,
)

private data class CommentsUi(
    val phase: CommentsPhase = CommentsPhase.Loading,
    val comments: List<YtComment> = emptyList(),
    val sorts: List<CommentSort> = emptyList(),
    val selectedToken: String? = null,
    val countLabel: String? = null,
    val nextToken: String? = null,
    val loadingMore: Boolean = false,
    val moreError: Boolean = false,
    val replies: Map<String, ThreadReplies> = emptyMap(),
)

private class CommentsModel(
    private val videoId: String?,
    parent: CoroutineScope,
) {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + job)
    var ui by mutableStateOf(CommentsUi())
        private set
    private var generation = 0

    init {
        if (videoId == null) ui = ui.copy(phase = CommentsPhase.Empty)
        else reload(sortToken = null)
    }

    fun close() {
        job.cancel()
    }

    fun retry() = reload(ui.selectedToken)

    fun selectSort(sort: CommentSort) {
        if (sort.token == ui.selectedToken && ui.phase == CommentsPhase.Ready) return
        reload(sort.token)
    }

    fun loadMore() {
        val token = ui.nextToken ?: return
        if (ui.loadingMore || ui.phase != CommentsPhase.Ready) return
        val gen = generation
        ui = ui.copy(loadingMore = true, moreError = false)
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { YouTubeCommentsRepository.page(token) }
                if (gen != generation) return@launch
                ui = ui.copy(
                    comments = (ui.comments + page.comments).distinctBy { it.id },
                    nextToken = page.continuation,
                    loadingMore = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gen != generation) return@launch
                ui = ui.copy(loadingMore = false, moreError = true)
            }
        }
    }

    fun toggleReplies(comment: YtComment) {
        val current = ui.replies[comment.id]
        if (current != null && (current.comments.isNotEmpty() || current.loading)) {
            if (!current.loading) {
                ui = ui.copy(replies = ui.replies + (comment.id to current.copy(open = !current.open, error = false)))
            }
            return
        }
        val token = comment.repliesToken ?: return
        loadReplies(comment.id, token, append = false)
    }

    fun loadMoreReplies(commentId: String) {
        val current = ui.replies[commentId] ?: return
        val token = current.nextToken ?: return
        if (current.loadingMore) return
        loadReplies(commentId, token, append = true)
    }

    private fun loadReplies(commentId: String, token: String, append: Boolean) {
        val gen = generation
        val existing = ui.replies[commentId]
        ui = ui.copy(
            replies = ui.replies + (
                commentId to (existing ?: ThreadReplies()).copy(
                    open = true,
                    loading = !append,
                    loadingMore = append,
                    error = false,
                )
                ),
        )
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { YouTubeCommentsRepository.page(token) }
                if (gen != generation) return@launch
                val prior = if (append) ui.replies[commentId]?.comments.orEmpty() else emptyList()
                ui = ui.copy(
                    replies = ui.replies + (
                        commentId to ThreadReplies(
                            open = true,
                            comments = (prior + page.comments).distinctBy { it.id },
                            nextToken = page.continuation,
                        )
                        ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gen != generation) return@launch
                val prior = ui.replies[commentId]
                ui = ui.copy(
                    replies = ui.replies + (
                        commentId to (prior ?: ThreadReplies()).copy(
                            open = true,
                            loading = false,
                            loadingMore = false,
                            error = true,
                        )
                        ),
                )
            }
        }
    }

    private fun reload(sortToken: String?) {
        val id = videoId ?: return
        val gen = ++generation
        ui = ui.copy(
            phase = CommentsPhase.Loading,
            comments = emptyList(),
            nextToken = null,
            loadingMore = false,
            moreError = false,
            replies = emptyMap(),
            selectedToken = sortToken ?: ui.selectedToken,
        )
        val keptSorts = ui.sorts
        val keptCount = ui.countLabel
        scope.launch {
            try {
                val sorts: List<CommentSort>
                val count: String?
                val selected: String?
                val page: CommentPage
                if (sortToken == null) {
                    val result = withContext(Dispatchers.IO) { YouTubeCommentsRepository.open(id) }
                    sorts = result.entry.sorts
                    count = result.entry.countLabel
                    selected = result.entry.sorts.firstOrNull { it.selected }?.token ?: result.entry.continuation
                    page = result.page
                } else {
                    sorts = keptSorts
                    count = keptCount
                    selected = sortToken
                    page = withContext(Dispatchers.IO) { YouTubeCommentsRepository.page(sortToken) }
                }
                if (gen != generation) return@launch
                ui = CommentsUi(
                    phase = if (page.comments.isEmpty()) CommentsPhase.Empty else CommentsPhase.Ready,
                    comments = page.comments,
                    sorts = sorts,
                    selectedToken = selected,
                    countLabel = count,
                    nextToken = page.continuation,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gen != generation) return@launch
                ui = ui.copy(phase = CommentsPhase.Error)
            }
        }
    }
}
