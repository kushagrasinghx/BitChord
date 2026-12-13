package com.music.bitchord.download

import com.music.bitchord.data.settings.DownloadQuality
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQualityUpgradeTest {

    @Test
    fun `needsQualityUpgrade detects lossy tracks eligible for lossless or high upgrade`() {
        val saved = mapOf(
            "opus128" to "file:///downloads/a.webm",
            "aac256" to "file:///downloads/b.m4a",
            "flac" to "file:///downloads/c.flac",
        )
        val meta = mapOf(
            "opus128" to SavedSongMetadata("opus128", "A", "Artist", uri = saved["opus128"]!!, downloadFormat = "128 kbps Opus"),
            "aac256" to SavedSongMetadata("aac256", "B", "Artist", uri = saved["aac256"]!!, downloadFormat = "256 kbps AAC"),
            "flac" to SavedSongMetadata("flac", "C", "Artist", uri = saved["flac"]!!, downloadFormat = "FLAC"),
        )

        assertTrue(Downloads.needsQualityUpgrade("opus128", saved, meta, DownloadQuality.LOSSLESS))
        assertTrue(Downloads.needsQualityUpgrade("aac256", saved, meta, DownloadQuality.LOSSLESS))
        assertFalse(Downloads.needsQualityUpgrade("flac", saved, meta, DownloadQuality.LOSSLESS))
        assertFalse(Downloads.needsQualityUpgrade("missing", saved, meta, DownloadQuality.LOSSLESS))

        assertTrue(Downloads.needsQualityUpgrade("opus128", saved, meta, DownloadQuality.HIGH))
        assertFalse(Downloads.needsQualityUpgrade("aac256", saved, meta, DownloadQuality.HIGH))
        assertFalse(Downloads.needsQualityUpgrade("opus128", saved, meta, DownloadQuality.STANDARD))
    }
}
