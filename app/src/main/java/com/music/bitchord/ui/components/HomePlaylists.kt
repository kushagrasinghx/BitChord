package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.HomePlaylistPrefs
import com.music.bitchord.data.settings.HomePlaylists
import com.music.bitchord.ui.screens.pinnedFirst

internal fun libraryPlaylistShelf(signedIn: Boolean, state: UiState<LibraryPage>): HomeShelf {
    val title = YtMusicRepository.PLAYLISTS_SHELF
    val shelves = if (signedIn && state is UiState.Success) state.data.shelves else emptyList()
    return shelves.firstOrNull { it.title == title } ?: HomeShelf(title, emptyList())
}

internal fun HomePlaylistPrefs.resolve(shelf: HomeShelf, pins: List<String>): HomePlaylists =
    arrange(if (order.isEmpty()) shelf.pinnedFirst(pins) else shelf)

@Composable
internal fun rememberHomePlaylists(signedIn: Boolean, library: UiState<LibraryPage>): HomePlaylists {
    val prefs by AppSettings.homePlaylists.collectAsStateWithLifecycle()
    val shelf = remember(signedIn, library) { libraryPlaylistShelf(signedIn, library) }
    val pins = if (prefs.order.isEmpty() && shelf.items.isNotEmpty()) {
        AppSettings.pinnedPlaylists.collectAsStateWithLifecycle().value
    } else emptyList()
    val result = remember(shelf, prefs, pins) { prefs.resolve(shelf, pins) }
    // Persist only newly appended IDs. Ordinary displays and refreshes need no job.
    if (result.prefs != prefs) {
        LaunchedEffect(result.prefs) {
            if (AppSettings.homePlaylists.value == prefs) AppSettings.setHomePlaylists(result.prefs)
        }
    }
    return result
}

@Composable
internal fun homePlaylistShelf(signedIn: Boolean, library: UiState<LibraryPage>): HomeShelf? {
    if (signedIn && library is UiState.Loading) return null
    val title = stringResource(R.string.my_playlists)
    if (!signedIn || library !is UiState.Success) {
        val empty = stringResource(R.string.auto_empty_playlists_title)
        return remember(title, empty) { HomeShelf(title, emptyList(), empty) }
    }
    val playlists = rememberHomePlaylists(signedIn, library)
    val subtitle = when {
        playlists.items.isEmpty() -> stringResource(R.string.auto_empty_playlists_title)
        playlists.visible.isEmpty() -> stringResource(R.string.home_playlists_empty)
        else -> ""
    }
    return remember(title, playlists, subtitle) { HomeShelf(title, playlists.visible, subtitle) }
}
