package com.music.bitchord.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import com.music.bitchord.ui.icons.SfIcons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.LocalUploadRecovery
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.ktor.client.plugins.ResponseException
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where a track goes: one of the account's playlists, or a new one.
 *
 * Two panels in one sheet rather than a sheet that opens a dialog. Creating a
 * playlist here is nearly always in service of adding the track that opened
 * this — so the form comes back to the same place, and the create request
 * carries the track with it instead of leaving a new empty playlist behind
 * for the user to add to a second time. The sheet is full height from the
 * start, so swapping panels never moves the window.
 *
 * [song] is null when the flow started from the Library tab rather than from a
 * track, which is the one case where the header has no track to draw and
 * "New playlist" is the whole point of the sheet.
 * [headerTitle] overrides the track title when the same preview represents an
 * album; the song's artwork and artist remain the preview data.
 *
 * Playlists are ticked rather than picked: one track often belongs in more
 * than one list, and a sheet that closed on the first tap meant opening it
 * again for each. [onAdd] gets every ticked playlist at once.
 *
 * [offline] is the same sheet over the device's own playlists, for a track
 * that is a file on it: nothing is saved to the account, so the new-playlist
 * form says where it goes instead and has no visibility to pick.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
    playlists: List<UserPlaylist>,
    loading: Boolean,
    onAdd: (List<UserPlaylist>) -> Unit,
    onCreate: (String, PlaylistPrivacy) -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    startCreating: Boolean = false,
    offline: Boolean = false,
    headerTitle: String? = null,
    songs: List<Song> = emptyList(),
    uploadListenerKey: String? = null,
    onPickUploadedSong: ((Song) -> Unit)? = null,
) {
    var creating by remember { mutableStateOf(startCreating) }
    // By id rather than by value: the list is re-fetched under an open sheet,
    // and a refreshed row must stay ticked.
    var selected by remember { mutableStateOf(emptySet<String>()) }
    // Find a playlist: narrows the list as it's typed. Ticks on playlists it
    // hides are kept, so a search can't quietly drop one already chosen.
    var query by remember { mutableStateOf("") }
    // A keyed list holds on to the row it was showing, so narrowing or clearing
    // the search left the list wherever that row now sits — mid-way down the
    // full list after a clear. Each new query starts the list from its top.
    val listState = rememberLazyListState()
    LaunchedEffect(query) { listState.scrollToItem(0) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Once only: the sheet is still up, and tappable, while it slides away, and
    // a second tap on the tick would file the track a second time.
    var closing by remember { mutableStateOf(false) }
    val closeAfter: (() -> Unit) -> Unit = { action ->
        if (!closing) {
            closing = true
            action()
            scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // It reaches the top of the screen, where corners would only cut two
        // notches out of the status bar's background.
        shape = RectangleShape,
        containerColor = MaterialTheme.colorScheme.background,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        // Back is this sheet's to carry out, below: left to M3 it closes the whole
        // sheet from either panel, and takes the ticks with it.
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            when {
                onPickUploadedSong != null -> closeAfter {}
                creating && !startCreating -> creating = false
                else -> closeAfter {}
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            if (song != null && onPickUploadedSong != null) {
                key(uploadListenerKey, song.localUri, song.videoId) {
                    UploadLocalSongPanel(song, uploadListenerKey, onBack = { closeAfter {} }, onPick = onPickUploadedSong)
                }
            } else if (creating) {
                NewPlaylistForm(
                    // Nowhere to go back to when the sheet opened straight onto
                    // the form, so that bar closes it instead.
                    onBack = if (startCreating) null else ({ creating = false }),
                    onClose = { closeAfter {} },
                    onCreate = { name, privacy -> closeAfter { onCreate(name, privacy) } },
                    offline = offline,
                )
            } else {
                SheetTopBar(
                    leadingIcon = SfIcons.Close,
                    leadingDescription = stringResource(R.string.close),
                    onLeading = { closeAfter {} },
                    confirmDescription = if (selected.isEmpty()) {
                        stringResource(R.string.add_to_playlist)
                    } else {
                        pluralStringResource(R.plurals.add_to_playlists_count, selected.size, selected.size)
                    },
                    confirmEnabled = selected.isNotEmpty(),
                    onConfirm = { closeAfter { onAdd(playlists.filter { it.playlistId in selected }) } },
                )
                if (songs.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.queue_selected_count, songs.size),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                } else if (song != null) {
                    SheetTrackHeader(song, title = headerTitle)
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                }
                SheetHeading(
                    stringResource(if (song != null || songs.isNotEmpty()) R.string.add_to_playlist else R.string.your_playlists)
                        .uppercase(Locale.getDefault()),
                )

                ActionRow(
                    icon = BitChordIcons.Plus,
                    label = stringResource(R.string.new_playlist),
                    onClick = { creating = true },
                )

                when {
                    // Only while there is nothing to show: re-fetching under a
                    // list that is already up would replace it with a spinner
                    // for no gain.
                    loading && playlists.isEmpty() -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    }

                    playlists.isEmpty() -> Text(
                        text = stringResource(R.string.no_playlists_yet),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp),
                    )

                    else -> {
                        PlaylistSearchField(query = query, onQueryChange = { query = it })
                        val shown = remember(playlists, query) { filterPlaylists(playlists, query) { it.title } }
                        if (shown.isEmpty()) {
                            Text(
                                text = stringResource(R.string.no_playlists_match, query.trim()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp),
                            )
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.weight(1f),
                            contentPadding = WindowInsets.navigationBars.asPaddingValues(),
                        ) {
                            items(shown, key = { it.playlistId }) { playlist ->
                                val ticked = playlist.playlistId in selected
                                PlaylistRow(
                                    playlist = playlist,
                                    selected = ticked,
                                    onClick = {
                                        selected = if (ticked) selected - playlist.playlistId else selected + playlist.playlistId
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadLocalSongPanel(
    localSong: Song,
    listenerKey: String?,
    onBack: () -> Unit,
    onPick: (Song) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uploadSession = remember { Innertube.privateUploadSession() }
    val recovery = remember(listenerKey, localSong.localUri) {
        val uri = localSong.localUri
        if (listenerKey != null && uri != null) LocalUploadRecovery(context, listenerKey, uri) else null
    }
    var found by remember { mutableStateOf<List<Song>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var uploaded by remember { mutableStateOf(false) }
    var transferAttempted by remember { mutableStateOf(false) }
    var checkedAttemptId by remember { mutableStateOf<String?>(null) }
    var uploadConflict by remember { mutableStateOf(false) }
    var checkingExisting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun pick(song: Song) {
        if (uploadSession?.isCurrent() == true) {
            onPick(song)
        } else {
            found = emptyList()
            failure = context.getString(R.string.upload_song_sign_in)
        }
    }

    fun refresh(includeExisting: Boolean = false, resend: Boolean = false) {
        if (busy) return
        val resendAttemptId = checkedAttemptId.takeIf { resend }
        checkedAttemptId = null
        busy = true
        failure = null
        found = emptyList()
        scope.launch {
            var checkingLibrary = true
            try {
                if (recovery == null || uploadSession == null || !uploadSession.isCurrent()) {
                    throw Innertube.NotSignedInException()
                }
                var previous = withContext(Dispatchers.IO) { recovery.read() }
                transferAttempted = previous != null
                uploaded = previous?.status == LocalUploadRecovery.Status.SENT
                uploadConflict = previous?.status == LocalUploadRecovery.Status.CONFLICT
                val send = !includeExisting && (previous == null || previous.id == resendAttemptId)
                checkingExisting = !send
                if (send) {
                    val knownIds = Innertube.recentPrivateUploads().mapTo(HashSet()) { it.videoId }
                    if (!uploadSession.isCurrent()) throw Innertube.NotSignedInException()
                    checkingLibrary = false
                    try {
                        uploadLocalAudio(context, localSong, uploadSession, recovery, previous, knownIds)
                    } catch (error: ResponseException) {
                        if (error.response.status.value != 409) throw error
                        // A conflict alone cannot prove which upload belongs to this file.
                        checkingExisting = true
                    } finally {
                        previous = withContext(Dispatchers.IO) { recovery.read() }
                        transferAttempted = previous != null
                        uploaded = previous?.status == LocalUploadRecovery.Status.SENT
                        uploadConflict = previous?.status == LocalUploadRecovery.Status.CONFLICT
                    }
                    checkingLibrary = true
                }
                var candidates = emptyList<Song>()
                for (attempt in 0..5) {
                    if (attempt > 0) delay(2000)
                    if (!uploadSession.isCurrent()) throw Innertube.NotSignedInException()
                    val recent = Innertube.recentPrivateUploads()
                    if (!uploadSession.isCurrent()) throw Innertube.NotSignedInException()
                    if (includeExisting) {
                        candidates = recent.sortedByDescending { it.matchesLocalMetadata(localSong) }
                        break
                    }
                    val newUploads = recent.filter { it.videoId !in previous?.previousIds.orEmpty() }
                    candidates = (if (uploadConflict) recent else newUploads)
                        .filter { it.matchesLocalMetadata(localSong) }
                    if (candidates.isNotEmpty()) break
                }
                found = candidates
                checkedAttemptId = previous?.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = when {
                    error is LocalAudioUploadException -> context.getString(error.messageRes)
                    error is Innertube.NotSignedInException -> context.getString(R.string.upload_song_sign_in)
                    error is ResponseException -> context.getString(
                        if (checkingLibrary) R.string.upload_song_library_http else R.string.upload_song_transfer_http,
                        error.response.status.value,
                    )
                    else -> context.getString(
                        if (checkingLibrary) R.string.upload_song_library_failed else R.string.upload_song_failed,
                    )
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(recovery, localSong.videoId) { refresh() }

    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(SfIcons.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Text(stringResource(R.string.upload_song_to_youtube_music), style = MaterialTheme.typography.titleMedium)
    }
    SheetTrackHeader(localSong, subtitle = localSong.uploadSubtitle())
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
    when {
        busy -> {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                Text(
                    text = stringResource(if (uploaded || checkingExisting) R.string.upload_song_waiting else R.string.upload_song_sending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        found.isNotEmpty() -> {
            SheetHeading(stringResource(R.string.choose_uploaded_song))
            LazyColumn(contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
                items(found, key = { it.videoId }) { song ->
                    SheetTrackHeader(song, modifier = Modifier.clickable { pick(song) }, subtitle = song.uploadSubtitle())
                }
                item {
                    ActionRow(
                        icon = Icons.Rounded.Search,
                        label = stringResource(R.string.show_recent_uploads),
                        onClick = { refresh(includeExisting = true) },
                    )
                }
            }
        }
        else -> {
            val message = failure ?: when {
                uploadConflict -> stringResource(R.string.upload_song_conflict)
                uploaded -> stringResource(R.string.upload_song_processing)
                transferAttempted -> stringResource(R.string.upload_song_status_unknown)
                else -> null
            }
            if (message != null) {
                Text(
                    message,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
                )
            }
            ActionRow(
                icon = SfIcons.AddToPlaylist,
                label = stringResource(
                    if (transferAttempted) R.string.upload_song_check_again
                    else if (failure != null) R.string.try_again else R.string.upload_song_to_youtube_music,
                ),
                onClick = { refresh() },
            )
            if (transferAttempted) {
                ActionRow(
                    icon = Icons.Rounded.Search,
                    label = stringResource(R.string.show_recent_uploads),
                    onClick = { refresh(includeExisting = true) },
                )
            }
            if (transferAttempted && checkedAttemptId != null) {
                ActionRow(
                    icon = SfIcons.AddToPlaylist,
                    label = stringResource(R.string.upload_song_resend),
                    onClick = { refresh(resend = true) },
                )
            }
        }
    }
}

private fun Song.uploadSubtitle(): String =
    listOfNotNull(artist, albumName, durationText).filter { it.isNotBlank() }.joinToString(" · ")

internal fun Song.matchesLocalMetadata(localSong: Song): Boolean =
    title.trim().equals(localSong.title.trim(), ignoreCase = true) &&
        artist.isNotBlank() && artist.trim().equals(localSong.artist.trim(), ignoreCase = true) &&
        (albumName.isNullOrBlank() || localSong.albumName.isNullOrBlank() ||
            albumName?.trim().equals(localSong.albumName?.trim(), ignoreCase = true)) &&
        (durationText == null || localSong.durationText == null || durationText == localSong.durationText)

private class LocalAudioUploadException(val messageRes: Int) : Exception()

private suspend fun uploadLocalAudio(
    context: Context,
    song: Song,
    uploadSession: Innertube.PrivateUploadSession,
    recovery: LocalUploadRecovery,
    previous: LocalUploadRecovery.Attempt?,
    previousIds: Set<String>,
) = withContext(Dispatchers.IO) {
    val uri = Uri.parse(requireNotNull(song.localUri))
    if (uri.scheme != "content" && uri.scheme != "file") {
        throw LocalAudioUploadException(R.string.upload_song_file_unreadable)
    }
    val resolver = context.contentResolver
    val filename = if (uri.scheme == "file") uri.lastPathSegment else {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }
    if (filename.isNullOrBlank()) throw LocalAudioUploadException(R.string.upload_song_file_unreadable)
    val extension = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension !in setOf("mp3", "m4a", "wma", "flac", "ogg")) {
        throw LocalAudioUploadException(R.string.upload_song_format_unsupported)
    }
    val temp = File.createTempFile("youtube-music-", ".audio", context.cacheDir)
    try {
        val original = try {
            resolver.openInputStream(uri)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: throw LocalAudioUploadException(R.string.upload_song_file_unreadable)
        original.use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var size = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size >= 314_572_800L) throw LocalAudioUploadException(R.string.upload_song_size_limit)
                    output.write(buffer, 0, read)
                }
            }
        }
        if (temp.length() == 0L) throw LocalAudioUploadException(R.string.upload_song_file_unreadable)
        if (!uploadSession.isCurrent()) throw Innertube.NotSignedInException()
        val attempt = recovery.start(previous, previousIds)
        try {
            Innertube.uploadPrivateTrack(temp, filename.substringBeforeLast('.') + "." + extension, uploadSession)
            recovery.finish(attempt, LocalUploadRecovery.Status.SENT)
        } catch (error: ResponseException) {
            if (error.response.status.value == 409) recovery.finish(attempt, LocalUploadRecovery.Status.CONFLICT)
            throw error
        }
    } finally {
        temp.delete()
    }
}

/** Find a playlist: the search box over the picker's list. */
@Composable
private fun PlaylistSearchField(query: String, onQueryChange: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.find_a_playlist),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(24.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Way out on the left, tick on the right, and whatever the panel wants to say
 * in between: the sheet's two panels share these, so the tick stays put when
 * one swaps for the other.
 */
@Composable
private fun SheetTopBar(
    leadingIcon: ImageVector,
    leadingDescription: String,
    onLeading: () -> Unit,
    confirmDescription: String,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    title: @Composable RowScope.() -> Unit = { Spacer(Modifier.weight(1f)) },
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onLeading) {
            Icon(
                leadingIcon,
                contentDescription = leadingDescription,
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        title()
        IconButton(onClick = onConfirm, enabled = confirmEnabled) {
            Icon(
                SfIcons.Check,
                contentDescription = confirmDescription,
                tint = if (confirmEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
            )
        }
    }
}

@Composable
private fun PlaylistRow(playlist: UserPlaylist, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = playlist.thumbnailUrl.artworkAt(ROW_ART_PX),
            contentDescription = null,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(7.dp))
                .thumbnailBorder(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = playlist.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (playlist.subtitle.isNotBlank()) {
                Text(
                    text = playlist.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Name and visibility, and nothing else. YouTube also takes a description,
 * which nobody fills in from a phone at the moment of saving a song.
 */
@Composable
private fun NewPlaylistForm(
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    onCreate: (String, PlaylistPrivacy) -> Unit,
    offline: Boolean,
) {
    var name by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    // The form exists to be typed into; opening it with the keyboard already
    // up saves the tap that would otherwise always follow.
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val submit: () -> Unit = {
        if (name.isNotBlank()) {
            focusManager.clearFocus()
            onCreate(name, privacy)
        }
    }

    Column(Modifier.fillMaxWidth()) {
        SheetTopBar(
            leadingIcon = if (onBack != null) SfIcons.ArrowBack else SfIcons.Close,
            leadingDescription = stringResource(if (onBack != null) R.string.back else R.string.close),
            onLeading = {
                focusManager.clearFocus()
                (onBack ?: onClose)()
            },
            confirmDescription = stringResource(R.string.create_playlist),
            confirmEnabled = name.isNotBlank(),
            onConfirm = submit,
            title = {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.new_playlist),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(
                            if (offline) R.string.saved_on_this_device else R.string.saved_to_youtube_music_account,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 16.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (name.isEmpty()) {
                    Text(
                        text = stringResource(R.string.playlist_name),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onBackground,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (name.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { name = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.clear_name),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // A playlist on the device is seen by whoever holds the device.
        if (!offline) {
            SheetHeading(stringResource(R.string.who_can_see_it).uppercase(Locale.getDefault()))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlaylistPrivacy.entries.forEach { option ->
                    PrivacyPill(
                        icon = option.icon,
                        label = option.label,
                        selected = option == privacy,
                        onClick = { privacy = option },
                    )
                }
            }
        }

    }
}

/**
 * Renaming one of the account's playlists: what [BrowseActionsMenu]'s Rename
 * hands on to, raised by the host as a sheet of its own — a text field and its
 * keyboard have no place on a floating menu. Same reason the create form lives
 * inside [PlaylistPickerSheet].
 */
@Composable
internal fun RenamePlaylistForm(
    playlist: UserPlaylist,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by remember { mutableStateOf(playlist.title) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val submit: () -> Unit = {
        if (name.isNotBlank()) {
            focusManager.clearFocus()
            onRename(name)
        }
    }

    // The form opens with the keyboard already up, which on a bottom sheet
    // would otherwise sit over the button the form exists to reach.
    Column(
        modifier
            .fillMaxWidth()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 22.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    SfIcons.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                text = stringResource(R.string.rename_playlist),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 16.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onBackground,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )
        }
        Button(
            onClick = submit,
            enabled = name.isNotBlank() && name != playlist.title,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp),
        ) {
            Text(stringResource(R.string.save_name))
        }
        Spacer(Modifier.height(28.dp))
    }
}

/**
 * The glyph that says what a visibility actually means — a padlock, a shared
 * link, a globe. Three words that all sound like degrees of the same thing
 * read much faster as three different shapes.
 */
private val PlaylistPrivacy.icon: ImageVector
    get() = when (this) {
        PlaylistPrivacy.PRIVATE -> Icons.Rounded.Lock
        PlaylistPrivacy.UNLISTED -> Icons.Rounded.Link
        PlaylistPrivacy.PUBLIC -> Icons.Rounded.Public
    }

/** The search filters' pill, carrying an icon ahead of its label. */
@Composable
private fun PrivacyPill(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val content = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            )
            .clickable(onClick = onClick)
            .padding(start = 11.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = content,
        )
    }
}
