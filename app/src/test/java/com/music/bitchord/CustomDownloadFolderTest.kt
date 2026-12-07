package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomDownloadFolderTest {

    @Test
    fun `formats primary volume document id`() {
        assertEquals("Download", DownloadStore.formatTreeDocumentIdLabel("primary:Download"))
        assertEquals("Music/BitChord", DownloadStore.formatTreeDocumentIdLabel("primary:Music/BitChord"))
        assertEquals("Internal storage", DownloadStore.formatTreeDocumentIdLabel("primary:"))
    }

    @Test
    fun `formats removable sd or usb volume document id`() {
        assertEquals("ABCD-1234/Music", DownloadStore.formatTreeDocumentIdLabel("ABCD-1234:Music"))
        assertEquals("ABCD-1234", DownloadStore.formatTreeDocumentIdLabel("ABCD-1234:"))
    }

    @Test
    fun `handles blank or bare document id`() {
        assertEquals("Custom folder", DownloadStore.formatTreeDocumentIdLabel(""))
        assertEquals("Downloads", DownloadStore.formatTreeDocumentIdLabel("Downloads"))
    }
}
