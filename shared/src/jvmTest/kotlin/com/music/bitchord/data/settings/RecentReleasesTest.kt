package com.music.bitchord.data.settings

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecentReleasesTest {
    private fun song(
        id: String?,
        type: PlaybackSourceType? = PlaybackSourceType.BROWSE,
        tier: QueueTier = QueueTier.CONTEXT,
    ) = Song(
        videoId = "v",
        title = "t",
        artist = "a",
        thumbnailUrl = null,
        queueTier = tier,
        playbackSourceType = type,
        playbackSourceId = id,
    )

    @Test fun albumsAndPlaylistsCount() {
        listOf("MPREb_album", "VLPL123", "VLLM", "local:playlist:abc").forEach {
            assertEquals(it, RecentReleases.releaseOf(song(it)))
        }
    }

    @Test fun artistsFoldersAndSearchesDoNot() {
        listOf("UCartist", "local:all", "local:downloads", "addons:search", "", null).forEach {
            assertNull(RecentReleases.releaseOf(song(it)))
        }
    }

    @Test fun onlyTheReleasesOwnRowsCount() {
        assertNull(RecentReleases.releaseOf(song("VLPL123", tier = QueueTier.AUTOPLAY)))
        assertNull(RecentReleases.releaseOf(song("VLPL123", tier = QueueTier.USER_QUEUE)))
        assertNull(RecentReleases.releaseOf(song("VLPL123", type = PlaybackSourceType.HOME)))
    }

    @Test fun playingMovesToTheFrontWithoutRepeating() {
        assertEquals(listOf("c", "a", "b"), RecentReleases.played(listOf("a", "b", "c"), "c"))
        assertEquals(listOf("a", "b"), RecentReleases.played(listOf("a", "b"), "a"))
        assertEquals(listOf("a"), RecentReleases.played(emptyList(), "a"))
    }

    @Test fun theOldestIsDroppedAtTheCap() {
        val full = List(RecentReleases.MAX) { "id$it" }
        val updated = RecentReleases.played(full, "new")
        assertEquals(RecentReleases.MAX, updated.size)
        assertEquals("new", updated.first())
        assertEquals("id${RecentReleases.MAX - 2}", updated.last())
    }
}
