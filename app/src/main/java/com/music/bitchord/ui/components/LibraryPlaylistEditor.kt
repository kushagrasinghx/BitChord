package com.music.bitchord.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LibraryPlaylistOrder
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.screens.LibraryPlaylistLayout
import com.music.bitchord.ui.screens.LibraryPlaylistReorderSession
import com.music.bitchord.ui.screens.LibraryPlaylistSurface

internal class LibraryPlaylistEditor(
    val layout: LibraryPlaylistLayout,
    val order: LibraryPlaylistOrder,
    val session: LibraryPlaylistReorderSession?,
    val hasDraft: Boolean,
    val previewPositioning: LibraryPlaylistReorderSession?,
    val canStart: (LibraryPlaylistSurface, String) -> Boolean,
    val begin: (LibraryPlaylistSurface, String, Boolean) -> Unit,
    val onPreviewMenuExited: () -> Unit,
    val onPreviewPositioned: (LibraryPlaylistReorderSession, Boolean) -> Unit,
    val save: () -> Unit,
    val cancel: () -> Unit,
)

private enum class ReorderEntry { MENU_EXIT, POSITION_PREVIEW, ACTIVE }

private data class PlaylistDraft(val session: LibraryPlaylistReorderSession, val entry: ReorderEntry)

/** The draft belongs to an exact screen visit and listener, not to the saved collection. */
@Composable
internal fun rememberLibraryPlaylistEditor(
    viewModel: MainViewModel,
    state: UiState<LibraryPage>,
    signedIn: Boolean,
    sort: LibrarySort,
    surface: LibraryPlaylistSurface?,
    routeId: Long?,
    accountId: String?,
    profileId: String?,
): LibraryPlaylistEditor {
    val hidden by AppUi.host.hiddenLibraryPlaylistEntries.collectAsStateWithLifecycle()
    val order by AppSettings.libraryPlaylistOrder.collectAsStateWithLifecycle()
    val pinned by AppSettings.pinnedPlaylists.collectAsStateWithLifecycle()
    val shelf = playlistShelf(state, signedIn)
    val layout = remember(shelf, hidden, sort, order, pinned) {
        LibraryPlaylistLayout(shelf, hidden, sort, order, pinnedPlaylists = pinned)
    }
    var draft by remember(surface, routeId, accountId, profileId) {
        mutableStateOf<PlaylistDraft?>(null)
    }
    val ready = signedIn && state is UiState.Success && surface != null
    val current = draft
    val valid = current?.takeIf { ready && it.session.matches(layout) }
    LaunchedEffect(current, valid) {
        if (current != null && valid == null && draft === current) draft = null
    }
    val canStart: (LibraryPlaylistSurface, String) -> Boolean = { origin, key ->
        ready && surface == origin && draft == null && layout.canStart(origin, key)
    }
    return LibraryPlaylistEditor(
        layout = layout,
        order = order,
        session = valid?.takeIf { it.entry == ReorderEntry.ACTIVE }?.session,
        hasDraft = valid != null,
        previewPositioning = valid?.takeIf { it.entry == ReorderEntry.POSITION_PREVIEW }?.session,
        canStart = canStart,
        begin = { origin, key, waitForHeldMenu ->
            if (canStart(origin, key)) {
                val entry = when {
                    origin == LibraryPlaylistSurface.GRID -> ReorderEntry.ACTIVE
                    waitForHeldMenu -> ReorderEntry.MENU_EXIT
                    else -> ReorderEntry.POSITION_PREVIEW
                }
                draft = PlaylistDraft(LibraryPlaylistReorderSession(layout, origin), entry)
            }
        },
        onPreviewMenuExited = {
            val waiting = draft
            if (waiting?.entry == ReorderEntry.MENU_EXIT) {
                draft = waiting.copy(entry = ReorderEntry.POSITION_PREVIEW)
            }
        },
        onPreviewPositioned = { request, found ->
            val positioning = draft
            if (positioning?.entry == ReorderEntry.POSITION_PREVIEW && positioning.session === request) {
                draft = if (found) positioning.copy(entry = ReorderEntry.ACTIVE) else null
            }
        },
        save = {
            val pending = draft?.takeIf { it.entry == ReorderEntry.ACTIVE }?.session
            val latest = viewModel.library.value
            // A feed or an account/navigation update can precede the next composition.
            if (pending != null && latest is UiState.Success && viewModel.signedIn.value &&
                viewModel.activeAccountId.value == accountId && viewModel.activeProfileId.value == profileId &&
                viewModel.navigator.visibleEntry()?.id == routeId &&
                (routeId != null || viewModel.detailStack.value.isEmpty())
            ) {
                val current = LibraryPlaylistLayout(
                    shelf = playlistShelf(latest, signedIn = true),
                    hidden = AppSettings.hiddenLibraryPlaylistEntries.value,
                    sort = AppSettings.librarySort.value,
                    saved = AppSettings.libraryPlaylistOrder.value,
                    pinnedPlaylists = AppSettings.pinnedPlaylists.value,
                )
                pending.result(current)?.let(AppSettings::saveLibraryPlaylistOrder)
            }
            draft = null
        },
        cancel = { draft = null },
    )
}

private fun playlistShelf(state: UiState<LibraryPage>, signedIn: Boolean): HomeShelf {
    val label = YtMusicRepository.PLAYLISTS_SHELF
    return (state as? UiState.Success)?.data?.shelves?.firstOrNull { signedIn && it.title == label }
        ?: HomeShelf(label, emptyList())
}

@Composable
internal fun LibraryPlaylistEditControls(editor: LibraryPlaylistEditor, compact: Boolean = false) {
    val session = editor.session ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        PlaylistEditControl(stringResource(R.string.cancel), compact, enabled = true, onClick = editor.cancel)
        PlaylistEditControl(stringResource(R.string.save), compact, enabled = session.canSave, onClick = editor.save)
    }
}

@Composable
private fun PlaylistEditControl(label: String, compact: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = if (compact) 0.dp else 44.dp)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
