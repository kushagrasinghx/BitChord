package com.music.bitchord

import com.music.bitchord.data.CollectionCoverKey
import com.music.bitchord.data.CollectionCoverStorage
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CollectionCoverStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun playlistAliasesShareAnIdentityWithoutCollidingWithAlbums() {
        assertEquals(CollectionCoverKey.playlist("PL123"), CollectionCoverKey.playlist("VLPL123"))
        assertEquals(CollectionCoverKey.playlist("sp_local_1"), CollectionCoverKey.playlist("local:playlist:sp_local_1"))
        assertNotEquals(CollectionCoverKey.playlist("PL123"), CollectionCoverKey.album("PL123"))
        assertNotEquals(CollectionCoverKey.album("a/b"), CollectionCoverKey.album("a_b"))
        assertEquals(CollectionCoverKey.album("VLOLAK123"), CollectionCoverKey.album("OLAK123"))
    }

    @Test
    fun verifiedAlbumAliasSurvivesReopenWithoutAliasingPlaylists() {
        val directory = folder.newFolder()
        val (catalog, backing) = requireNotNull(CollectionCoverKey.albumAlias("MPREb_release", "VLOLAK5uy_release"))
        CollectionCoverStorage(directory).writeAlias(catalog, backing)
        val aliases = CollectionCoverStorage(directory).readAliases()
        assertEquals(CollectionCoverKey.album("OLAK5uy_release"), aliases[catalog])
        assertNotEquals(CollectionCoverKey.playlist("OLAK5uy_release"), aliases[catalog])
        assertEquals(null, CollectionCoverKey.albumAlias("MPREb_release", "VLPL123"))
    }

    @Test
    fun replacementSurvivesReopenAndRemovalRestoresAnEmptyLookup() {
        val directory = folder.newFolder()
        val key = CollectionCoverKey.playlist("PL123")
        val alias = CollectionCoverKey.playlist("VLPL123")
        val storage = CollectionCoverStorage(directory)
        val first = storage.write(key) { it.write(byteArrayOf(1)) }
        val second = storage.write(alias) { it.write(byteArrayOf(2)) }
        assertNotEquals(first.revision, second.revision)
        val reopened = CollectionCoverStorage(directory)
        assertEquals(second, reopened.readAll()[key])
        assertEquals(setOf("current", "${second.revision}.webp"), second.file.parentFile!!.list()!!.toSet())
        reopened.remove(alias)
        assertTrue(CollectionCoverStorage(directory).readAll().isEmpty())
    }

    @Test
    fun aliasConflictUsesTheLatestCommittedEdit() {
        val storage = CollectionCoverStorage(folder.newFolder())
        val (catalog, backing) = requireNotNull(CollectionCoverKey.albumAlias("MPREb_release", "OLAK5uy_release"))
        val first = storage.write(backing) { it.write(1) }
        assertTrue(first.file.resolveSibling("current").setLastModified(10_000L))
        storage.write(catalog) { it.write(2) }
        assertTrue(storage.isNewerOrSame(catalog, backing))
        assertEquals(false, storage.isNewerOrSame(backing, catalog))
    }

    @Test
    fun failedPostRenameSyncKeepsOldBytesAndExposesTheActualPointer() {
        val directory = folder.newFolder()
        val key = CollectionCoverKey.playlist("PL123")
        val first = CollectionCoverStorage(directory).write(key) { it.write(1) }
        var syncs = 0
        val storage = CollectionCoverStorage(directory) {
            if (++syncs == 2) throw IOException("directory sync failed")
        }
        assertTrue(runCatching { storage.write(key) { it.write(2) } }.exceptionOrNull() is IOException)
        assertTrue(first.file.isFile)
        assertEquals(2, storage.current(key)?.file?.readBytes()?.single()?.toInt())

        val failingRemove = CollectionCoverStorage(directory) { throw IOException("directory sync failed") }
        assertTrue(runCatching { failingRemove.remove(key) }.exceptionOrNull() is IOException)
        assertEquals(null, failingRemove.current(key))
        assertTrue(failingRemove.readAll().isEmpty())
        assertTrue(first.file.exists())
        assertTrue(runCatching { failingRemove.remove(key) }.exceptionOrNull() is IOException)
        assertTrue(first.file.exists())
        CollectionCoverStorage(directory).remove(key)
        assertEquals(false, first.file.exists())
    }

    @Test
    fun failedReplacementLeavesPreviousRevisionAndNoTemporaryFiles() {
        val directory = folder.newFolder()
        val key = CollectionCoverKey.album("MPREb123")
        val storage = CollectionCoverStorage(directory)
        val initial = storage.write(key) { it.write(byteArrayOf(1)) }
        val failure = runCatching {
            storage.write(key) {
                it.write(byteArrayOf(2))
                throw IOException("encoding failed")
            }
        }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(initial, storage.readAll()[key])
        assertEquals(setOf("current", "${initial.revision}.webp"), initial.file.parentFile!!.list()!!.toSet())
    }

    @Test
    fun missingOverrideDoesNotPreventOpeningOtherCollections() {
        val directory = folder.newFolder()
        val storage = CollectionCoverStorage(directory)
        val playlist = CollectionCoverKey.playlist("PL123")
        val album = CollectionCoverKey.album("MPREb123")
        assertTrue(storage.write(playlist) { it.write(1) }.file.delete())
        val intact = storage.write(album) { it.write(2) }
        val reopened = CollectionCoverStorage(directory)
        assertEquals(intact, reopened.readAll()[album])
        assertEquals(false, reopened.readAll()[playlist]?.readable)
        reopened.remove(playlist)
        assertEquals(mapOf(album to intact), reopened.readAll())
    }
}
