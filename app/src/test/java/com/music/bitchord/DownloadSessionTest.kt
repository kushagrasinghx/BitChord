package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.download.DownloadProgress
import com.music.bitchord.download.DownloadSession
import com.music.bitchord.download.DownloadTarget
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedCollection
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The two things about a download that are remembered rather than observed: what
 * release a batch was, and whether the user has been told how it went.
 *
 * Both are worth pinning because both fail silently. A release that isn't
 * recorded doesn't throw — it just arrives in the Downloads folder as forty
 * unrelated rows, which is exactly what it looked like before any of this
 * existed. And a visibility rule that is off by one visit is either an indicator
 * that can't be dismissed or one that was never seen, and neither is visible
 * from the code: the whole point of the rule is that it holds while nobody is
 * looking.
 */
class DownloadSessionTest {

    private fun song(id: String, title: String = id, artist: String = "Artist") =
        Song(videoId = id, title = title, artist = artist, thumbnailUrl = null)

    /** As a downloaded track comes back off the Downloads page: with a file. */
    private fun onDisk(id: String, album: String? = null) = song(id).copy(
        albumName = album,
        localUri = "content://media/external/audio/media/$id",
    )

    @Before
    fun reset() = clearState()

    @After
    fun tearDown() = clearState()

    /**
     * Both of these are process-wide singletons by design — the queue outlives
     * every screen that can look at it — so a test that leaves anything behind
     * is a test that breaks the next one.
     */
    private fun clearState() {
        DownloadSession.clear()
        Downloads.collections.value.keys.toList().forEach(Downloads::forgetCollection)
    }

    // ---- Whether the indicator is up ---------------------------------------

    @Test
    fun `nothing asked for means no indicator at all`() {
        assertFalse(DownloadSession.state.value.visible)
    }

    @Test
    fun `an indicator survives the batch finishing, and goes on being seen`() {
        DownloadSession.queued(song("a"))
        assertTrue(DownloadSession.state.value.visible)

        DownloadSession.done("a")
        // The whole reason this class exists: a download is started and walked
        // away from, so the moment it finishes is the moment nobody is watching.
        // An indicator that goes with it was never there for the person it was
        // for.
        assertTrue(DownloadSession.state.value.visible)
        assertFalse(DownloadSession.state.value.busy)

        DownloadSession.markSeen()
        assertFalse(DownloadSession.state.value.visible)
    }

    @Test
    fun `looking in halfway through does not sign the batch off`() {
        DownloadSession.queued(song("a"))
        DownloadSession.queued(song("b"))
        DownloadSession.done("a")

        // Opened while "b" is still going: this is checking in, not confirming
        // an outcome, because the outcome hasn't happened yet.
        DownloadSession.markSeen()
        assertTrue(DownloadSession.state.value.visible)

        DownloadSession.done("b")
        assertTrue(DownloadSession.state.value.visible)

        DownloadSession.markSeen()
        assertFalse(DownloadSession.state.value.visible)
    }

    @Test
    fun `a new batch after a seen one brings the indicator back`() {
        DownloadSession.queued(song("a"))
        DownloadSession.done("a")
        DownloadSession.markSeen()
        assertFalse(DownloadSession.state.value.visible)

        DownloadSession.queued(song("b"))
        assertTrue(DownloadSession.state.value.visible)
    }

    @Test
    fun `a failure is something to be told about, not something to hide`() {
        DownloadSession.queued(song("a"))
        DownloadSession.failed("a", "Download failed — check your connection")

        val state = DownloadSession.state.value
        assertTrue(state.visible)
        assertFalse(state.busy)
        assertEquals(1, state.failed)
    }

    @Test
    fun `cancelling the only download leaves nothing to report`() {
        DownloadSession.queued(song("a"))
        DownloadSession.forget("a")
        assertFalse(DownloadSession.state.value.visible)
    }

    /**
     * A retry is the same errand, not a second one. Two rows for one song would
     * put a failure on screen next to its own retry, and the count under the
     * heading would claim more tracks were asked for than were.
     */
    @Test
    fun `re-asking for a failed track replaces its row rather than adding one`() {
        DownloadSession.queued(song("a"))
        DownloadSession.failed("a", "nope")
        DownloadSession.queued(song("a"))

        val state = DownloadSession.state.value
        assertEquals(1, state.items.size)
        assertEquals(DownloadProgress.Queued, state.items.single().progress)
        assertEquals(0, state.failed)
    }

    // ---- How far through it is ---------------------------------------------

