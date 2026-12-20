package com.music.wavr.desktop.state

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.wavr.desktop.player.DesktopPlayerHost
import com.music.wavr.desktop.player.MpvPlayerEngine
import com.music.wavr.desktop.storage.DesktopConfigStore
import com.music.wavr.desktop.storage.DesktopPaths
import com.music.wavr.desktop.storage.DesktopSettings
import com.music.wavr.desktop.storage.LibrarySortOrder
import com.music.wavr.desktop.storage.LibraryStore
import com.music.wavr.desktop.storage.PersistedLibrary
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.storage.SavedPlaylist
import com.music.wavr.desktop.storage.StoredSong
import com.music.wavr.desktop.storage.WavrThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.music.wavr.desktop.party.HandoffReceiver
import com.music.wavr.desktop.party.PartyIdentity
import com.music.wavr.desktop.update.DesktopUpdate
import com.music.wavr.desktop.update.UpdateManager
import com.music.wavr.desktop.update.UpdateState
import java.io.Closeable
import java.util.UUID

enum class WavrTab {
    HOME,
    LIBRARY,
    SEARCH,
    RECEIVE,
    SPOTIFY,
    SETTINGS,
    TASTE,
    TOGETHER,
}

enum class LibrarySegment {
    ALBUMS,
    PLAYLISTS,
}

data class LyricsUiState(
    val trackId: String? = null,
    val loading: Boolean = false,
    val lines: List<LyricLine> = emptyList(),
    val source: LyricsSource? = null,
    val error: String? = null,
)

data class SpotifyImportUiState(
    val urlInput: String = "",
    val isImporting: Boolean = false,
    val stageText: String = "",
    val playlistName: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val matchedSongs: List<Song> = emptyList(),
    val unmatchedTracks: List<SpotifyImportTrack> = emptyList(),
    val error: String? = null,
    val savedNotice: String? = null,
)

data class WavrUiState(
    val activeTab: WavrTab = WavrTab.HOME,
    val librarySegment: LibrarySegment = LibrarySegment.ALBUMS,
    val librarySearchQuery: String = "",
    val settings: DesktopSettings = DesktopSettings(),
    val savedAlbums: List<SavedAlbum> = emptyList(),
    val savedPlaylists: List<SavedPlaylist> = emptyList(),
    val likedSongs: List<Song> = emptyList(),
    val history: List<Song> = emptyList(),
    val homeLoading: Boolean = false,
    val homeError: String? = null,
    val homeShelves: List<HomeShelf> = emptyList(),
    val coverflowAlbums: List<SavedAlbum> = emptyList(),
    val activeCoverflowIndex: Int = 0,
    val rankedItems: List<ShelfItem> = emptyList(),
    val searchQuery: String = "",
    val searchFilter: SearchFilter = SearchFilter.ALL,
    val searchSuggestions: List<String> = emptyList(),
    val searchLoading: Boolean = false,
    val searchResults: List<SearchResult> = emptyList(),
    val searchError: String? = null,
    val detailPage: DetailPage? = null,
    val detailLoading: Boolean = false,
    val showNowPlaying: Boolean = false,
    val showQueueDrawer: Boolean = false,
    val lyrics: LyricsUiState = LyricsUiState(),
    val spotifyImport: SpotifyImportUiState = SpotifyImportUiState(),
    val toastMessage: String? = null,
)

