package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.CustomLyrics
import com.music.bitchord.data.lyrics.CustomLyricsFormat
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.LyricsProviderState
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import dev.chrisbanes.haze.HazeState
import org.jetbrains.compose.resources.stringResource

private sealed interface EditorOrigin {
    val trackId: String

    data class AddNew(override val trackId: String) : EditorOrigin
    data class EditCustom(override val trackId: String) : EditorOrigin
    data class EditProvider(
        override val trackId: String,
        val source: LyricsSource,
        val initialText: String,
    ) : EditorOrigin
}

/**
 * Manual provider chooser for the lyrics half-player.
 *
 * It deliberately uses [PlayerDrawer], [ROW_SHAPE], and the same row geometry
 * as [AudioOutputSheet], so it behaves like another player destination rather
 * than a settings dialog. A row that the automatic lookup already completed is
 * entirely local: hits switch immediately and misses cannot be requested twice.
 */
@Composable
internal fun LyricsProviderSheet(
    hazeState: HazeState,
    currentSource: LyricsSource?,
    states: Map<LyricsSource, LyricsProviderState>,
    onSelect: (LyricsSource) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    trackId: String = "",
    hasCustomLyrics: Boolean = false,
    usingCustomLyrics: Boolean = false,
    customLyricsRaw: String? = null,
    onSelectCustomLyrics: (() -> Unit)? = null,
    onSaveCustomLyrics: ((String, String) -> Boolean)? = null,
    onDeleteCustomLyrics: ((String) -> Unit)? = null,
    providerLyricsText: ((LyricsSource) -> String?)? = null,
) {
    val savedOrder by PlayerSettings.lyricsSourceOrder.collectAsStateWithLifecycle()
    val sources = remember(savedOrder) { LyricsSource.ordered(savedOrder) }
    var requestedSource by remember(trackId) { mutableStateOf<LyricsSource?>(null) }
    var editorOrigin by remember { mutableStateOf<EditorOrigin?>(null) }
    var draft by remember { mutableStateOf("") }
    var showHelp by remember { mutableStateOf(false) }
    val showingEditor = editorOrigin != null

    val importErrorText = stringResource(Res.string.custom_lyrics_import_error)
    val pickLyricsFile = rememberLyricsFilePicker(
        onLoaded = { content -> draft = content },
        onError = { PlayerPlatform.host.showMessage(importErrorText) },
    )

    PlayerBackHandler(enabled = showingEditor) {
        editorOrigin = null
    }

    LaunchedEffect(currentSource, requestedSource) {
        if (requestedSource != null && currentSource == requestedSource) onDismiss()
    }

    val drawerTitle = when (val origin = editorOrigin) {
        null -> stringResource(Res.string.choose_lyrics_provider)
        is EditorOrigin.AddNew -> stringResource(Res.string.custom_lyrics_add)
        is EditorOrigin.EditCustom -> stringResource(Res.string.custom_lyrics)
        is EditorOrigin.EditProvider -> stringResource(Res.string.custom_lyrics_edit_provider, origin.source.label)
    }

    PlayerDrawer(
        hazeState = hazeState,
        title = drawerTitle,
        onDismiss = onDismiss,
        maxHeight = if (showingEditor) 640.dp else 560.dp,
        onBack = if (showingEditor) {
            { editorOrigin = null }
        } else {
            null
        },
        modifier = modifier,
    ) {
        AnimatedContent(
            targetState = showingEditor,
            transitionSpec = {
                if (targetState) {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 3 } + fadeIn(tween(180)))
                        .togetherWith(slideOutHorizontally(tween(180)) { -it / 4 } + fadeOut(tween(120)))
                } else {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 3 } + fadeIn(tween(180)))
                        .togetherWith(slideOutHorizontally(tween(180)) { it / 4 } + fadeOut(tween(120)))
                }.using(SizeTransform(clip = false))
            },
            label = "lyricsProviderSlide",
        ) { editorOpen ->
            if (!editorOpen) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (onSaveCustomLyrics != null && trackId.isNotBlank()) {
                        if (hasCustomLyrics) {
                            CustomLyricsSavedRow(
                                current = usingCustomLyrics,
                                onSelect = {
                                    onSelectCustomLyrics?.invoke()
                                    onDismiss()
                                },
                                onEdit = if (usingCustomLyrics) {
                                    {
                                        draft = customLyricsRaw.orEmpty()
                                        showHelp = false
                                        editorOrigin = EditorOrigin.EditCustom(trackId)
                                    }
                                } else {
                                    null
                                },
                                onDelete = onDeleteCustomLyrics?.let { delete -> { delete(trackId) } },
                            )
                        } else {
                            AddCustomLyricsRow(
                                onClick = {
                                    draft = ""
                                    showHelp = false
                                    editorOrigin = EditorOrigin.AddNew(trackId)
                                },
                            )
                        }
                    }
                    sources.forEach { source ->
                        val providerState = states[source] ?: LyricsProviderState.NOT_FETCHED
                        val isCurrent = !usingCustomLyrics && source == currentSource
                        val editableText = if (
                            isCurrent &&
                            trackId.isNotBlank() &&
                            onSaveCustomLyrics != null &&
                            providerLyricsText != null
                        ) {
                            providerLyricsText(source)
                        } else {
                            null
                        }
                        LyricsProviderRow(
                            source = source,
                            state = providerState,
                            current = isCurrent,
                            onEdit = editableText?.let { initial ->
                                {
                                    draft = initial
                                    showHelp = false
                                    editorOrigin = EditorOrigin.EditProvider(trackId, source, initial)
                                }
                            },
                            onClick = {
                                val wasFound = providerState == LyricsProviderState.FOUND
                                requestedSource = source
                                onSelect(source)
                                if (wasFound) onDismiss()
                            },
                        )
                    }
                }
            } else {
                val origin = editorOrigin
                val editingSavedCustom = origin is EditorOrigin.EditCustom
                CustomLyricsEditorSlide(
                    draft = draft,
                    onDraftChange = { draft = it },
                    hasExisting = editingSavedCustom,
                    showHelp = showHelp,
                    onToggleHelp = { showHelp = !showHelp },
                    onImportFile = pickLyricsFile,
                    onSave = {
                        when (origin) {
                            is EditorOrigin.EditProvider -> {
                                if (!CustomLyrics.hasMeaningfulEdit(origin.initialText, draft)) {
                                    if (origin.trackId == trackId && (usingCustomLyrics || currentSource != origin.source)) {
                                        onSelect(origin.source)
                                    }
                                    onDismiss()
                                } else if (onSaveCustomLyrics?.invoke(origin.trackId, draft) == true) {
                                    onDismiss()
                                }
                            }
                            is EditorOrigin.EditCustom -> {
                                val savedRaw = customLyricsRaw.takeIf { origin.trackId == trackId }
                                if (savedRaw != null && !CustomLyrics.hasMeaningfulEdit(savedRaw, draft)) {
                                    if (!usingCustomLyrics) onSelectCustomLyrics?.invoke()
                                    onDismiss()
                                } else if (onSaveCustomLyrics?.invoke(origin.trackId, draft) == true) {
                                    onDismiss()
                                }
                            }
                            is EditorOrigin.AddNew -> {
                                if (onSaveCustomLyrics?.invoke(origin.trackId, draft) == true) {
                                    onDismiss()
                                }
                            }
                            null -> Unit
                        }
                    },
                    onDelete = if (editingSavedCustom && onDeleteCustomLyrics != null) {
                        {
                            onDeleteCustomLyrics(origin.trackId)
                            editorOrigin = null
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun AddCustomLyricsRow(onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = 0.05f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptics.play(Haptic.Select)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(21.dp),
            )
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.custom_lyrics_add),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Color.White.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(Res.string.custom_lyrics_add_subtitle),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun CustomLyricsSavedRow(
    current: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    val haptics = rememberHaptics()
    val status = if (current) {
        stringResource(Res.string.lyrics_provider_current)
    } else {
        stringResource(Res.string.custom_lyrics_saved_subtitle)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = if (current) 0.10f else 0.05f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !current,
            ) {
                haptics.play(Haptic.Select)
                onSelect()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (current) 0.16f else 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (current) 1f else 0.75f),
                modifier = Modifier.size(21.dp),
            )
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.custom_lyrics),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = Color.White.copy(alpha = if (current) 1f else 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = if (current) 0.7f else 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onEdit != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        haptics.play(Haptic.Tap)
                        onEdit()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = stringResource(Res.string.custom_lyrics_edit),
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        if (onDelete != null) {
            Spacer(Modifier.width(if (onEdit != null) 6.dp else 8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        haptics.play(Haptic.Tap)
                        onDelete()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(Res.string.custom_lyrics_remove),
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CustomLyricsEditorSlide(
    draft: String,
    onDraftChange: (String) -> Unit,
    hasExisting: Boolean,
    showHelp: Boolean,
    onToggleHelp: () -> Unit,
    onImportFile: (() -> Unit)?,
    onSave: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val haptics = rememberHaptics()
    val parsed = remember(draft) { CustomLyrics.parseWithFormat(draft) }
    val canSave = parsed != null
    var focused by remember { mutableStateOf(false) }
    val editorScroll = rememberScrollState()
    val helpChevronRotation by animateFloatAsState(
        targetValue = if (showHelp) 180f else 0f,
        animationSpec = tween(180),
        label = "customLyricsHelpChevron",
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ROW_SHAPE)
                .background(Color.White.copy(alpha = 0.07f))
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = if (focused) 0.24f else 0.10f),
                    shape = ROW_SHAPE,
                )
                .heightIn(min = 156.dp, max = 216.dp)
                .verticalScroll(editorScroll)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (draft.isEmpty()) {
                Text(
                    text = stringResource(Res.string.custom_lyrics_placeholder),
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                    color = Color.White.copy(alpha = 0.38f),
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = Color.White.copy(alpha = 0.92f),
                    lineHeight = 20.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 132.dp)
                    .onFocusChanged { focused = it.isFocused },
            )
        }

        if (parsed != null) {
            val formatLabel = when (parsed.format) {
                CustomLyricsFormat.WORD_SYNCED ->
                    stringResource(Res.string.custom_lyrics_format_word_synced, parsed.lineCount)
                CustomLyricsFormat.LINE_SYNCED ->
                    stringResource(Res.string.custom_lyrics_format_line_synced, parsed.lineCount)
                CustomLyricsFormat.PLAIN ->
                    stringResource(Res.string.custom_lyrics_format_plain, parsed.lineCount)
            }
            Text(
                text = formatLabel,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.62f),
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onImportFile != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            haptics.play(Haptic.Tap)
                            onImportFile()
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = stringResource(Res.string.custom_lyrics_import_file),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.92f),
                    )
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = if (showHelp) 0.12f else 0.06f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        haptics.play(Haptic.Tap)
                        onToggleHelp()
                    }
                    .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(Res.string.custom_lyrics_learn_more),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.8f),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(helpChevronRotation),
                )
            }
        }

        AnimatedVisibility(
            visible = showHelp,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormatHelpItem(
                    title = stringResource(Res.string.custom_lyrics_help_plain_title),
                    example = stringResource(Res.string.custom_lyrics_help_plain_example),
                )
                FormatHelpItem(
                    title = stringResource(Res.string.custom_lyrics_help_lrc_title),
                    example = stringResource(Res.string.custom_lyrics_help_lrc_example),
                )
                FormatHelpItem(
                    title = stringResource(Res.string.custom_lyrics_help_enhanced_title),
                    example = stringResource(Res.string.custom_lyrics_help_enhanced_example),
                )
            }
        }

        Spacer(Modifier.height(2.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasExisting && onDelete != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            haptics.play(Haptic.Tap)
                            onDelete()
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = RemoveTint,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(Res.string.custom_lyrics_remove),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = RemoveTint,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = if (canSave) 1f else 0.35f),
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = canSave,
                    ) {
                        haptics.play(Haptic.ToggleOn)
                        onSave()
                    }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(Res.string.custom_lyrics_save),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = if (canSave) 1f else 0.55f),
                )
            }
        }
    }
}

