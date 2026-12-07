package com.music.wavr.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import com.music.wavr.desktop.state.WavrAppState
import com.music.wavr.desktop.state.WavrTab
import com.music.wavr.desktop.ui.WavrDesktopApp
import java.io.File

fun main(args: Array<String>) {
    com.music.wavr.desktop.player.DesktopPlayerHost.install()

    // Live integration smoke test: YTM search + home + lyrics + StreamResolver + real mpv JSON IPC
    if (args.contains("--smoke-test")) {
        runSmokeTest(args)
        return
    }

    // Headless preview rendering mode for visual QA & CI screenshots
    val renderIdx = args.indexOf("--render-previews")
    if (renderIdx >= 0) {
        val outDir = File(args.getOrNull(renderIdx + 1) ?: "build/previews")
        val coverIdx = args.indexOf("--cover-dir")
        val coverDir = if (coverIdx >= 0) args.getOrNull(coverIdx + 1)?.let(::File) else null
        PreviewRenderer.renderAll(outDir, coverDir)
        return
    }

    // Configure Coil 3 singleton ImageLoader with OkHttp + SVG support for JVM Desktop
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory())
                add(SvgDecoder.Factory())
            }
            .build()
    }

    application {
        val appState = remember { WavrAppState() }
        DisposableEffect(Unit) {
            onDispose { appState.close() }
        }

        // The usable screen area (taskbar excluded). A window taller than this puts the
        // bottom player bar under the taskbar, so the default size is capped to it.
        val workArea = remember {
            runCatching { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
        }
        val startW = minOf(1440, workArea?.width ?: 1440).coerceAtLeast(640)
        val startH = minOf(900, workArea?.height ?: 900).coerceAtLeast(480)
        val windowState = rememberWindowState(
            size = DpSize(startW.dp, startH.dp),
            position = WindowPosition.Aligned(Alignment.Center),
        )

        val icon = painterResource("icons/1-wavrmark.png")

        Window(
            onCloseRequest = {
                appState.close()
                exitApplication()
            },
            title = "wavr",
            icon = icon,
            state = windowState,
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                val cmdOrCtrl = event.isCtrlPressed || event.isMetaPressed
                when {
                    cmdOrCtrl && event.key == Key.F -> {
                        appState.selectTab(WavrTab.SEARCH)
                        true
                    }
                    event.key == Key.Spacebar && !cmdOrCtrl -> {
                        // Do not hijack Space while typing in search/settings/spotify screens
                        val tab = appState.ui.value.activeTab
                        if (tab == WavrTab.HOME || appState.ui.value.showNowPlaying) {
                            appState.player.togglePlayPause()
                            true
                        } else {
                            false
                        }
                    }
                    event.key == Key.DirectionLeft && cmdOrCtrl -> {
                        appState.player.seekRelative(-5_000L)
                        true
                    }
                    event.key == Key.DirectionRight && cmdOrCtrl -> {
                        appState.player.seekRelative(5_000L)
                        true
                    }
                    event.key == Key.DirectionUp && cmdOrCtrl -> {
                        appState.setVolume(appState.player.state.value.volume + 5)
                        true
                    }
                    event.key == Key.DirectionDown && cmdOrCtrl -> {
                        appState.setVolume(appState.player.state.value.volume - 5)
                        true
                    }
                    event.key == Key.L && cmdOrCtrl -> {
                        appState.setShowNowPlaying(!appState.ui.value.showNowPlaying)
                        true
                    }
                    event.key == Key.Q && cmdOrCtrl -> {
                        appState.toggleQueueDrawer()
                        true
                    }
                    event.key == Key.M && cmdOrCtrl -> {
                        appState.player.toggleMute()
                        true
                    }
                    else -> false
                }
            },
        ) {
            window.minimumSize = java.awt.Dimension(
                minOf(940, workArea?.width ?: 940),
                minOf(620, workArea?.height ?: 620),
            )
            WavrDesktopApp(appState = appState)
        }
    }
}


private fun runSmokeTest(args: Array<String>) {
    kotlinx.coroutines.runBlocking {
        com.music.bitchord.data.innertube.InnerTubeXResolver.init(
            filesDir = com.music.wavr.desktop.storage.DesktopPaths.dataDir,
            store = com.music.wavr.desktop.storage.DesktopConfigStore(),
            poTokenProvider = null,
        )
        println("[smoke] 1. Discovering mpv...")
        val mpv = com.music.wavr.desktop.player.MpvDiscovery.discover()
        println("[smoke]    mpv available=${mpv.available} path=${mpv.executablePath} ver=${mpv.versionLine}")

        println("[smoke] 2. Testing YtMusicRepository.home()...")
        val home = com.music.bitchord.data.YtMusicRepository.home()
        println("[smoke]    home success=${home.isSuccess} shelves=${home.getOrNull()?.shelves?.size ?: 0} err=${home.exceptionOrNull()?.message}")

        println("[smoke] 3. Testing YtMusicRepository.search()...")
        val search = com.music.bitchord.data.YtMusicRepository.search(
            "Mac DeMarco Rock and Roll Night Club",
            com.music.bitchord.data.model.SearchFilter.SONGS,
        )
        val tracks = search.getOrNull()?.mapNotNull {
            when (it) {
                is com.music.bitchord.data.model.SearchResult.TopTrack -> it.song
                is com.music.bitchord.data.model.SearchResult.Track -> it.song
                else -> null
            }
        }.orEmpty()
        val first = tracks.firstOrNull()
        println("[smoke]    search success=${search.isSuccess} tracks=${tracks.size} top=${first?.title} (${first?.videoId})")

        if (first != null) {
            println("[smoke] 4. Testing LyricsRepository.lyrics()...")
            val lyr = runCatching {
                com.music.bitchord.data.lyrics.LyricsRepository.lyrics(
                    videoId = first.videoId,
                    title = first.title,
                    artist = first.artist,
                    durationMs = 190_000L,
                    prioritizeSyllableSync = true,
                )
            }.getOrNull()
            println("[smoke]    lyrics lines=${lyr?.lines?.size ?: 0} source=${lyr?.source?.label} wordSynced=${lyr?.lines?.any { it.isWordSynced }}")

            println("[smoke] 5. Testing StreamResolver.resolve(${first.videoId})...")
            val stream = runCatching { com.music.bitchord.data.innertube.StreamResolver.resolve(first.videoId) }
            println("[smoke]    stream success=${stream.isSuccess} urlLen=${stream.getOrNull()?.length ?: 0} err=${stream.exceptionOrNull()?.message}")
        }

        val mediaIdx = args.indexOf("--media")
        val mediaFile = if (mediaIdx >= 0) args.getOrNull(mediaIdx + 1) else null
        if (mpv.available && mediaFile != null) {
            println("[smoke] 6. Testing real MpvPlayerEngine JSON IPC playback on $mediaFile...")
            val engine = com.music.wavr.desktop.player.MpvPlayerEngine()
            try {
                engine.refreshMpvStatus()
                val loaded = engine.loadDirectMedia(mediaFile, "Smoke Tone")
                kotlinx.coroutines.delay(1800)
                val st = engine.state.value
                println("[smoke]    loaded=$loaded isPlaying=${st.isPlaying} posMs=${st.positionMs} durMs=${st.durationMs} err=${st.errorMessage}")
                engine.togglePlayPause()
                kotlinx.coroutines.delay(300)
                println("[smoke]    after pause: isPlaying=${engine.state.value.isPlaying}")
            } finally {
                engine.close()
            }
        }
        println("[smoke] DONE")
    }
}
