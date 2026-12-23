package com.music.bitchord

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkSettingsRegressionTest {
    @Test
    fun detailArtworkDoesNotDependOnMainPlayerAnimatedOnlyMode() {
        val detail = File("src/main/java/com/music/bitchord/ui/screens/DetailScreen.kt").readText()
        assertFalse(detail.contains("extendAnimatedArtwork"))
        assertTrue(detail.contains("fullBleedArtwork && maxWidth <= maxHeight * FULL_BLEED_MAX_HEIGHT"))
    }

    @Test
    fun detailArtworkSettingRemainsEnabledInAnimatedOnlyMode() {
        val settings = File("src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt").readText()
        val detailRow = settings.substringAfter("val fullScreenDetailCoverTitle")
            .substringBefore("val extendAnimatedArtworkTitle")
        assertFalse(detailRow.contains("extendAnimatedArtwork"))
        assertTrue(detailRow.contains("AppSettings::setFullBleedDetailArtwork"))
    }

    @Test
    fun animatedOnlyDisablesBothArtworkControlsAndShowsWarning() {
        val settings = File("src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt").readText()
        val artworkRows = settings.substringAfter("val artwork by AppSettings.autoMixArtwork")
            .substringBefore("// Karaoke is opt-in")
        assertTrue(artworkRows.contains("checked = artwork.artTransition"))
        assertTrue(artworkRows.contains("checked = artwork.miniPlayerTransition"))
        assertTrue(artworkRows.contains("R.string.automix_animated_artwork_warning"))
        assertTrue(artworkRows.split("enabled = !bitPerfectReady && !extendAnimatedArtwork").size == 3)
    }
}
