package com.music.wavr.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.player.MpvStatus
import com.music.wavr.desktop.state.LibrarySegment
import com.music.wavr.desktop.state.LyricsUiState
import com.music.wavr.desktop.state.WavrTab
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.storage.DesktopSettings
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.storage.WavrThemeMode
import com.music.wavr.desktop.ui.WavrDesktopRoot
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders verified offscreen Compose Desktop preview PNGs via [ImageComposeScene] so
 * Obsidian Home Coverflow, Bone Library Album Grid, Obsidian Album Grid, and Now Playing +
 * Word-Synced Lyrics can be visually inspected even on headless Linux CI/boxes.
 */
object PreviewRenderer {
    fun renderAll(outDir: File, coverDir: File?) {
        com.music.wavr.desktop.player.DesktopPlayerHost.install()
        outDir.mkdirs()

        fun coverUri(index: Int): String? {
            if (coverDir == null) return null
            val f = File(coverDir, "cover_%02d.png".format(index))
            return if (f.isFile) f.toURI().toString() else null
        }

        val albums = listOf(
            SavedAlbum("alb-1", "Between Dusk & Dawn", "Nikhil Rao", "2025", 11, coverUri(1)),
            SavedAlbum("alb-2", "Solar Horizon", "Kaelen Voss", "2024", 9, coverUri(2)),
            SavedAlbum("alb-3", "Echoes in Mono", "Sora Takahashi", "2023", 12, coverUri(3)),
            SavedAlbum("alb-4", "Rock And Roll Night Club", "Mac DeMarco", "2012", 10, coverUri(4)),
            SavedAlbum("alb-5", "Golden Hour Pressings", "Aarav Mehta", "2025", 14, coverUri(5)),
            SavedAlbum("alb-6", "Midnight Tape Loops", "Lina Moreau", "2024", 8, coverUri(6)),
            SavedAlbum("alb-7", "Chrome & Velvet", "Daft Collective", "2021", 13, coverUri(7)),
            SavedAlbum("alb-8", "Analog Sunsets", "Tame Drift", "2022", 10, coverUri(8)),
            SavedAlbum("alb-9", "After Hours Sessions", "Abel Noir", "2023", 16, coverUri(9)),
            SavedAlbum("alb-10", "Paper Lanterns", "Meera Sen", "2025", 9, coverUri(10)),
            SavedAlbum("alb-11", "Velvet Static", "Julian Cole", "2024", 11, coverUri(11)),
            SavedAlbum("alb-12", "Coastline FM", "Pacific Echo", "2022", 12, coverUri(12)),
            SavedAlbum("alb-13", "Champagne Vinyl", "Rhea Kapoor", "2026", 10, coverUri(13)),
            SavedAlbum("alb-14", "Nocturne IV", "Oskar Lind", "2023", 7, coverUri(14)),
            SavedAlbum("alb-15", "Desert Mirage", "Zayn Al-Mansoor", "2025", 11, coverUri(15)),
        )

        val ranked = listOf(
            ShelfItem("Rock And Roll Night Club", "Mac DeMarco", coverUri(4), "vid1", null),
            ShelfItem("After Hours Sessions", "Abel Noir", coverUri(9), "vid2", null),
            ShelfItem("Golden Hour Pressings", "Aarav Mehta", coverUri(5), "vid3", null),
            ShelfItem("Between Dusk & Dawn", "Nikhil Rao", coverUri(1), "vid4", null),
            ShelfItem("Solar Horizon", "Kaelen Voss", coverUri(2), "vid5", null),
            ShelfItem("Champagne Vinyl", "Rhea Kapoor", coverUri(13), "vid6", null),
        )

        val shelves = listOf(
            HomeShelf(
                title = "Best Songs for 2026",
                subtitle = "Exclusive Playlist",
                items = listOf(
                    ShelfItem("Late Night Champagne", "wavr Editorial · 34 tracks", coverUri(5), null, "PL1"),
                    ShelfItem("Obsidian Acoustics", "wavr Editorial · 28 tracks", coverUri(3), null, "PL2"),
                    ShelfItem("Warm Analog Sundays", "wavr Editorial · 40 tracks", coverUri(8), null, "PL3"),
                ),
            ),
        )

        val sampleTrack = Song(
            videoId = "demo-track-1",
            title = "Rock And Roll Night Club",
            artist = "Mac DeMarco",
            albumName = "Rock And Roll Night Club",
            thumbnailUrl = coverUri(4),
            durationText = "3:10",
        )

        val samplePlayback = DesktopPlaybackState(
            currentTrack = sampleTrack,
            queue = listOf(sampleTrack),
            queueIndex = 0,
            isPlaying = true,
            positionMs = 47_600L,
            durationMs = 190_000L,
            volume = 82,
            mpvStatus = MpvStatus(true, "/usr/bin/mpv", "mpv 0.38", "Ready"),
        )

        val position = PlaybackPosition().apply {
            report(47_600L, System.nanoTime(), isPlaying = false)
        }

        val sampleLyrics = listOf(
            LyricLine(
                timeMs = 34_000L,
                text = "Turn down the city lights tonight",
                words = listOf(
                    LyricWord(34_000L, 34_800L, "Turn"),
                    LyricWord(34_800L, 35_600L, "down"),
                    LyricWord(35_600L, 36_100L, "the"),
                    LyricWord(36_100L, 37_200L, "city"),
                    LyricWord(37_200L, 38_300L, "lights"),
                    LyricWord(38_300L, 39_500L, "tonight"),
                ),
                sungUntilMs = 39_500L,
            ),
            LyricLine(
                timeMs = 40_000L,
                text = "Warm vinyl spinning slow and bright",
                words = listOf(
                    LyricWord(40_000L, 40_900L, "Warm"),
                    LyricWord(40_900L, 42_000L, "vinyl"),
                    LyricWord(42_000L, 43_200L, "spinning"),
                    LyricWord(43_200L, 44_000L, "slow"),
                    LyricWord(44_000L, 44_400L, "and"),
                    LyricWord(44_400L, 45_200L, "bright"),
                ),
                sungUntilMs = 45_200L,
            ),
            LyricLine(
                timeMs = 45_500L,
                text = "Every wave follows your voice in the dark",
                words = listOf(
                    LyricWord(45_500L, 46_200L, "Every"),
                    LyricWord(46_200L, 47_000L, "wave"),
                    LyricWord(47_000L, 47_900L, "follows"),
                    LyricWord(47_900L, 48_400L, "your"),
                    LyricWord(48_400L, 49_200L, "voice"),
                    LyricWord(49_200L, 49_600L, "in"),
                    LyricWord(49_600L, 50_000L, "the"),
                    LyricWord(50_000L, 50_800L, "dark"),
                ),
                sungUntilMs = 50_800L,
            ),
            LyricLine(
                timeMs = 51_200L,
                text = "Gold champagne glass catching every spark",
                words = listOf(
                    LyricWord(51_200L, 52_000L, "Gold"),
                    LyricWord(52_000L, 53_200L, "champagne"),
                    LyricWord(53_200L, 54_000L, "glass"),
                    LyricWord(54_000L, 55_000L, "catching"),
                    LyricWord(55_000L, 55_800L, "every"),
                    LyricWord(55_800L, 56_800L, "spark"),
                ),
                sungUntilMs = 56_800L,
            ),
            LyricLine(
                timeMs = 57_200L,
                text = "Stay on the rhythm until morning arrives",
                words = listOf(
                    LyricWord(57_200L, 58_000L, "Stay"),
                    LyricWord(58_000L, 58_500L, "on"),
                    LyricWord(58_500L, 58_900L, "the"),
                    LyricWord(58_900L, 60_000L, "rhythm"),
                    LyricWord(60_000L, 60_900L, "until"),
                    LyricWord(60_900L, 61_800L, "morning"),
                    LyricWord(61_800L, 62_500L, "arrives"),
                ),
                sungUntilMs = 62_500L,
            ),
        )

        // 1. Obsidian Dark Theme — Home Fanned Coverflow Carousel + Ranked Cards + Glass Bar
        renderOne(
            outFile = File(outDir, "wavr-desktop-preview-obsidian-home.png"),
            ui = WavrUiState(
                activeTab = WavrTab.HOME,
                settings = DesktopSettings(theme = WavrThemeMode.OBSIDIAN),
                savedAlbums = albums,
                coverflowAlbums = albums,
                activeCoverflowIndex = 3,
                rankedItems = ranked,
                homeShelves = shelves,
            ),
            playback = samplePlayback,
            position = position,
        )

        // 2. Bone Light Theme — Library Tight Album Art Grid (Screenshots 1 & 4 style!)
        renderOne(
            outFile = File(outDir, "wavr-desktop-preview-bone-library.png"),
            ui = WavrUiState(
                activeTab = WavrTab.LIBRARY,
                librarySegment = LibrarySegment.ALBUMS,
                settings = DesktopSettings(theme = WavrThemeMode.BONE, libraryGridColumns = 5),
                savedAlbums = albums,
                coverflowAlbums = albums,
            ),
            playback = samplePlayback,
            position = position,
        )

        // 3. Obsidian Dark Theme — Library Tight Album Art Grid
        renderOne(
            outFile = File(outDir, "wavr-desktop-preview-obsidian-library.png"),
            ui = WavrUiState(
                activeTab = WavrTab.LIBRARY,
                librarySegment = LibrarySegment.ALBUMS,
                settings = DesktopSettings(theme = WavrThemeMode.OBSIDIAN, libraryGridColumns = 5),
                savedAlbums = albums,
                coverflowAlbums = albums,
            ),
            playback = samplePlayback,
            position = position,
        )

        // 4. Now Playing + Word-Synced Lyrics view
        renderOne(
            outFile = File(outDir, "wavr-desktop-preview-now-playing-lyrics.png"),
            ui = WavrUiState(
                activeTab = WavrTab.HOME,
                settings = DesktopSettings(theme = WavrThemeMode.OBSIDIAN),
                savedAlbums = albums,
                coverflowAlbums = albums,
                activeCoverflowIndex = 3,
                showNowPlaying = true,
                lyrics = LyricsUiState(
                    trackId = sampleTrack.videoId,
                    loading = false,
                    lines = sampleLyrics,
                    source = LyricsSource.BETTER_LYRICS,
                ),
            ),
            playback = samplePlayback,
            position = position,
        )
    }

    private fun renderOne(
        outFile: File,
        ui: WavrUiState,
        playback: DesktopPlaybackState,
        position: PlaybackPosition,
    ) {
        val scene = ImageComposeScene(
            width = 1440,
            height = 900,
            density = Density(1.25f),
        ) {
            WavrDesktopRoot(
                ui = ui,
                playback = playback,
                playbackPosition = position,
                useHazeBlur = false,
            )
        }
        try {
            val img = scene.render(0L)
            val data = img.encodeToData(EncodedImageFormat.PNG)
                ?: error("Failed to encode PNG for ${outFile.name}")
            outFile.writeBytes(data.bytes)
            println("Rendered preview: ${outFile.absolutePath} (${outFile.length()} bytes)")
        } finally {
            scene.close()
        }
    }
}
