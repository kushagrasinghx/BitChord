package com.music.wavr.desktop

import androidx.compose.ui.graphics.Color
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.playback.QueueBuilder
import com.music.wavr.desktop.player.MpvDiscovery
import com.music.wavr.desktop.storage.DesktopConfigStore
import com.music.wavr.desktop.storage.DesktopSettings
import com.music.wavr.desktop.storage.LibrarySortOrder
import com.music.wavr.desktop.storage.LibraryStore
import com.music.wavr.desktop.storage.PersistedLibrary
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.storage.SavedPlaylist
import com.music.wavr.desktop.storage.StoredSong
import com.music.wavr.desktop.storage.WavrThemeMode
import com.music.wavr.desktop.theme.BoneColors
import com.music.wavr.desktop.theme.ObsidianColors
import com.music.wavr.desktop.theme.WavrColors
import com.music.wavr.desktop.ui.formatTimeMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopCoreTest {

    @Test
    fun themeTokensContainZeroPurpleOrViolet() {
        fun assertNoPurple(paletteName: String, palette: WavrColors) {
            val colors = listOf(
                "background" to palette.background,
                "backgroundElevated" to palette.backgroundElevated,
                "surface" to palette.surface,
                "surfaceElevated" to palette.surfaceElevated,
                "glassBackground" to palette.glassBackground,
                "glassBorder" to palette.glassBorder,
                "accent" to palette.accent,
                "accentBright" to palette.accentBright,
                "accentMuted" to palette.accentMuted,
                "onAccent" to palette.onAccent,
                "textPrimary" to palette.textPrimary,
                "textSecondary" to palette.textSecondary,
                "textTertiary" to palette.textTertiary,
                "divider" to palette.divider,
                "pillBackground" to palette.pillBackground,
                "pillActiveBackground" to palette.pillActiveBackground,
            )
            colors.forEach { (token, c) ->
                val hsv = FloatArray(3)
                rgbToHsv(c, hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                // Purple/violet hue band is ~245..320 degrees when saturated
                val isPurple = sat > 0.15f && hue in 245f..320f
                assertFalse("Token $paletteName.$token should never be purple/violet (hue=$hue, sat=$sat)", isPurple)
            }
        }

        assertNoPurple("Obsidian", ObsidianColors)
        assertNoPurple("Bone", BoneColors)
        assertTrue(ObsidianColors.isDark)
        assertFalse(BoneColors.isDark)
    }

    @Test
    fun libraryStorePersistsAndReloadsRoundTrip() {
        val tempDir = Files.createTempDirectory("wavr-test-store").toFile()
        try {
            val file = File(tempDir, "library.json")
            val store = LibraryStore(file)
            val track = StoredSong(
                videoId = "abc12345678",
                title = "Champagne Wave",
                artist = "wavr artist",
                durationText = "3:42",
            )
            val initial = PersistedLibrary(
                settings = DesktopSettings(
                    theme = WavrThemeMode.BONE,
                    audioQualityKbps = 256,
                    libraryGridColumns = 6,
                    librarySortOrder = LibrarySortOrder.ARTIST,
                ),
                savedAlbums = listOf(
                    SavedAlbum(
                        id = "MPREb_test",
                        title = "Rock And Roll Night Club",
                        artist = "Mac DeMarco",
                        year = "2012",
                        trackCount = 10,
                        tracks = listOf(track),
                    ),
                ),
                savedPlaylists = listOf(
                    SavedPlaylist(
                        id = "pl-1",
                        name = "Late Night",
                        source = "spotify",
                        tracks = listOf(track),
                    ),
                ),
                likedSongs = listOf(track),
                history = listOf(track),
            )
            store.save(initial)
            val reloaded = store.load()
            assertEquals(WavrThemeMode.BONE, reloaded.settings.theme)
            assertEquals(256, reloaded.settings.audioQualityKbps)
            assertEquals(6, reloaded.settings.libraryGridColumns)
            assertEquals(LibrarySortOrder.ARTIST, reloaded.settings.librarySortOrder)
            assertEquals(1, reloaded.savedAlbums.size)
            assertEquals("Rock And Roll Night Club", reloaded.savedAlbums.first().title)
            assertEquals(1, reloaded.savedPlaylists.size)
            assertEquals("spotify", reloaded.savedPlaylists.first().source)
            assertEquals(1, reloaded.likedSongs.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun configStorePersistsInnerTubeXCache() {
        val tempDir = Files.createTempDirectory("wavr-test-cfg").toFile()
        try {
            val cfgFile = File(tempDir, "innertubex.properties")
            val store = DesktopConfigStore(cfgFile)
            store.putString("player_hash", "deadbeef")
            store.putLong("fetched_at", 1733500000L)

            val reloaded = DesktopConfigStore(cfgFile)
            assertEquals("deadbeef", reloaded.getString("player_hash"))
            assertEquals(1733500000L, reloaded.getLong("fetched_at"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sharedSpotifyImporterAndQueueBuilderWorkOnJvmDesktop() {
        val id = SpotifyImporter.extractPlaylistId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=12345")
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", id)

        val existing = listOf(Song("v1", "Track One", "Artist A", null))
        val candidates = listOf(
            Song("v1_dup", "Track One (Official Video)", "Artist A", null, isVideo = true),
            Song("v2", "Track Two", "Artist B", null),
            Song("v3", "Track Three", "Artist C", null),
        )
        val extended = QueueBuilder.extend(existing, candidates, limit = 5)
        assertEquals(2, extended.size)
        assertEquals("v2", extended[0].videoId)
        assertEquals("v3", extended[1].videoId)
    }

    @Test
    fun mpvDiscoveryReturnsValidStatusAndTimeFormatting() {
        val status = MpvDiscovery.discover("/nonexistent/path/mpv-nope")
        assertNotNull(status.installHint)
        assertTrue(status.installHint.isNotBlank())
        assertEquals("0:00", formatTimeMs(0L))
        assertEquals("3:10", formatTimeMs(190_000L))
    }

    private fun rgbToHsv(color: Color, out: FloatArray) {
        val r = color.red
        val g = color.green
        val b = color.blue
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val h = when {
            delta == 0f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (max == 0f) 0f else delta / max
        out[0] = h
        out[1] = s
        out[2] = max
    }
}
