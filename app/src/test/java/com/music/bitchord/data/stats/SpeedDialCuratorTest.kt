package com.music.bitchord.data.stats

import com.music.bitchord.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedDialCuratorTest {

    private fun candidate(
        key: String,
        kind: SpeedDialKind,
        lifetimePlays: Int,
        recentPlays: Int = 0,
    ) = SpeedDialCandidate(
        key = key,
        kind = kind,
        item = ShelfItem(key, "", null, key.takeIf { kind == SpeedDialKind.SONG }, key.takeUnless { kind == SpeedDialKind.SONG }),
        lifetimeMs = lifetimePlays * 60_000L,
        lifetimePlays = lifetimePlays,
        recentMs = recentPlays * 60_000L,
        recentPlays = recentPlays,
    )

    @Test
    fun recentListeningCanOutrankAnAllTimeFavorite() {
        val curated = SpeedDialCurator.curateCandidates(
            listOf(
                candidate("old-favorite", SpeedDialKind.SONG, lifetimePlays = 500),
                candidate("current-favorite", SpeedDialKind.SONG, lifetimePlays = 8, recentPlays = 8),
            ),
        )

        assertEquals("current-favorite", curated.first().title)
    }

    @Test
    fun gridIsCappedAtTwentySevenAndDiversifiesItemTypes() {
        val candidates = buildList {
            repeat(35) { add(candidate("song-$it", SpeedDialKind.SONG, 10, 10)) }
            repeat(10) { add(candidate("album-$it", SpeedDialKind.ALBUM, 10, 10)) }
            repeat(10) { add(candidate("playlist-$it", SpeedDialKind.PLAYLIST, 10, 10)) }
            repeat(10) { add(candidate("artist-$it", SpeedDialKind.ARTIST, 10, 10)) }
        }

        val curated = SpeedDialCurator.curateCandidates(candidates)
        val counts = curated.groupingBy { item ->
            when {
                item.videoId != null -> SpeedDialKind.SONG
                item.browseId?.startsWith("playlist-") == true -> SpeedDialKind.PLAYLIST
                item.browseId?.startsWith("album-") == true -> SpeedDialKind.ALBUM
                else -> SpeedDialKind.ARTIST
            }
        }.eachCount()

        assertEquals(27, curated.size)
        assertTrue((counts[SpeedDialKind.SONG] ?: 0) <= 16)
        assertTrue((counts[SpeedDialKind.ALBUM] ?: 0) <= 5)
        assertTrue((counts[SpeedDialKind.PLAYLIST] ?: 0) <= 4)
        assertTrue((counts[SpeedDialKind.ARTIST] ?: 0) <= 2)
    }

    @Test
    fun songHeavyHistoryDoesNotExceedTheSongLimit() {
        val candidates = List(40) {
            candidate("song-$it", SpeedDialKind.SONG, lifetimePlays = 10, recentPlays = 10)
        }

        val curated = SpeedDialCurator.curateCandidates(candidates)

        assertEquals(SpeedDialKind.SONG.limit, curated.size)
    }
}