    @Test
    fun `progress counts settled tracks whole, however they settled`() {
        DownloadSession.queued(song("a"))
        DownloadSession.queued(song("b"))
        DownloadSession.queued(song("c"))
        DownloadSession.queued(song("d"))

        assertEquals(0f, DownloadSession.state.value.fraction, 0.001f)

        DownloadSession.done("a")
        // A failure is not progress, but it is finished — a bar that can never
        // fill because one track died reads as a download still going.
        DownloadSession.failed("b", "nope")
        DownloadSession.running("c", 0.5f)

        assertEquals(0.625f, DownloadSession.state.value.fraction, 0.001f)
    }

    @Test
    fun `the catalogue swap corrects the row rather than adding another`() {
        DownloadSession.queued(song("vid", title = "Kesariya (Official Video)"))
        DownloadSession.retitle("vid", song("audio", title = "Kesariya"))

        val item = DownloadSession.state.value.items.single()
        // Keyed by what was tapped, titled by what is being fetched.
        assertEquals("vid", item.videoId)
        assertEquals("Kesariya", item.song.title)
    }

    // ---- What a batch was --------------------------------------------------

    @Test
    fun `a playlist is grouped by what was tapped, not by any tag on its tracks`() {
        val target = DownloadTarget(
            id = "VLPL123",
            title = "Late night drive",
            thumbnailUrl = "https://example/cover.jpg",
            playlist = true,
        )
        // A playlist's tracks are off different releases, and two of these name
        // no release at all — which is why the tag grouping the Albums tab used
        // to do on its own could never put this back together.
        val tracks = listOf(onDisk("a", album = "One"), onDisk("b"), onDisk("c"))
        Downloads.rememberCollection(target, tracks)

        val found = Downloads.collectionsAmong(tracks).single()
        assertEquals("Late night drive", found.title)
        assertTrue(found.playlist)
        assertEquals("https://example/cover.jpg", found.thumbnailUrl)
        assertEquals(listOf("a", "b", "c"), found.songs.map { it.videoId })
    }

    /**
     * The record is a claim about a folder the user manages themselves, and the
     * page is the only thing that has actually looked at the disk — so a release
     * is worth exactly the tracks that came back, and one with none left is not
     * worth a row.
     */
    @Test
    fun `a release is only drawn for the files that are still there`() {
        val target = DownloadTarget(id = "MPREb1", title = "Motion", subtitle = "Calvin Harris")
        Downloads.rememberCollection(target, listOf(onDisk("a"), onDisk("b"), onDisk("c")))

        val survivors = listOf(onDisk("a"), onDisk("c"))
        val found = Downloads.collectionsAmong(survivors).single()
        assertEquals(listOf("a", "c"), found.songs.map { it.videoId })

        assertTrue(Downloads.collectionsAmong(listOf(onDisk("z"))).isEmpty())
    }

    /** Downloading the same release twice is one entry, not two near-copies. */
    @Test
    fun `re-downloading a release merges into the entry already there`() {
        val target = DownloadTarget(id = "MPREb1", title = "Motion")
        Downloads.rememberCollection(target, listOf(onDisk("a"), onDisk("b")))
        // The second ask is a page that had since loaded a continuation.
        Downloads.rememberCollection(target, listOf(onDisk("a"), onDisk("b"), onDisk("c")))

        val all = listOf(onDisk("a"), onDisk("b"), onDisk("c"))
        val found = Downloads.collectionsAmong(all)
        assertEquals(1, found.size)
        assertEquals(listOf("a", "b", "c"), found.single().songs.map { it.videoId })
    }

    @Test
    fun `a cached collection cover is retained when the release is downloaded again`() {
        val target = DownloadTarget(
            id = "VLPL1",
            title = "Late night drive",
            thumbnailUrl = "https://example/cover.jpg",
            playlist = true,
        )
        Downloads.rememberCollection(target, listOf(onDisk("a")))
        Downloads.rememberCollectionArtwork("VLPL1", "file:///data/user/0/app/files/download-artwork/cover.jpg")
        Downloads.rememberCollection(target, listOf(onDisk("a"), onDisk("b")))

        assertEquals(
            "file:///data/user/0/app/files/download-artwork/cover.jpg",
            Downloads.collections.value.getValue("VLPL1").thumbnailUrl,
        )
    }

    @Test
    fun `an empty ask records nothing`() {
        Downloads.rememberCollection(DownloadTarget(id = "MPREb1", title = "Motion"), emptyList())
        assertTrue(Downloads.collections.value.isEmpty())
    }