@Composable
private fun FormatHelpItem(
    title: String,
    example: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White.copy(alpha = 0.85f),
        )
        Text(
            text = example,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
            ),
            color = Color.White.copy(alpha = 0.58f),
        )
    }
}

private val RemoveTint = Color(0xFFE35B67)

@Composable
private fun LyricsProviderRow(
    source: LyricsSource,
    state: LyricsProviderState,
    current: Boolean,
    onEdit: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val haptics = rememberHaptics()
    // A running automatic request can still be selected: it is marked as the
    // requested source and applied when that same in-flight call completes.
    val enabled = !current && state != LyricsProviderState.NOT_FOUND
    val status = when {
        current -> stringResource(Res.string.lyrics_provider_current)
        state == LyricsProviderState.FOUND -> stringResource(Res.string.lyrics_provider_found)
        state == LyricsProviderState.NOT_FOUND -> stringResource(Res.string.lyrics_provider_not_found)
        state == LyricsProviderState.FETCHING -> stringResource(Res.string.lyrics_provider_fetching)
        else -> stringResource(Res.string.lyrics_provider_not_fetched)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(Color.White.copy(alpha = if (current) 0.10f else 0.05f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
            ) {
                haptics.play(Haptic.Select)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (current) 0.16f else 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                state == LyricsProviderState.FETCHING -> CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.8f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp),
                )
                current || state == LyricsProviderState.FOUND -> Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = if (current) 1f else 0.75f),
                    modifier = Modifier.size(21.dp),
                )
                state == LyricsProviderState.NOT_FOUND -> Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
                else -> Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = source.label,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = Color.White.copy(alpha = if (current) 1f else 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = if (current) 0.7f else 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onEdit != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        haptics.play(Haptic.Tap)
                        onEdit()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = stringResource(Res.string.custom_lyrics_edit_provider, source.label),
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}
