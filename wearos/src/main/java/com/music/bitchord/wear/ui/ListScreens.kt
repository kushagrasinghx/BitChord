package com.music.bitchord.wear.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.music.bitchord.wear.R
import com.music.bitchord.wear.WearProtocol as P
import com.music.bitchord.wear.data.BrowseRow
import com.music.bitchord.wear.data.BrowseState
import com.music.bitchord.wear.data.NowPlaying
import com.music.bitchord.wear.data.PhoneOutput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.music.bitchord.wear.data.PhoneLink
import com.music.bitchord.wear.data.Queue
import com.music.bitchord.wear.data.QueueRow

/**
 * Up Next. Text first, thumbnails a beat later — see PhoneLink.applyQueue —
 * and asked for again whenever the playing track changes, so the list is never
 * the one from two songs ago.
 */
@Composable
fun QueueScreen(
    queue: Queue?,
    playingId: String?,
    onRequest: () -> Unit,
    onPlay: (Int) -> Unit,
) {
    LaunchedEffect(playingId) { onRequest() }
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    val live = queue?.takeIf { playingId == null || it.mediaId == playingId } ?: queue

    ScreenScaffold(scrollState = state) { padding ->
        ScalingLazyColumn(
            state = state,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.background(Color.Black),
        ) {
            item(key = "header") { Header(stringResource(R.string.up_next)) }
            when {
                live == null -> item(key = "loading") { Hint(stringResource(R.string.loading)) }
                live.rows.isEmpty() -> item(key = "empty") { Hint(stringResource(R.string.queue_empty)) }
                else -> items(live.rows, key = { it.index }) { row ->
                    QueueCell(
                        row = row,
                        isCurrent = row.index == live.currentIndex,
                        isPast = row.index < live.currentIndex,
                        onClick = { onPlay(row.index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueCell(row: QueueRow, isCurrent: Boolean, isPast: Boolean, onClick: () -> Unit) {
    Cell(onClick = onClick, dimmed = isPast) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Color.White.copy(alpha = 0.10f)),
        ) {
            row.art?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (isCurrent) {
                Text(
                    text = stringResource(R.string.playing_now).uppercase(),
                    style = WearType.caption,
                    color = AccentRed,
                    maxLines = 1,
                )
            }
            Text(
                text = row.title,
                style = WearType.row,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.artist,
                style = WearType.rowSub,
                color = Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Love, output, shuffle and repeat, with the state each is in on the phone. */
@Composable
fun MoreScreen(
    np: NowPlaying?,
    link: PhoneLink,
    onOpenOutput: () -> Unit,
) {
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    val onWatch by link.watchSpeaker.collectAsStateWithLifecycle()
    ScreenScaffold(scrollState = state) { padding ->
        ScalingLazyColumn(
            state = state,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.background(Color.Black),
        ) {
            item(key = "header") { Header(stringResource(R.string.more)) }
            if (np?.canLike == true) item(key = "love") {
                ToggleCell(
                    icon = if (np.liked) R.drawable.ic_heart_filled else R.drawable.ic_heart,
                    label = stringResource(if (np.liked) R.string.loved else R.string.love),
                    value = null,
                    active = np.liked,
                    activeTint = AccentRed,
                    onClick = link::toggleLike,
                )
            }
            item(key = "output") {
                ToggleCell(
                    icon = if (onWatch) R.drawable.ic_watch else R.drawable.ic_phone,
                    label = stringResource(R.string.output),
                    value = stringResource(if (onWatch) R.string.this_watch else R.string.on_phone_output),
                    active = false,
                    onClick = onOpenOutput,
                )
            }
            if (np == null) {
                item(key = "none") { Hint(stringResource(R.string.nothing_playing)) }
                return@ScalingLazyColumn
            }
            item(key = "shuffle") {
                ToggleCell(
                    icon = R.drawable.ic_shuffle,
                    label = stringResource(R.string.shuffle),
                    value = stringResource(if (np.shuffle) R.string.on else R.string.off),
                    active = np.shuffle,
                    onClick = link::toggleShuffle,
                )
            }
            item(key = "repeat") {
                ToggleCell(
                    icon = R.drawable.ic_repeat,
                    label = stringResource(R.string.repeat),
                    value = stringResource(
                        when (np.repeatMode) {
                            PhoneLink.REPEAT_ALL -> R.string.repeat_all
                            PhoneLink.REPEAT_ONE -> R.string.repeat_one
                            else -> R.string.repeat_off
                        },
                    ),
                    active = np.repeatMode != PhoneLink.REPEAT_OFF,
                    badge = if (np.repeatMode == PhoneLink.REPEAT_ONE) "1" else null,
                    onClick = link::cycleRepeat,
                )
            }
        }
    }
}

@Composable
private fun ToggleCell(
    @DrawableRes icon: Int,
    label: String,
    value: String?,
    active: Boolean,
    onClick: () -> Unit,
    activeTint: Color? = null,
    badge: String? = null,
) {
    Cell(onClick = onClick) {
        // On: a filled disc, as the phone's player highlights shuffle and repeat.
        val disc = when {
            !active -> Color.White.copy(alpha = 0.12f)
            activeTint != null -> activeTint.copy(alpha = 0.20f)
            else -> Color.White
        }
        val glyph = when {
            !active -> Color.White
            activeTint != null -> activeTint
            else -> Color.Black
        }
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(disc),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = glyph, modifier = Modifier.size(18.dp))
            if (badge != null) {
                Text(
                    text = badge,
                    style = WearType.caption.copy(fontSize = WearType.caption.fontSize * 0.8f),
                    color = glyph,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = WearType.row,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(text = value, style = WearType.rowSub, color = Secondary, maxLines = 1)
        }
    }
}

/** A grouped cell: the phone's settings rows, rounded for a round screen. */
@Composable
private fun Cell(
    onClick: () -> Unit,
    dimmed: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (dimmed) 0.5f else 1f }
            .clip(RoundedCornerShape(22.dp))
            .background(if (pressed) Color(0xFF2C2C2E) else Cell)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(PaddingValues(horizontal = 12.dp, vertical = 9.dp)),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun Header(text: String) {
    Text(
        text = text,
        style = WearType.header,
        color = Color.White,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 2.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = WearType.subtitle,
        color = Secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
    )
}

/**
 * Library browser backed by the phone's MediaLibrarySession. Used both for
 * the root Library page inside the pager and for nested folders (Playlists,
 * Liked Songs, Downloads, On Device, Explore, and individual playlists/albums).
 */
@Composable
fun LibraryScreen(
    parentId: String,
    title: String,
    link: PhoneLink,
    onOpenFolder: (mediaId: String, title: String) -> Unit,
    onPlayItem: (mediaId: String) -> Unit,
    focused: Boolean = true,
) {
    val browseMap by link.browse.collectAsStateWithLifecycle()
    val entry = browseMap[parentId] ?: BrowseState()
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(parentId) {
        if (!entry.loaded || parentId == P.BROWSE_ROOT) {
            link.requestBrowse(parentId, page = 0)
        }
    }
    LaunchedEffect(focused) {
        if (focused) runCatching { focusRequester.requestFocus() }
    }

    ScreenScaffold(scrollState = state) { padding ->
        Box(Modifier.fillMaxSize().background(Color.Black)) {
        ScalingLazyColumn(
            state = state,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable(),
        ) {
            item(key = "header") { Header(title) }

            when {
                entry.rows.isEmpty() && entry.loading -> item(key = "loading") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.loading), style = WearType.rowSub, color = Secondary)
                    }
                }
                entry.rows.isEmpty() && entry.error != null -> {
                    item(key = "error") { Hint(browseErrorText(entry.error)) }
                    item(key = "retry") {
                        ToggleCell(
                            icon = R.drawable.ic_library,
                            label = stringResource(R.string.retry),
                            value = null,
                            active = false,
                            onClick = { link.requestBrowse(parentId, page = 0) },
                        )
                    }
                }
                entry.rows.isEmpty() && entry.loaded -> item(key = "empty") {
                    Hint(stringResource(R.string.library_empty))
                }
                else -> {
                    itemsIndexed(entry.rows, key = { index, row -> "${row.mediaId}#$index" }) { index, row ->
                        val prevGroup = entry.rows.getOrNull(index - 1)?.group.orEmpty()
                        Column(Modifier.fillMaxWidth()) {
                            if (row.group.isNotEmpty() && row.group != prevGroup) {
                                Text(
                                    text = row.group.uppercase(),
                                    style = WearType.caption,
                                    color = Secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
                                )
                            }
                            val folderTitle = if (row.mediaId == P.BROWSE_ALBUMS) stringResource(R.string.albums) else row.title
                            BrowseItemCell(
                                row = row,
                                onClick = {
                                    when {
                                        row.browsable -> onOpenFolder(row.mediaId, folderTitle)
                                        row.playable -> onPlayItem(row.mediaId)
                                    }
                                },
                            )
                        }
                    }
                    if (entry.hasMore) {
                        item(key = "load_more") {
                            Cell(
                                onClick = {
                                    if (!entry.loadingMore) {
                                        link.requestBrowse(parentId, page = entry.page + 1)
                                    }
                                },
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (entry.loadingMore) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                    } else {
                                        Text(
                                            text = stringResource(R.string.load_more),
                                            style = WearType.row,
                                            color = Color.White,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Keep the curved clock legible when rows scroll underneath it.
        Box(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 0f)))),
        )
        }
    }
}

@Composable
private fun browseErrorText(code: String): String = when (code) {
    P.ERR_NO_PHONE -> stringResource(R.string.no_phone_title)
    P.ERR_PLAYER_UNAVAILABLE -> stringResource(R.string.browse_player_unavailable)
    P.ERR_LOAD_FAILED -> stringResource(R.string.browse_load_failed)
    P.ERR_SIGN_IN -> stringResource(R.string.sign_in_required)
    else -> code
}

@Composable
private fun BrowseItemCell(row: BrowseRow, onClick: () -> Unit) {
    if (!row.browsable && !row.playable) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = row.title,
                style = WearType.row,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            if (row.subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = row.subtitle,
                    style = WearType.rowSub,
                    color = Secondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    val displayTitle = if (row.mediaId == P.BROWSE_ALBUMS) stringResource(R.string.albums) else row.title
    val isShuffle = row.mediaId.startsWith("auto-shuffle:")
    val iconRes = when {
        isShuffle -> R.drawable.ic_shuffle
        row.mediaId == "liked" -> R.drawable.ic_heart_filled
        row.mediaId == "quick_picks" -> R.drawable.ic_music_note
        row.mediaId == "recents" -> R.drawable.ic_history
        row.mediaId == "playlists" -> R.drawable.ic_queue
        row.mediaId == P.BROWSE_ALBUMS || row.mediaId.startsWith("browse:MPREb_") -> R.drawable.ic_album
        row.mediaId == "downloads" -> R.drawable.ic_download
        row.mediaId == "local_music" -> R.drawable.ic_folder
        row.mediaId == "explore" -> R.drawable.ic_explore
        row.mediaId == "party" -> R.drawable.ic_headphones
        row.browsable -> R.drawable.ic_folder
        else -> R.drawable.ic_music_note
    }
    val iconBg = when {
        isShuffle -> AccentRed
        row.mediaId == "liked" -> AccentRed.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val iconTint = when {
        row.mediaId == "liked" -> AccentRed
        else -> Color.White
    }

    Cell(onClick = onClick) {
        if (row.art != null) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.White.copy(alpha = 0.10f)),
            ) {
                Image(
                    bitmap = row.art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(34.dp),
                )
            }
        } else {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = displayTitle,
                style = WearType.row,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.subtitle.isNotBlank()) {
                Text(
                    text = row.subtitle,
                    style = WearType.rowSub,
                    color = Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (row.browsable) {
            Spacer(Modifier.width(4.dp))
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = Secondary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/**
 * Where the music plays: this watch, or any output the phone has. Picking the
 * watch hands the queue over from the phone; picking a phone output while the
 * watch plays hands it back, through that output.
 */
@Composable
fun OutputScreen(link: PhoneLink, onDone: () -> Unit) {
    LaunchedEffect(Unit) { link.requestOutputs() }
    val outputs by link.outputs.collectAsStateWithLifecycle()
    val onWatch by link.watchSpeaker.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    ScreenScaffold(scrollState = state) { padding ->
        ScalingLazyColumn(
            state = state,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.background(Color.Black),
        ) {
            item(key = "header") { Header(stringResource(R.string.output)) }
            item(key = "watch") {
                OutputCell(
                    icon = R.drawable.ic_watch,
                    label = stringResource(R.string.this_watch),
                    detail = stringResource(R.string.watch_speaker),
                    selected = onWatch,
                    onClick = {
                        link.playOnWatch(context)
                        onDone()
                    },
                )
            }
            val list = outputs
            if (list == null) {
                item(key = "loading") { Hint(stringResource(R.string.loading)) }
            } else {
                items(list, key = { "out-${it.id}" }) { output ->
                    OutputCell(
                        icon = when (output.kind) {
                            "PHONE" -> R.drawable.ic_speaker
                            "WIRED", "BLUETOOTH", "USB" -> R.drawable.ic_headphones
                            else -> R.drawable.ic_phone
                        },
                        label = outputLabel(output),
                        detail = stringResource(R.string.on_phone_output),
                        selected = output.active && !onWatch,
                        onClick = {
                            link.playOnPhone(output)
                            onDone()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun outputLabel(output: PhoneOutput): String = output.name.takeIf(String::isNotBlank) ?: stringResource(
    when (output.kind) {
        "PHONE" -> R.string.phone_speaker
        "WIRED" -> R.string.wired_headphones
        "USB" -> R.string.usb_audio
        "HDMI" -> R.string.hdmi
        else -> R.string.other_output
    },
)

@Composable
private fun OutputCell(
    @DrawableRes icon: Int,
    label: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Cell(onClick = onClick) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (selected) Color.White else Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = if (selected) Color.Black else Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = WearType.row, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = WearType.rowSub, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
