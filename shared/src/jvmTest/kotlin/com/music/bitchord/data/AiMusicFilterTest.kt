package com.music.bitchord.data

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AiMusicFilterTest {

    @BeforeTest
    fun reset() {
        AiMusicFilter.setEnabled(false)
        AiMusicFilter.setDataset(emptySet(), emptySet(), null, 0)
        AiMusicFilter.setUserBlocked(emptyList())
    }

    @AfterTest
    fun clear() = reset()

    private fun song(
        artist: String,
        artistId: String? = null,
        artists: List<ArtistRef> = emptyList(),
        localUri: String? = null,
    ) = Song(
        videoId = "video-${artist.hashCode()}",
        title = "A song",
        artist = artist,
        thumbnailUrl = null,
        artistId = artistId,
        artists = artists,
        localUri = localUri,
    )

    private fun item(
        title: String,
        subtitle: String = "Artist",
        videoId: String? = null,
        browseId: String? = null,
    ) = ShelfItem(
        title = title,
        subtitle = subtitle,
        thumbnailUrl = null,
        videoId = videoId,
        browseId = browseId,
    )

    @Test
    fun `disabled with no personal blocks returns the same list`() {
        val songs = listOf(song("Suno"))
        assertSame(songs, AiMusicFilter.filterSongs(songs))
    }

    @Test
    fun `a disabled community list does not filter even when installed`() {
        val parsed = AiMusicBlocklistFormat.parse("@suno_ai")
        AiMusicFilter.setDataset(parsed.handles, parsed.channelIds, null, parsed.size)
        AiMusicFilter.setEnabled(false)
        val songs = listOf(song("Suno AI"))
        assertSame(songs, AiMusicFilter.filterSongs(songs))
    }

    @Test
    fun `community handles match display names with separators folded`() {
        val parsed = AiMusicBlocklistFormat.parse(
            """
            ! Last Modified: 2026-07-19
            @suno_ai
            @tylerthecreator
            """.trimIndent(),
        )
        AiMusicFilter.setDataset(parsed.handles, parsed.channelIds, parsed.updated, parsed.size)
        AiMusicFilter.setEnabled(true)

        assertTrue(AiMusicFilter.blocks(song("Suno AI")))
        assertTrue(AiMusicFilter.blocks(song("Suno_AI")))
        assertTrue(AiMusicFilter.blocks(song("Tyler, The Creator")))
        // Exact folded names only: a listed Suno must not take Sunofficial.
        assertFalse(AiMusicFilter.blocks(song("Sunofficial")))
        assertFalse(AiMusicFilter.blocks(song("Tyler")))
    }

    @Test
    fun `community channel ids match exactly`() {
        val parsed = AiMusicBlocklistFormat.parse("UC_suno\n")
        AiMusicFilter.setDataset(parsed.handles, parsed.channelIds, null, parsed.size)
        AiMusicFilter.setEnabled(true)

        assertTrue(AiMusicFilter.blocks(song("Whatever the channel is called", artistId = "UC_suno")))
        assertFalse(AiMusicFilter.blocks(song("Whatever the channel is called", artistId = "UC_other")))
    }

    @Test
    fun `a second credited artist is enough to hide the track`() {
        AiMusicFilter.setUserBlocked(listOf(BlockedArtist("Ghostwriter")))
        val track = song(
            artist = "Real Artist, Ghostwriter",
            artists = listOf(
                ArtistRef("Real Artist", "UC_REAL"),
                ArtistRef("Ghostwriter", "UC_GHOST"),
            ),
        )
        assertTrue(AiMusicFilter.blocks(track))
    }

    @Test
    fun `personal blocks apply while the community list is off`() {
        AiMusicFilter.setUserBlocked(listOf(BlockedArtist("Suno")))
        AiMusicFilter.setEnabled(false)

        assertTrue(AiMusicFilter.blocks(song("SUNO")))
        assertFalse(AiMusicFilter.blocks(song("Suno AI")))
    }

    @Test
    fun `a personal block with a channel id is decided by the id`() {
        AiMusicFilter.setUserBlocked(listOf(BlockedArtist("Suno", "UC_SUNO")))

        assertTrue(AiMusicFilter.blocks(song("Someone Else", artistId = "UC_SUNO")))
        assertFalse(AiMusicFilter.blocks(song("Suno", artistId = "UC_OTHER")))
    }

    @Test
    fun `local files are never hidden`() {
        AiMusicFilter.setUserBlocked(listOf(BlockedArtist("Suno")))
        assertFalse(AiMusicFilter.blocks(song("Suno", localUri = "file:///music/suno.flac")))
    }

    @Test
    fun `home shelves lose blocked cards but history-like shelves are untouched`() {
        AiMusicFilter.setUserBlocked(listOf(BlockedArtist("Suno")))
        val blockedArtist = item("Suno", browseId = "UC_SUNO")
        val blockedTrack = item("Generated", "Suno • Track", videoId = "vid")
        val keptArtist = item("Real", browseId = "UC_REAL")
        val history = HomeShelf("Listen again", listOf(blockedArtist, blockedTrack))

        val mixed = HomeShelf("Made for you", listOf(blockedArtist, keptArtist))
        val onlyBlocked = HomeShelf("New releases", listOf(blockedTrack))
        val shelves = AiMusicFilter.filterShelves(listOf(mixed, onlyBlocked, history))

        assertEquals(listOf("Made for you", "Listen again"), shelves.map { it.title })
        assertEquals(listOf("Real"), shelves[0].items.map { it.title })
        assertEquals(listOf("Suno", "Generated"), shelves[1].items.map { it.title })
    }

    @Test
    fun `the parser reads metadata, folds handles, and ignores junk`() {
        val parsed = AiMusicBlocklistFormat.parse(
            """
            ! AI Block Community Blocklist
            ! Last Modified: 2026-07-19
            ! Total Channels: 3
            !
            @suno_ai
            @Suno_AI
            UCabc123
            this is not an entry
            """.trimIndent(),
        )

        assertEquals(setOf("suno ai"), parsed.handles)
        assertEquals(setOf("UCabc123"), parsed.channelIds)
        assertEquals("2026-07-19", parsed.updated)
        assertEquals(3, parsed.declaredCount)
        assertEquals(2, parsed.size)
    }
}