    // ---- What the Library page's On Device shelf shows ----------------------

    /** As the record of what's on disk reads: videoId to the file saved for it. */
    private fun onDiskMap(vararg ids: String) =
        ids.associateWith { "content://media/external/audio/media/$it" }

    /**
     * Everything downloaded whole gets a card: a playlist because nothing else
     * can reach it, an album because the shelf is where a downloaded release is
     * looked for, even though the Downloads folder's Albums tab can group it too.
     */
    @Test
    fun `playlists and albums downloaded whole both get a card`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "VLPL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a"), onDisk("b")),
        )
        Downloads.rememberCollection(
            DownloadTarget(id = "MPREb1", title = "Motion", playlist = false),
            listOf(onDisk("c")),
        )

        val shelf = Downloads.savedReleases(onDiskMap("a", "b", "c"))
        assertEquals(listOf("Late night drive", "Motion"), shelf.map { it.title })
    }

    /**
     * The record is written at the tap, before a byte has been fetched — so
     * without this, asking for a playlist would put it on a shelf headed "On
     * Device" while none of it was.
     */
    @Test
    fun `a playlist with nothing downloaded yet is not on the device`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "VLPL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a"), onDisk("b")),
        )
        assertTrue(Downloads.savedReleases(emptyMap()).isEmpty())

        // One track in is enough to be worth opening: the page behind the card
        // is the tracks that are there, not the tracks that were asked for.
        assertEquals(1, Downloads.savedReleases(onDiskMap("b")).size)
    }

    /**
     * Deleting a playlist's tracks one by one has to eventually take the card
     * with them. Nothing calls [Downloads.forgetCollection] in the app, so the
     * record itself outlives the files and this is the only thing that notices.
     */
    @Test
    fun `a playlist whose last file is gone loses its card`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "VLPL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a"), onDisk("b")),
        )
        assertEquals(1, Downloads.savedReleases(onDiskMap("a")).size)
        assertTrue(Downloads.savedReleases(onDiskMap("unrelated")).isEmpty())
    }

    @Test
    fun `saved playlist follows later downloads in playlist order without counting aliases twice`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "PL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a"), onDisk("b")),
        )
        val initial = onDiskMap("a", "b", "unrelated")
        Downloads.observePlaylistSongs("VLPL1", listOf(song("c"), song("a")))
        Downloads.observePlaylistSongs("VLPL1", listOf(song("d")), append = true)
        assertEquals(listOf("a", "b"), Downloads.savedReleases(initial).single().videoIds)

        val completed = initial + onDiskMap("c", "d")
        val release = Downloads.savedReleases(completed).single()
        assertEquals("PL1", release.id)
        assertEquals(listOf("c", "a", "b", "d"), release.videoIds)
        assertEquals(listOf("a", "b"), Downloads.collections.value.getValue("PL1").videoIds)

        Downloads.observePlaylistSongs("VLPL1", listOf(song("c")), append = true)
        val aliased = (completed - "b") + ("d" to completed.getValue("c"))
        assertEquals(listOf("c", "a"), Downloads.savedReleases(aliased).single().videoIds)
    }

    @Test
    fun `reordered YouTube playlist projects the same order onto just its downloaded tracks`() {
        val downloaded = listOf(onDisk("a"), onDisk("b"), onDisk("c"))
        Downloads.rememberCollection(DownloadTarget(id = "VLPL1", title = "Original", playlist = true), downloaded)
        Downloads.rememberCollection(DownloadTarget(id = "PL2", title = "Other", playlist = true), downloaded)
        val disk = onDiskMap("a", "b", "c")
        val savedFiles = Downloads.saved.value

        Downloads.observePlaylistSongs("PL1", listOf(song("c"), song("not-downloaded"), song("b"), song("a")))

        val expected = mapOf("VLPL1" to listOf("c", "b", "a"), "PL2" to listOf("a", "b", "c"))
        assertEquals(expected, Downloads.savedReleases(disk).associate { it.id to it.videoIds })
        assertEquals(expected, Downloads.collectionsAmong(downloaded).associate { it.id to it.songs.map(Song::videoId) })
        assertEquals(listOf("a", "b", "c"), Downloads.collections.value.getValue("VLPL1").videoIds)
        assertEquals(savedFiles, Downloads.saved.value)
    }

    @Test
    fun `observing a playlist does not create a download or change an album`() {
        Downloads.rememberCollection(DownloadTarget(id = "MPREb1", title = "Motion"), listOf(onDisk("a")))
        Downloads.observePlaylistSongs("MPREb1", listOf(song("b")))
        Downloads.observePlaylistSongs("VLPL1", listOf(song("b")))
        assertEquals(setOf("MPREb1"), Downloads.collections.value.keys)
        assertTrue(Downloads.savedReleases(onDiskMap("b")).isEmpty())
    }

    @Test
    fun `partial sync keeps the full known order and reuses the saved playlist id`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "PL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a")),
        )
        val listing = listOf(song("a"), song("b"), song("c"))
        Downloads.observePlaylistSongs("VLPL1", listing)
        Downloads.rememberCollection(
            DownloadTarget(id = "VLPL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a"), onDisk("c")),
            playlistOrder = listing,
        )
        assertEquals(setOf("PL1"), Downloads.collections.value.keys)
        assertEquals(listOf("a", "c"), Downloads.savedReleases(onDiskMap("a", "c")).single().videoIds)
        assertEquals(listOf("a", "b", "c"), Downloads.savedReleases(onDiskMap("a", "b", "c")).single().videoIds)
    }

    @Test
    fun `removing a playlist download does not delete a file it only observed`() {
        Downloads.rememberCollection(
            DownloadTarget(id = "VLPL1", title = "Late night drive", playlist = true),
            listOf(onDisk("a")),
        )
        Downloads.observePlaylistSongs("VLPL1", listOf(song("a"), song("b")))
        val saved = onDiskMap("a", "b")
        assertEquals(listOf("a", "b"), Downloads.savedReleases(saved).single().videoIds)
        assertEquals(listOf("a"), Downloads.tracksOnlyIn("VLPL1", Downloads.collections.value, saved))
    }

    @Test
    fun `only verified last removal hides a download and only a new confirmed occurrence restores it`() {
        val target = DownloadTarget(id = "PL1", title = "Drive", playlist = true)
        val track = song("a")
        val disk = onDiskMap("a", "b")
        Downloads.rememberCollection(target, listOf(track, song("b")))
        val first = Downloads.beginPlaylistRemoval("VLPL1", "a", "SET1")
        val firstProof = Downloads.notePlaylistRemoval(first)
        Downloads.hideRemovedPlaylistSong(first, firstProof, mapOf("SET2" to "a", "SET3" to "b"))
        Downloads.endPlaylistRemoval(first)
        assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single().videoIds)
        val last = Downloads.beginPlaylistRemoval("VLPL1", "a", "SET2")
        val lastProof = Downloads.notePlaylistRemoval(last)
        Downloads.hideRemovedPlaylistSong(last, lastProof, null)
        assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single().videoIds)
        Downloads.hideRemovedPlaylistSong(last, lastProof, mapOf("SET1" to "a"))
        assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single().videoIds)
        Downloads.hideRemovedPlaylistSong(last, lastProof, mapOf("SET3" to "b"))
        Downloads.endPlaylistRemoval(last)
        Downloads.observePlaylistSongs("VLPL1", listOf(track))
        Downloads.rememberCollection(target, listOf(track, song("b")))
        Downloads.notePlaylistAdditions("VLPL1", listOf(track), mapOf("a" to "SET1"))
        assertEquals(listOf("b"), Downloads.savedReleases(disk).single().videoIds)
        val record = Downloads.collections.value.getValue("PL1")
        val serializer = SavedCollection.serializer()
        val restored = Json.decodeFromString(serializer, Json.encodeToString(serializer, record))
        assertEquals(listOf("a", "b"), restored.videoIds)
        assertEquals(listOf("b"), restored.offlineOrder)
        Downloads.rememberCollection(DownloadTarget(id = "PL2", title = "Other", playlist = true), listOf(track))
        assertTrue(Downloads.tracksOnlyIn("PL2", Downloads.collections.value, disk).isEmpty())
        Downloads.notePlaylistAdditions("VLPL1", listOf(track), mapOf("a" to "SET4"))
        assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single { it.id == target.id }.videoIds)
    }

    @Test
    fun `verified removal ignores an echo of the removed occurrence only in the matching on device playlist`() {
        val removed = onDisk("a")
        val kept = onDisk("b")
        Downloads.rememberCollection(DownloadTarget(id = "VLPL1", title = "Original", playlist = true), listOf(removed, kept))
        Downloads.rememberCollection(DownloadTarget(id = "PL2", title = "Other", playlist = true), listOf(removed))
        val disk = onDiskMap("a", "b")
        val fileIndex = Downloads.saved.value
        val request = Downloads.beginPlaylistRemoval("PL1", "a", "SET1")
        try {
            val pending = Downloads.notePlaylistRemoval(request)
            Downloads.hideRemovedPlaylistSong(request, pending, null)
            assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single { it.id == "VLPL1" }.videoIds)

            Downloads.hideRemovedPlaylistSong(request, pending, mapOf("SET1" to "a", "SET2" to "b", "SET3" to "a"))
            assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single { it.id == "VLPL1" }.videoIds)

            Downloads.hideRemovedPlaylistSong(request, pending, mapOf("SET1" to "b"))
            assertEquals(listOf("a", "b"), Downloads.savedReleases(disk).single { it.id == "VLPL1" }.videoIds)

            Downloads.hideRemovedPlaylistSong(request, pending, mapOf("SET1" to "a", "SET2" to "b"))
            val cards = Downloads.savedReleases(disk).associate { it.id to it.videoIds }
            assertEquals(mapOf("VLPL1" to listOf("b"), "PL2" to listOf("a")), cards)
            val detail = Downloads.collectionsAmong(listOf(removed, kept)).associate { it.id to it.songs.map(Song::videoId) }
            assertEquals(cards, detail)
            val record = Downloads.collections.value.getValue("VLPL1")
            val serializer = SavedCollection.serializer()
            val restored = Json.decodeFromString(serializer, Json.encodeToString(serializer, record))
            assertEquals(listOf("b"), restored.offlineOrder)
            assertEquals(listOf("a", "b"), restored.videoIds)
            assertEquals(fileIndex, Downloads.saved.value)
        } finally {
            Downloads.endPlaylistRemoval(request)
        }
    }

    @Test
    fun `add acknowledgement invalidates an older negative removal read`() {
        val track = song("a")
        Downloads.rememberCollection(DownloadTarget(id = "PL1", title = "Drive", playlist = true), listOf(track))
        val request = Downloads.beginPlaylistRemoval("VLPL1", "a", "SET1")
        val pending = Downloads.notePlaylistRemoval(request)
        Downloads.notePlaylistAdditions("VLPL1", listOf(track), emptyMap())
        Downloads.hideRemovedPlaylistSong(request, pending, emptyMap())
        Downloads.endPlaylistRemoval(request)
        assertEquals(listOf("a"), Downloads.savedReleases(onDiskMap("a")).single().videoIds)
    }

    @Test
    fun `re-add acknowledgement before removal acknowledgement bars stale absence`() {
        val track = song("a")
        Downloads.rememberCollection(DownloadTarget(id = "PL1", title = "Drive", playlist = true), listOf(track))
        val request = Downloads.beginPlaylistRemoval("VLPL1", "a", "SET1")
        try {
            Downloads.notePlaylistAdditions("PL1", listOf(track), mapOf("a" to "SET2"))
            val pending = Downloads.notePlaylistRemoval(request)
            Downloads.hideRemovedPlaylistSong(request, pending, emptyMap())
            assertEquals(listOf("a"), Downloads.savedReleases(onDiskMap("a")).single().videoIds)
            assertEquals(setOf("SET1"), Downloads.collections.value.getValue("PL1").playlistRemovals.getValue("a").occurrences)
        } finally {
            Downloads.endPlaylistRemoval(request)
        }
    }

    @Test
    fun `cards are in name order, whatever order they were downloaded in`() {
        listOf("Zephyr", "anthems", "Morning").forEach { title ->
            Downloads.rememberCollection(
                DownloadTarget(id = "VL$title", title = title, playlist = true),
                listOf(onDisk(title)),
            )
        }
        assertEquals(
            listOf("anthems", "Morning", "Zephyr"),
            Downloads.savedReleases(onDiskMap("Zephyr", "anthems", "Morning")).map { it.title },
        )
    }

    /**
     * A downloaded playlist opens as a page of its own, and the id it is opened
     * with has to survive the round trip — it is the only thing linking the card
     * back to the record behind it. The two device folders must not be mistaken
     * for one: they share the `local:` prefix and open a different screen.
     */
    @Test
    fun `a playlist page id round-trips, and the device folders are not one`() {
        assertEquals("VLPL1", Downloads.recordIdOf(Downloads.pageIdFor("VLPL1")))
        assertNull(Downloads.recordIdOf("local:downloads"))
        assertNull(Downloads.recordIdOf("local:all"))
        assertNull(Downloads.recordIdOf("VLPL1"))
        // A prefix with nothing behind it names no record.
        assertNull(Downloads.recordIdOf(Downloads.PLAYLIST_PREFIX))
    }
}
