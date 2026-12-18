package com.music.bitchord

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.smb.SmbConfig
import com.music.bitchord.data.webdav.WebDavConfig
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.ui.screens.SPOTIFY_BROWSE_ID
import com.music.bitchord.ui.screens.deviceFolderIcon
import com.music.bitchord.ui.screens.libraryLinkIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The Library page's rows (issue #2157: songs saved to the library had no way in). */
class LibraryLinksTest {

    private fun ids(
        signedIn: Boolean = false,
        cache: Boolean = false,
        webdav: Boolean = false,
        smb: Boolean = false,
        spotify: Boolean = false,
    ) = libraryLinkIds(signedIn, cache, webdav, smb, spotify)

    @Test
    fun signedInTheLibrarysSavedSongsLeadTheList() {
        assertEquals(
            listOf(YtMusicRepository.LIBRARY_SONGS, "local:downloads", "local:all"),
            ids(signedIn = true),
        )
    }

    @Test
    fun signedOutThereIsNoAccountLibraryToOpen() {
        assertEquals(listOf("local:downloads", "local:all"), ids(signedIn = false))
    }

    @Test
    fun theOptionalFoldersKeepTheirOrderAndConditions() {
        assertEquals(
            listOf(
                YtMusicRepository.LIBRARY_SONGS,
                "local:downloads",
                "local:all",
                CACHE_FOLDER_BROWSE_ID,
                WebDavConfig.BROWSE_ID,
                SmbConfig.BROWSE_ID,
                SPOTIFY_BROWSE_ID,
            ),
            ids(signedIn = true, cache = true, webdav = true, smb = true, spotify = true),
        )
    }

    @Test
    fun theSavedSongsPageHasAGlyphForItsPlaceholderCover() {
        assertNotNull(deviceFolderIcon(YtMusicRepository.LIBRARY_SONGS))
    }
}
