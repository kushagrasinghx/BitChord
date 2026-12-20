package com.music.wavr.desktop.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUiHost
import com.music.wavr.desktop.services.DownloadEntry
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.storage.LibrarySortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What the shared pages read through AppUi.host. The phone installs its own in Application; the desktop
 * never did, so the first shared row (Now Playing's queue) threw "AppUi.install was not called".
 * REAL: downloadedIds (desktop DownloadManager index) and librarySort (desktop library sort setting).
 * STUB: swipeToPlayNext (false) and pinnedPlaylists (empty), the desktop has no such settings.
 * Until bind() runs (WavrAppState init) everything answers with the defaults.
 */
object DesktopAppUiHost : AppUiHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val downloaded = MutableStateFlow<Set<String>>(emptySet())
    private val sort = MutableStateFlow(LibrarySort.DEFAULT)

    override val swipeToPlayNext: StateFlow<Boolean> = MutableStateFlow(false)
    override val pinnedPlaylists: StateFlow<List<String>> = MutableStateFlow(emptyList())
    override val librarySort: StateFlow<LibrarySort> = sort

    fun bind(entries: StateFlow<List<DownloadEntry>>, ui: StateFlow<WavrUiState>) {
        scope.launch0 { entries.collect { list -> downloaded.value = list.map { it.videoId }.toSet() } }
        scope.launch0 {
            ui.map { it.settings.librarySortOrder }.collect {
                // Desktop has RECENT / TITLE / ARTIST; the shared enum has DEFAULT / TITLE_ASC / TITLE_DESC.
                sort.value = if (it == LibrarySortOrder.TITLE) LibrarySort.TITLE_ASC else LibrarySort.DEFAULT
            }
        }
    }

    private fun CoroutineScope.launch0(block: suspend () -> Unit) { this.launch { block() } }

    @Composable
    override fun downloadedIds(): Set<String> {
        val ids by downloaded.collectAsState()
        return ids
    }
}