class WavrAppState(
    private val store: LibraryStore = LibraryStore(),
    autoLoadNetwork: Boolean = true,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val player = MpvPlayerEngine(
        onTrackStarted = { song ->
            recordHistory(song)
            loadLyricsFor(song)
        },
        onPrefetchNext = { song -> prefetchNext(song) },
    )

    val playLog = com.music.wavr.desktop.services.PlayLog(java.io.File(com.music.wavr.desktop.storage.DesktopPaths.dataDir, "plays.jsonl"))
    val downloads = com.music.wavr.desktop.services.DownloadManager(
        com.music.wavr.desktop.storage.DesktopPaths.dataDir,
    ) {
        val d = _ui.value.settings.extras.downloadsDir
        if (d.isNotBlank()) java.io.File(d) else java.io.File(System.getProperty("user.home"), "Music/wavr")
    }
    val together = com.music.wavr.desktop.party.ListenTogether(
        scope = scope,
        identity = { partyIdentity() },
        playback = { player.state.value },
        playSong = { song, pos ->
            player.playSingle(song)
            scope.launch { delay(2500); player.seekTo(pos) }
        },
        seekTo = { player.seekTo(it) },
        setPlaying = { want -> if (player.state.value.isPlaying != want) player.togglePlayPause() },
    )
    val connectionStatus = MutableStateFlow("")
    val connections = com.music.wavr.desktop.services.ConnectionsService(
        state = player.state,
        settings = { _ui.value.settings.extras },
        playLog = playLog,
        onStatus = { connectionStatus.value = it },
        seek = { player.seekTo(it) },
    )
    private var smtcJob: kotlinx.coroutines.Job? = null
    private var smtc: com.music.wavr.desktop.services.WindowsIntegration.Smtc? = null
    private var hotkeys: com.music.wavr.desktop.services.WindowsIntegration.Hotkeys? = null

    init {
        // The sharedUi player surfaces (video picture, video-mode choice)
        // read the engine through the host.
        DesktopPlayerHost.attach(player)
        player.localPathFor = { downloads.localPathFor(it) }
        scope.launch {
            player.state
                .map { it.videoMode }
                .distinctUntilChanged()
                .collect { on ->
                    DesktopPlayerHost.setVideoMode(on)
                    // Video mode decides which lyrics may answer, so the panel
                    // reloads on a flip rather than keeping the audio-mode set.
                    player.state.value.currentTrack?.let { loadLyricsFor(it) }
                }
        }
        // "Mixing" label in the shared player while a crossfade runs.
        scope.launch {
            player.mixing.collect { DesktopPlayerHost.setMixing(it) }
        }
    }

    // --- In-app updates (GitHub releases: flamex111/wavr) -------------------

    val updates = UpdateManager()

    // --- Receive from phone (Listen Together handoff) ----------------------
    // A private two-seat party on the relay; the phone hands its song over
    // and keeps playing until this side acks an audible start.

    private val partyConfig = DesktopConfigStore()

    val handoffReceiver: HandoffReceiver by lazy {
        HandoffReceiver(
            scope = scope,
            identity = partyIdentity(),
            performer = object : HandoffReceiver.Performer {
                override fun load(song: com.music.bitchord.data.model.Song, positionMs: Long) {
                    player.playSingle(song)
                }

                override fun seek(positionMs: Long) = player.seekTo(positionMs)

                override fun probe(): Triple<Boolean, Long, String?> {
                    val s = player.state.value
                    return Triple(s.isPlaying, s.positionMs, s.errorMessage)
                }

                override fun pause() {
                    if (player.state.value.isPlaying) player.togglePlayPause()
                }
            },
        )
    }

    // --- Lyrics themes (Better Lyrics community presets, via ytm-rs) -------

    private val _lyricsThemeId = MutableStateFlow(partyConfig.getString("lyrics.themeId"))
    val lyricsThemeId: StateFlow<String?> = _lyricsThemeId.asStateFlow()

    fun setLyricsTheme(id: String?) {
        if (id == null) partyConfig.putString("lyrics.themeId", "") else partyConfig.putString("lyrics.themeId", id)
        _lyricsThemeId.value = id?.takeIf { it.isNotBlank() }
        applyThemeMix()
    }

    /** Mixing is ON in every theme; each lyrics theme just sets its own crossfade length. Default look keeps the Settings value. */
    fun applyThemeMix() {
        val id = _lyricsThemeId.value
        val sec = when {
            id == null -> _ui.value.settings.automixFadeSeconds
            Regex("record|vinyl|burn|darky|classic|recover").containsMatchIn(id) -> 12
            Regex("apple|clarity|expressive|material|m3").containsMatchIn(id) -> 8
            Regex("spicy|dynamic|colorful|eblp|nextgen|ad-").containsMatchIn(id) -> 6
            else -> _ui.value.settings.automixFadeSeconds
        }
        player.setAutomixFade(sec)
    }

    private fun partyIdentity(): PartyIdentity {
        var userId = partyConfig.getString("party.userId")
        var deviceId = partyConfig.getString("party.deviceId")
        if (userId == null) {
            userId = UUID.randomUUID().toString()
            partyConfig.putString("party.userId", userId)
        }
        if (deviceId == null) {
            deviceId = UUID.randomUUID().toString()
            partyConfig.putString("party.deviceId", deviceId)
        }
        val name = partyConfig.getString("party.displayName") ?: "wavr desktop"
        return PartyIdentity(userId = userId, deviceId = deviceId, displayName = name)
    }

    private val _updateDismissed = MutableStateFlow(false)
    val updateDismissed: StateFlow<Boolean> = _updateDismissed.asStateFlow()

    fun dismissUpdatePrompt() {
        if (updates.state.value is UpdateState.Failed) updates.reset()
        _updateDismissed.value = true
    }

    fun checkForUpdates() {
        _updateDismissed.value = false
        updates.check(manual = true)
    }

    fun startUpdateDownload(update: DesktopUpdate) {
        _updateDismissed.value = false
        updates.download(update)
    }

    fun installUpdate(ready: UpdateState.ReadyToInstall, exitApp: () -> Unit) {
        updates.install(ready, exitApp)
    }


    private val _ui = MutableStateFlow(WavrUiState())
    val ui: StateFlow<WavrUiState> = _ui.asStateFlow()

    private var lyricsJob: Job? = null
    private var searchJob: Job? = null
    private var suggestJob: Job? = null
    private var detailJob: Job? = null
    private var spotifyJob: Job? = null

    init {
        com.music.wavr.desktop.player.DesktopAppUiHost.bind(downloads.entries, ui)
        InnerTubeXResolver.init(
            filesDir = DesktopPaths.dataDir,
            store = DesktopConfigStore(),
            poTokenProvider = null,
        )

        val persisted = store.load()
        _ui.update {
            it.copy(
                settings = persisted.settings,
                savedAlbums = persisted.savedAlbums,
                savedPlaylists = persisted.savedPlaylists,
                likedSongs = persisted.likedSongs.map(StoredSong::toSong),
                history = persisted.history.map(StoredSong::toSong),
                coverflowAlbums = persisted.savedAlbums,
            )
        }
        player.configure(
            customMpvPath = persisted.settings.mpvCustomPath,
            audioQualityKbps = persisted.settings.audioQualityKbps,
            gapless = persisted.settings.gaplessEnabled,
            autoplay = persisted.settings.autoplayEnabled,
            videoMode = persisted.settings.videoModeEnabled,
            volume = persisted.settings.volume,
            automix = persisted.settings.automixEnabled,
            automixFadeSeconds = persisted.settings.automixFadeSeconds,
        )
        com.music.bitchord.data.lyrics.LyricsTranslation.cacheDir = com.music.wavr.desktop.storage.DesktopPaths.cacheDir
        com.music.bitchord.data.aifilter.AiSongs.hide.value = persisted.settings.hideAiSongs
        // The Connect device mints its bearer from this cookie; empty means no
        // Spotify side at all, which is a supported state, not an error.
        com.music.wavr.desktop.DesktopSpotifyAuth.install(persisted.settings.spotifySpdc)
        // Spotify Connect: register this desktop as a device the listener's
        // other Spotify apps can see and control. A track the cluster names is
        // only played when the queue already holds that Spotify id, so nothing
        // here plays a different song under the right name.
        com.music.wavr.desktop.connect.DesktopSpotifyConnect.init(
            engine = player,
            resolveSpotifyTrack = { spotifyId ->
                player.state.value.queue.firstOrNull { it.spotifyId == spotifyId }?.videoId
            },
        )
        DesktopPlayerHost.setAnimatedArtwork(persisted.settings.animatedArtworkEnabled)
        DesktopPlayerHost.setAutomixEnabled(persisted.settings.automixEnabled)
        DesktopPlayerHost.setArtworkTransitions(
            persisted.settings.automixArtTransition,
            persisted.settings.automixMiniArtTransition,
        )
        player.setAutomixPerformance(persisted.settings.automixPerformanceMode)
        applyAudioFx()
        applyWindowsExtras()
        applyThemeMix()
        connections.start()

        if (autoLoadNetwork) {
            refreshHome()
            // Silent release check shortly after launch; only surfaces a
            // prompt when a newer desktop installer is actually published.
            scope.launch {
                delay(8_000)
                updates.check()
            }
        }
    }

    fun selectTab(tab: WavrTab) {
        _ui.update { it.copy(activeTab = tab, detailPage = null, showNowPlaying = false) }
    }

    fun setLibrarySegment(seg: LibrarySegment) {
        _ui.update { it.copy(librarySegment = seg) }
    }

    fun setLibrarySearchQuery(q: String) {
        _ui.update { it.copy(librarySearchQuery = q) }
    }

    fun cycleLibrarySort() {
        val next = when (_ui.value.settings.librarySortOrder) {
            LibrarySortOrder.RECENT -> LibrarySortOrder.TITLE
            LibrarySortOrder.TITLE -> LibrarySortOrder.ARTIST
            LibrarySortOrder.ARTIST -> LibrarySortOrder.RECENT
        }
        updateSettings { it.copy(librarySortOrder = next) }
        showToast("Sorted by ${next.label}")
    }

    fun cycleLibraryGridDensity() {
        val nextCols = when (_ui.value.settings.libraryGridColumns) {
            4 -> 5
            5 -> 6
            else -> 4
        }
        updateSettings { it.copy(libraryGridColumns = nextCols) }
    }

    fun toggleTheme() {
        val next = if (_ui.value.settings.theme == WavrThemeMode.OBSIDIAN) {
            WavrThemeMode.BONE
        } else {
            WavrThemeMode.OBSIDIAN
        }
        setTheme(next)
    }

    fun setTheme(mode: WavrThemeMode) {
        updateSettings { it.copy(theme = mode) }
    }

    fun setAudioQuality(kbps: Int) {
        updateSettings { it.copy(audioQualityKbps = kbps) }
        player.configure(
            customMpvPath = _ui.value.settings.mpvCustomPath,
            audioQualityKbps = kbps,
            gapless = _ui.value.settings.gaplessEnabled,
            autoplay = _ui.value.settings.autoplayEnabled,
            videoMode = _ui.value.settings.videoModeEnabled,
            volume = player.state.value.volume,
        )
    }

    fun setCustomMpvPath(path: String) {
        updateSettings { it.copy(mpvCustomPath = path) }
        player.refreshMpvStatus(path)
    }

    fun setGapless(enabled: Boolean) {
        updateSettings { it.copy(gaplessEnabled = enabled) }
        player.configure(
            customMpvPath = _ui.value.settings.mpvCustomPath,
            audioQualityKbps = _ui.value.settings.audioQualityKbps,
            gapless = enabled,
            autoplay = _ui.value.settings.autoplayEnabled,
            videoMode = _ui.value.settings.videoModeEnabled,
            volume = player.state.value.volume,
        )
    }

    fun setSpotifySpdc(cookie: String) {
        updateSettings { it.copy(spotifySpdc = cookie.trim()) }
        com.music.wavr.desktop.DesktopSpotifyAuth.install(cookie)
    }

    fun setHideAiSongs(enabled: Boolean) {
        updateSettings { it.copy(hideAiSongs = enabled) }
        com.music.bitchord.data.aifilter.AiSongs.hide.value = enabled
    }

    fun setAutoplay(enabled: Boolean) {
        updateSettings { it.copy(autoplayEnabled = enabled) }
        player.configure(
            customMpvPath = _ui.value.settings.mpvCustomPath,
            audioQualityKbps = _ui.value.settings.audioQualityKbps,
            gapless = _ui.value.settings.gaplessEnabled,
            autoplay = enabled,
            videoMode = _ui.value.settings.videoModeEnabled,
            volume = player.state.value.volume,
        )
    }

    fun setAnimatedArtwork(enabled: Boolean) {
        updateSettings { it.copy(animatedArtworkEnabled = enabled) }
        DesktopPlayerHost.setAnimatedArtwork(enabled)
    }

    fun setAutomix(enabled: Boolean) {
        updateSettings { it.copy(automixEnabled = enabled) }
        player.setAutomix(enabled)
        DesktopPlayerHost.setAutomixEnabled(enabled)
    }

    fun setAutomixArtTransition(enabled: Boolean) {
        updateSettings { it.copy(automixArtTransition = enabled) }
        DesktopPlayerHost.setArtworkTransitions(enabled, _ui.value.settings.automixMiniArtTransition)
    }

    fun setAutomixMiniArtTransition(enabled: Boolean) {
        updateSettings { it.copy(automixMiniArtTransition = enabled) }
        DesktopPlayerHost.setArtworkTransitions(_ui.value.settings.automixArtTransition, enabled)
    }

    fun setAutomixPerformanceMode(mode: String) {
        updateSettings { it.copy(automixPerformanceMode = mode) }
        player.setAutomixPerformance(mode)
    }

    fun updateExtras(transform: (com.music.wavr.desktop.storage.ExtraSettings) -> com.music.wavr.desktop.storage.ExtraSettings) {
        updateSettings { it.copy(extras = transform(it.extras)) }
        applyAudioFx()
        onExtrasChanged()
    }

    fun applyAudioFx() {
        val x = _ui.value.settings.extras
        player.setAudioFx(com.music.wavr.desktop.audio.AudioFx.filterChain(x), x.speed.toDouble())
    }


    /** Re-applies the opt-in Windows switches whenever Settings change. */
    private fun applyWindowsExtras() {
        val x = _ui.value.settings.extras
        val w = com.music.wavr.desktop.services.WindowsIntegration
        if (!w.isWindows) return
        w.setKeepAwake(x.keepAwake)
        if (x.smtc) {
            if (smtc == null) smtc = com.music.wavr.desktop.services.WindowsIntegration.Smtc { b ->
                when (b) { "Play", "Pause" -> player.togglePlayPause(); "Next" -> player.next(); "Previous" -> player.previous() }
            }.also { it.start() }
            if (smtcJob == null) smtcJob = scope.launch { player.state.collect { st -> st.currentTrack?.let { smtc?.update(it.title, it.artist, st.isPlaying) } } }
        } else { smtc?.close(); smtc = null; smtcJob?.cancel(); smtcJob = null }
        if (x.mediaKeys && hotkeys == null) {
            hotkeys = com.music.wavr.desktop.services.WindowsIntegration.Hotkeys({ player.togglePlayPause() }, { player.next() }, { player.previous() }, { player.stop() }).also { it.start() }
        }
    }

    fun setAutostart(on: Boolean) {
        updateExtras { it.copy(autostart = on) }
        com.music.wavr.desktop.services.WindowsIntegration.setAutostart(on)
    }

    /** Hook for the services (scrobbling, Discord, Windows integration) to re-read settings. */
    var onExtrasChanged: () -> Unit = { applyWindowsExtras() }

    fun downloadSong(song: Song) {
        scope.launch {
            downloads.message.value = "Downloading ${song.title}…"
            downloads.download(song, _ui.value.settings.extras.downloadLyrics)
                .onSuccess { downloads.message.value = "Saved ${song.title}" + if (it.lrcPath != null) " + synced lyrics" else "" }
        }
    }

    fun downloadAllLiked() { _ui.value.likedSongs.forEach { s -> if (!downloads.isDownloaded(s.videoId)) scope.launch { downloads.download(s, _ui.value.settings.extras.downloadLyrics) } } }

    fun runBg(block: suspend () -> Unit) { scope.launch { block() } }

    fun setVolume(vol: Int) {
        player.setVolume(vol)
        updateSettings { it.copy(volume = vol.coerceIn(0, 100)) }
    }

    fun setShowNowPlaying(show: Boolean) {
        _ui.update { it.copy(showNowPlaying = show) }
        if (show) {
            player.state.value.currentTrack?.let { current ->
                if (_ui.value.lyrics.trackId != current.videoId && !_ui.value.lyrics.loading) {
                    loadLyricsFor(current)
                }
            }
        }
    }

    fun toggleQueueDrawer() {
        _ui.update { it.copy(showQueueDrawer = !it.showQueueDrawer) }
    }

    fun setShowQueueDrawer(show: Boolean) {
        _ui.update { it.copy(showQueueDrawer = show) }
    }

    fun selectCoverflowIndex(index: Int) {
        val albums = _ui.value.coverflowAlbums
        if (albums.isEmpty()) return
        _ui.update { it.copy(activeCoverflowIndex = index.coerceIn(0, albums.lastIndex)) }
    }

    fun stepCoverflow(delta: Int) {
        val albums = _ui.value.coverflowAlbums
        if (albums.isEmpty()) return
        val next = (_ui.value.activeCoverflowIndex + delta).mod(albums.size)
        _ui.update { it.copy(activeCoverflowIndex = next) }
    }

    fun playCoverflowAlbum(album: SavedAlbum) {
        if (album.tracks.isNotEmpty()) {
            player.playTracks(album.tracks.map(StoredSong::toSong), 0)
            return
        }
        val browseId = album.browseId
        if (!browseId.isNullOrBlank()) {
            scope.launch {
                val songs = YtMusicRepository.allSongs(browseId).getOrNull().orEmpty()
                if (songs.isNotEmpty()) {
                    player.playTracks(songs, 0)
                } else {
                    openBrowse(browseId, album.title, album.artist, album.thumbnailUrl, BrowseType.ALBUM)
                }
            }
        }
    }

    fun refreshHome() {
        scope.launch {
            _ui.update { it.copy(homeLoading = true, homeError = null) }
            val result = YtMusicRepository.home()
            result.onSuccess { feed ->
                val shelves = feed.shelves
                val albumCards = shelves.flatMap { it.items }
                    .filter { !it.browseId.isNullOrBlank() && !it.thumbnailUrl.isNullOrBlank() }
                    .distinctBy { it.browseId }
                    .take(18)
                    .mapIndexed { idx, item ->
                        SavedAlbum(
                            id = item.browseId ?: "yt-$idx",
                            title = item.title,
                            artist = item.subtitle.substringBefore("•").trim().ifBlank { "YouTube Music" },
                            year = Regex("""\b(19|20)\d{2}\b""").find(item.subtitle)?.value ?: "",
                            trackCount = 0,
                            thumbnailUrl = item.thumbnailUrl,
                            browseId = item.browseId,
                        )
                    }

                val ranked = shelves.flatMap { it.items }
                    .filter { !it.thumbnailUrl.isNullOrBlank() }
                    .distinctBy { it.videoId ?: it.browseId ?: it.title }
                    .take(8)

                _ui.update { s ->
                    val mergedCoverflow = if (s.savedAlbums.size >= 5) {
                        s.savedAlbums
                    } else {
                        (s.savedAlbums + albumCards).distinctBy { it.id }.take(12)
                    }
                    // Also seed library grid view with live browsed albums if user has not saved any yet
                    val gridAlbums = if (s.savedAlbums.isNotEmpty()) s.savedAlbums else albumCards
                    s.copy(
                        homeLoading = false,
                        homeShelves = shelves,
                        coverflowAlbums = mergedCoverflow,
                        activeCoverflowIndex = (mergedCoverflow.size / 2).coerceIn(0, (mergedCoverflow.size - 1).coerceAtLeast(0)),
                        rankedItems = ranked,
                        savedAlbums = gridAlbums,
                    )
                }
            }.onFailure { err ->
                _ui.update {
                    it.copy(
                        homeLoading = false,
                        homeError = err.message ?: "Unable to reach YouTube Music",
                    )
                }
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _ui.update { it.copy(searchQuery = query) }
        suggestJob?.cancel()
        if (query.trim().length < 2) {
            _ui.update { it.copy(searchSuggestions = emptyList()) }
            return
        }
        suggestJob = scope.launch {
            val sug = YtMusicRepository.searchSuggestions(query.trim()).getOrNull().orEmpty()
            _ui.update { it.copy(searchSuggestions = sug.take(6)) }
        }
    }

    fun setSearchFilter(filter: SearchFilter) {
        _ui.update { it.copy(searchFilter = filter) }
        if (_ui.value.searchQuery.isNotBlank()) {
            submitSearch(_ui.value.searchQuery, filter)
        }
    }

    fun submitSearch(query: String = _ui.value.searchQuery, filter: SearchFilter = _ui.value.searchFilter) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        _ui.update {
            it.copy(
                activeTab = WavrTab.SEARCH,
                detailPage = null,
                searchQuery = clean,
                searchFilter = filter,
                searchLoading = true,
                searchError = null,
                searchSuggestions = emptyList(),
            )
        }
        searchJob?.cancel()
        searchJob = scope.launch {
            YtMusicRepository.search(clean, filter)
                .onSuccess { results ->
                    _ui.update { it.copy(searchLoading = false, searchResults = results) }
                }
                .onFailure { err ->
                    _ui.update { it.copy(searchLoading = false, searchError = err.message ?: "Search failed") }
                }
        }
    }

    fun openShelfItem(item: ShelfItem) {
        if (!item.videoId.isNullOrBlank()) {
            val song = Song(
                videoId = item.videoId!!,
                title = item.title,
                artist = item.subtitle.substringBefore("•").trim().ifBlank { "Unknown Artist" },
                thumbnailUrl = item.thumbnailUrl,
                isVideo = item.isVideo,
            )
            player.playSingle(song)
            return
        }
        if (!item.browseId.isNullOrBlank()) {
            openBrowse(
                browseId = item.browseId!!,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
                type = if (item.browseId!!.startsWith("MPRE")) BrowseType.ALBUM else BrowseType.PLAYLIST,
            )
        }
    }

    fun openBrowseItem(item: BrowseItem) {
        openBrowse(item.browseId, item.title, item.subtitle, item.thumbnailUrl, item.type)
    }

    fun openSavedAlbum(album: SavedAlbum) {
        if (album.tracks.isNotEmpty() && album.browseId.isNullOrBlank()) {
            _ui.update {
                it.copy(
                    detailPage = DetailPage(
                        browseId = album.id,
                        title = album.title,
                        subtitle = listOfNotNull(album.artist.takeIf { a -> a.isNotBlank() }, album.year.takeIf { y -> y.isNotBlank() }).joinToString(" · "),
                        thumbnailUrl = album.thumbnailUrl,
                        songs = UiState.Success(album.tracks.map(StoredSong::toSong)),
                        type = BrowseType.ALBUM,
                    ),
                    detailLoading = false,
                )
            }
            return
        }
        val bid = album.browseId ?: album.id
        openBrowse(
            browseId = bid,
            title = album.title,
            subtitle = listOfNotNull(album.artist.takeIf { it.isNotBlank() }, album.year.takeIf { it.isNotBlank() }).joinToString(" · "),
            thumbnailUrl = album.thumbnailUrl,
            type = BrowseType.ALBUM,
            fallbackTracks = album.tracks.map(StoredSong::toSong),
        )
    }

    fun openSavedPlaylist(playlist: SavedPlaylist) {
        _ui.update {
            it.copy(
                detailPage = DetailPage(
                    browseId = playlist.id,
                    title = playlist.name,
                    subtitle = playlist.description.ifBlank { "${playlist.tracks.size} tracks · ${playlist.source}" },
                    thumbnailUrl = playlist.thumbnailUrl ?: playlist.tracks.firstOrNull()?.thumbnailUrl,
                    songs = UiState.Success(playlist.tracks.map(StoredSong::toSong)),
                    type = BrowseType.PLAYLIST,
                ),
                detailLoading = false,
            )
        }
    }

    fun openBrowse(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
        type: BrowseType,
        fallbackTracks: List<Song> = emptyList(),
    ) {
        _ui.update {
            it.copy(
                detailLoading = true,
                detailPage = DetailPage(
                    browseId = browseId,
                    title = title,
                    subtitle = subtitle,
                    thumbnailUrl = thumbnailUrl,
                    songs = if (fallbackTracks.isNotEmpty()) UiState.Success(fallbackTracks) else UiState.Loading,
                    type = type,
                ),
            )
        }
        detailJob?.cancel()
        detailJob = scope.launch {
            val res = YtMusicRepository.browseSongs(browseId)
            res.onSuccess { page ->
                val resolvedTitle = page.header?.title?.takeIf { it.isNotBlank() } ?: title
                val resolvedSubtitle = page.header?.subtitle?.takeIf { it.isNotBlank() } ?: subtitle
                val resolvedThumb = page.header?.thumbnailUrl ?: thumbnailUrl
                _ui.update {
                    it.copy(
                        detailLoading = false,
                        detailPage = DetailPage(
                            browseId = browseId,
                            title = resolvedTitle,
                            subtitle = resolvedSubtitle,
                            thumbnailUrl = resolvedThumb,
                            songs = UiState.Success(page.songs),
                            type = type,
                            continuation = page.continuation,
                            description = page.description,
                        ),
                    )
                }
            }.onFailure { err ->
                if (fallbackTracks.isEmpty()) {
                    _ui.update { s ->
                        s.copy(
                            detailLoading = false,
                            detailPage = s.detailPage?.copy(songs = UiState.Error(err.message ?: "Could not load tracks")),
                        )
                    }
                } else {
                    _ui.update { it.copy(detailLoading = false) }
                }
            }
        }
    }

    fun closeDetail() {
        _ui.update { it.copy(detailPage = null) }
    }

    /** Opens the playing track's album page, from the Now Playing album link. */
    fun openSongAlbum(song: Song) {
        val id = song.albumId ?: return
        _ui.update { it.copy(showNowPlaying = false) }
        openBrowse(
            browseId = id,
            title = song.albumName ?: song.title,
            subtitle = song.artist,
            thumbnailUrl = song.thumbnailUrl,
            type = BrowseType.ALBUM,
        )
    }

    /** Opens an artist page from the Now Playing credit line; untracked credits get a toast. */
    fun openSongArtist(browseId: String?, name: String) {
        if (browseId.isNullOrBlank()) {
            showToast("No artist page linked for $name")
            return
        }
        _ui.update { it.copy(showNowPlaying = false) }
        openBrowse(
            browseId = browseId,
            title = name,
            subtitle = "Artist",
            thumbnailUrl = null,
            type = BrowseType.ARTIST,
        )
    }

    fun toggleLike(song: Song) {
        val current = _ui.value.likedSongs
        val exists = current.any { it.videoId == song.videoId }
        val updated = if (exists) current.filterNot { it.videoId == song.videoId } else listOf(song) + current
        _ui.update { it.copy(likedSongs = updated) }
        persist()
        showToast(if (exists) "Removed from Liked Songs" else "Added to Liked Songs")
    }

    fun isLiked(videoId: String): Boolean = _ui.value.likedSongs.any { it.videoId == videoId }

    fun toggleSaveAlbum(detail: DetailPage) {
        val existing = _ui.value.savedAlbums
        val already = existing.any { it.id == detail.browseId || it.browseId == detail.browseId }
        val songs = (detail.songs as? UiState.Success)?.data.orEmpty()
        val updated = if (already) {
            existing.filterNot { it.id == detail.browseId || it.browseId == detail.browseId }
        } else {
            val newAlbum = SavedAlbum(
                id = detail.browseId,
                title = detail.title,
                artist = detail.subtitle.substringBefore("·").substringBefore("•").trim().ifBlank { "Artist" },
                year = Regex("""\b(19|20)\d{2}\b""").find(detail.subtitle)?.value ?: "",
                trackCount = songs.size,
                thumbnailUrl = detail.thumbnailUrl,
                browseId = detail.browseId,
                tracks = songs.map(StoredSong::from),
            )
            listOf(newAlbum) + existing
        }
        _ui.update { it.copy(savedAlbums = updated, coverflowAlbums = if (updated.isNotEmpty()) updated else it.coverflowAlbums) }
        persist()
        showToast(if (already) "Removed from Library" else "Saved to Albums")
    }

    fun isAlbumSaved(browseId: String): Boolean =
        _ui.value.savedAlbums.any { it.id == browseId || it.browseId == browseId }

    private val lyricsPrefetch = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<LyricsRepository.Result?>>()

    /** Warms the next track's cover (image cache) and lyrics while the current one still plays. */
    fun prefetchNext(song: Song) {
        runCatching {
            val ctx = coil3.PlatformContext.INSTANCE
            val loader = coil3.SingletonImageLoader.get(ctx)
            listOf(1200, 600).mapNotNull { song.artworkAt(it) }.distinct().forEach { url ->
                loader.enqueue(coil3.request.ImageRequest.Builder(ctx).data(url).build())
            }
        }
        if (lyricsPrefetch.size > 4) lyricsPrefetch.clear()
        lyricsPrefetch.getOrPut(song.videoId) {
            scope.async {
                runCatching {
                    LyricsRepository.lyrics(
                        videoId = song.videoId,
                        title = song.title,
                        artist = song.artist,
                        durationMs = song.durationMillis(),
                        album = song.albumName,
                        prioritizeSyllableSync = true,
                    )
                }.getOrNull()
            }
        }
    }

    fun loadLyricsFor(song: Song) {
        lyricsJob?.cancel()
        _ui.update {
            it.copy(
                lyrics = LyricsUiState(
                    trackId = song.videoId,
                    loading = true,
                    lines = emptyList(),
                    source = null,
                    error = null,
                ),
            )
        }
        lyricsJob = scope.launch {
            // A downloaded song's lyrics are kept on disk, so they show with no network.
            com.music.wavr.desktop.services.OfflineLyrics.load(downloads.lyricsDir, song.videoId)?.takeIf { it.isNotEmpty() }?.let { saved ->
                _ui.update { it.copy(lyrics = LyricsUiState(trackId = song.videoId, loading = false, lines = saved, source = null, error = null)) }
                return@launch
            }
            val dur = player.state.value.durationMs.takeIf { it > 0L } ?: song.durationMillis()
            // While the picture plays, only lrc.red may answer: its stamps are
            // written against the release audio the video carries, and a line
            // from any other provider drifts against the picture. No lrc.red
            // entry means no lyrics, never a source that would fall out of step.
            // A prefetched answer is skipped then too: it was fetched under the
            // audio-mode rules, so it may have come from any provider.
            val videoOn = player.state.value.videoMode
            val prefetched = if (videoOn) {
                null
            } else {
                lyricsPrefetch.remove(song.videoId)?.let { runCatching { it.await() }.getOrNull() }
            }
            val result = if (prefetched != null && prefetched.lines.isNotEmpty()) prefetched else runCatching {
                LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = dur,
                    album = song.albumName,
                    sources = if (videoOn) setOf(LyricsSource.LRC_RED) else LyricsSource.entries.toSet(),
                    order = if (videoOn) listOf(LyricsSource.LRC_RED) else LyricsSource.entries,
                    prioritizeSyllableSync = true,
                )
            }.getOrNull()

            _ui.update {
                it.copy(
                    lyrics = LyricsUiState(
                        trackId = song.videoId,
                        loading = false,
                        lines = result?.lines.orEmpty(),
                        source = result?.source,
                        error = if (result == null || result.lines.isEmpty()) "No synced lyrics found for this track." else null,
                    ),
                )
            }
        }
    }

    fun onSpotifyUrlChanged(url: String) {
        _ui.update { it.copy(spotifyImport = it.spotifyImport.copy(urlInput = url, error = null, savedNotice = null)) }
    }

    fun startSpotifyImport() {
        val raw = _ui.value.spotifyImport.urlInput.trim()
        val playlistId = SpotifyImporter.extractPlaylistId(raw)
        if (playlistId == null) {
            _ui.update {
                it.copy(
                    spotifyImport = it.spotifyImport.copy(
                        error = "Paste a valid Spotify playlist link (https://open.spotify.com/playlist/...)",
                    ),
                )
            }
            return
        }

        spotifyJob?.cancel()
        spotifyJob = scope.launch {
            _ui.update {
                it.copy(
                    spotifyImport = it.spotifyImport.copy(
                        isImporting = true,
                        stageText = "Fetching Spotify playlist…",
                        error = null,
                        savedNotice = null,
                        matchedSongs = emptyList(),
                        unmatchedTracks = emptyList(),
                        completed = 0,
                        total = 0,
                    ),
                )
            }
            runCatching {
                val (name, tracks) = SpotifyImporter.fetchPlaylistTracks(playlistId)
                _ui.update {
                    it.copy(
                        spotifyImport = it.spotifyImport.copy(
                            playlistName = name,
                            total = tracks.size,
                            stageText = "Matching ${tracks.size} tracks on YouTube Music…",
                        ),
                    )
                }
                val (matched, unmatched) = SpotifyImporter.resolveToSongs(
                    tracks = tracks,
                    onProgress = { done, total ->
                        _ui.update {
                            it.copy(
                                spotifyImport = it.spotifyImport.copy(
                                    completed = done,
                                    total = total,
                                    stageText = "Matched $done of $total tracks…",
                                ),
                            )
                        }
                    },
                )
                _ui.update {
                    it.copy(
                        spotifyImport = it.spotifyImport.copy(
                            isImporting = false,
                            playlistName = name,
                            matchedSongs = matched,
                            unmatchedTracks = unmatched,
                            stageText = "Ready — ${matched.size} of ${tracks.size} matched",
                        ),
                    )
                }
            }.onFailure { err ->
                _ui.update {
                    it.copy(
                        spotifyImport = it.spotifyImport.copy(
                            isImporting = false,
                            error = err.message ?: "Spotify import failed. Make sure the playlist is public.",
                        ),
                    )
                }
            }
        }
    }

    fun saveImportedSpotifyPlaylist(playImmediately: Boolean) {
        val imp = _ui.value.spotifyImport
        if (imp.matchedSongs.isEmpty()) return
        val newPlaylist = SavedPlaylist(
            id = "spotify-${UUID.randomUUID().toString().take(8)}",
            name = imp.playlistName.ifBlank { "Imported Spotify Playlist" },
            description = "Imported from Spotify · ${imp.matchedSongs.size} tracks",
            thumbnailUrl = imp.matchedSongs.firstOrNull()?.thumbnailUrl,
            source = "spotify",
            tracks = imp.matchedSongs.map(StoredSong::from),
        )
        _ui.update {
            it.copy(
                savedPlaylists = listOf(newPlaylist) + it.savedPlaylists,
                spotifyImport = it.spotifyImport.copy(savedNotice = "Saved '${newPlaylist.name}' to Library"),
            )
        }
        persist()
        if (playImmediately) {
            player.playTracks(imp.matchedSongs, 0)
        }
    }

    fun showToast(message: String) {
        _ui.update { it.copy(toastMessage = message) }
    }

    fun clearToast() {
        _ui.update { it.copy(toastMessage = null) }
    }

    private fun recordHistory(song: Song) {
        _ui.update { s ->
            val updated = (listOf(song) + s.history.filterNot { it.videoId == song.videoId }).take(50)
            s.copy(history = updated)
        }
        persist()
    }

    private fun updateSettings(transform: (DesktopSettings) -> DesktopSettings) {
        _ui.update { it.copy(settings = transform(it.settings)) }
        persist()
    }

    private fun persist() {
        val s = _ui.value
        store.save(
            PersistedLibrary(
                settings = s.settings,
                savedAlbums = s.savedAlbums,
                savedPlaylists = s.savedPlaylists,
                likedSongs = s.likedSongs.map(StoredSong::from),
                history = s.history.map(StoredSong::from),
            ),
        )
    }

    override fun close() {
        lyricsJob?.cancel()
        searchJob?.cancel()
        suggestJob?.cancel()
        detailJob?.cancel()
        spotifyJob?.cancel()
        player.close()
        scope.cancel()
    }
}
