package com.music.bitchord.data

import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

class AlbumPlayCountsTest {
    private fun track(id: String, credit: String?, count: Long? = null) =
        Song(id, "Pop Sound", "Kim Petras", null, playCount = count, trackCreditsId = credit)

    @Test
    fun carriesCountsAcrossDifferentVideoIdsWithoutReplacingPlaybackIdentity() {
        val response = Json.parseToJsonElement(
            """
            {"musicResponsiveListItemRenderer": {
              "playlistItemData": {"videoId": "ifOuca8eQ2g"},
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Pop Sound"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Kim Petras"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"1.7M plays"}]}}}
              ],
              "menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{
                "navigationEndpoint":{"browseEndpoint":{"browseId":"MPTCcHKoRvB7iGY"}}
              }}]}}
            }}
            """,
        )
        val album = InnertubeParser.collectSongsDeep(response, albumCounts = true)
        val row = track("cHKoRvB7iGY", "MPTCcHKoRvB7iGY")
        assertEquals(listOf(row.copy(playCount = 1_700_000L)), listOf(row).withAlbumPlayCounts(album))
    }

    @Test
    fun directMatchesWinAndCannotDonateTheirCountsTwice() {
        val album = listOf(track("a", "MPTC1", 10L), track("b", "MPTC2", 20L))
        val rows = listOf(track("a", "MPTC2"), track("c", "MPTC1"))
        assertEquals(listOf(10L, null), rows.withAlbumPlayCounts(album).map { it.playCount })
    }

    @Test
    fun rejectsAmbiguousAndMissingCreditsOnEitherSide() {
        val album = listOf(
            track("a", "MPTC1", 10L), track("b", "MPTC1", 20L), track("c", "MPTC2", 30L), track("x", null, 40L),
        )
        val rows = listOf(track("d", "MPTC1"), track("e", "MPTC2"), track("f", "MPTC2"), track("g", null))
        assertEquals(rows, rows.withAlbumPlayCounts(album))
    }
}
