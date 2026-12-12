package com.music.bitchord

import com.music.bitchord.data.canvas.AlbumArtRelease
import com.music.bitchord.data.canvas.AlbumMotionTint
import com.music.bitchord.data.canvas.AppleAlbumArt
import com.music.bitchord.data.canvas.AppleAlbumArtRepository
import com.music.bitchord.data.canvas.albumPortraitTint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class AppleAlbumArtTest {
    private val release = AlbumArtRelease("MPRE-1", "Same Title", "The Artist", listOf("First Song", "Second Song"))
    private val portrait = """{"dictionary":{"width":2048,"height":2732,"url":"https://is1-ssl.mzstatic.com/image/thumb/art/{w}x{h}bb.{f}","bgColor":"edbbc7","textColor1":"000000"}}"""

    @Test
    fun `same title by another artist and deluxe edition are not queried`() = runTest {
        val requests = mutableListOf<String>()
        val repo = repository(
            search = results(collection(1, artist = "Other Artist"), collection(2, title = "Same Title (Deluxe)"), collection(3)),
            lookup = { id -> requests += "lookup $id"; tracks(id, "First Song", "Second Song") },
            page = { id -> requests += "page $id"; page(id, portrait) },
        )
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/art/900x1200bb.jpg", repo.artFor(release)?.url)
        assertEquals(listOf("lookup 3", "page 3"), requests)
    }

    @Test
    fun `same title and artist must also match the complete running order`() = runTest {
        val repo = repository(
            results(collection(1), collection(2)),
            lookup = { id -> if (id == 1L) tracks(id, "First Song", "Different Song") else tracks(id, "First Song", "Second Song") },
            page = { id -> assertEquals(2L, id); page(id, portrait) },
        )
        assertNotNull(repo.artFor(release))
    }

    @Test
    fun `a track search can recover a release omitted from album search`() = runTest {
        val row = collection(1).replace("\"collection\"", "\"track\"")
            .replace("\"trackCount\":2", "\"trackCount\":2,\"kind\":\"song\",\"trackName\":\"First Song\"")
        val repo = repository(results(), songSearch = results(row), page = { id -> page(id, portrait) })
        assertNotNull(repo.artFor(release))
    }

    @Test
    fun `ambiguous matches use the original cover and the settled miss is cached`() = runTest {
        var lookups = 0
        val repo = repository(
            results(collection(1), collection(2)),
            lookup = { id -> lookups++; tracks(id, "First Song", "Second Song") },
            page = { error("Ambiguous matches must not fetch an Apple page") },
        )
        assertNull(repo.artFor(release))
        assertNull(repo.artFor(release))
        assertEquals(2, lookups)
    }

    @Test
    fun `explicitly absent portrait is a cached miss for this release only`() = runTest {
        var pages = 0
        val repo = repository(results(collection(1)), page = { id -> pages++; page(id, "null") })
        assertNull(repo.artFor(release))
        assertNull(repo.artFor(release))
        assertNull(repo.artFor(release.copy(browseId = "MPRE-2")))
        assertEquals(2, pages)
    }

    @Test
    fun `a transport failure or wrong page is not cached`() = runTest {
        var pages = 0
        val repo = repository(results(collection(1)), page = { id ->
            when (++pages) {
                1 -> throw IOException("temporarily unavailable")
                2 -> page(99, portrait)
                else -> page(id, portrait)
            }
        })
        assertNull(repo.artFor(release))
        assertNull(repo.artFor(release))
        assertNotNull(repo.artFor(release))
        assertNotNull(repo.artFor(release))
        assertEquals(3, pages)
    }

    @Test
    fun `invalid Apple colors do not discard valid portrait art`() = runTest {
        val repo = repository(results(collection(1)), page = { id -> page(id, portrait.replace("edbbc7", "oops")) })
        val art = repo.artFor(release)
        assertNotNull(art)
        assertNull(art?.background)
    }

    @Test
    fun `pending or unavailable portrait leaves the original cover palette in use`() {
        assertNull(albumPortraitTint(null, motionEnabled = true))
        val art = AppleAlbumArt("portrait.jpg", null, -1, AlbumMotionTint.PORTRAIT)
        assertNull(albumPortraitTint(art, motionEnabled = true))
    }

    @Test
    fun `a shared motion swatch never overrides the early cover even after the still decodes`() = runTest {
        val art = motionPortrait(tallGround = "1a0904", squareGround = "1a0904")
        assertEquals(AlbumMotionTint.COVER, art.motionTint)
        assertNull(albumPortraitTint(null, motionEnabled = true))
        assertNull(albumPortraitTint(art, motionEnabled = true))
        assertEquals(art, albumPortraitTint(art, motionEnabled = false))
        val later = motionPortrait(tallGround = "133b2b", squareGround = "516034")
        assertNull(albumPortraitTint(later, motionEnabled = true, settled = art))
    }

    @Test
    fun `a corroborated portrait tint stays settled when motion takes over or new data arrives`() = runTest {
        val art = motionPortrait(tallGround = "133b2b", squareGround = "516034")
        assertEquals(AlbumMotionTint.PORTRAIT, art.motionTint)
        val settled = albumPortraitTint(art, motionEnabled = true)
        assertEquals(art, settled)
        assertEquals(art, albumPortraitTint(null, motionEnabled = true, settled = settled))
        assertEquals(art, albumPortraitTint(art.copy(background = 0xffe0eded.toInt()), motionEnabled = true, settled = settled))
    }

    @Test
    fun `confidence comes from matched rendition metadata not brightness`() = runTest {
        val dark = motionPortrait(tallGround = "010002", squareGround = "473451")
        assertEquals(dark, albumPortraitTint(dark, motionEnabled = true))
        val conflicting = motionPortrait(tallGround = "edbbc7", squareGround = "516034", motionGround = "133b2b")
        assertNull(albumPortraitTint(conflicting, motionEnabled = true))
        val unmatched = motionPortrait(tallGround = "133b2b", squareGround = "516034", matchingAsset = false)
        assertNull(albumPortraitTint(unmatched, motionEnabled = true))
    }

    @Test
    fun `a static portrait retains its original tint with the global motion setting on`() = runTest {
        val repo = repository(results(collection(1)), page = { id -> page(id, portrait) })
        val art = checkNotNull(repo.artFor(release))
        assertEquals(AlbumMotionTint.NO_MOTION, art.motionTint)
        assertEquals(art, albumPortraitTint(art, motionEnabled = true))
    }

    private suspend fun motionPortrait(
        tallGround: String,
        squareGround: String,
        motionGround: String = tallGround,
        matchingAsset: Boolean = true,
    ): AppleAlbumArt {
        val still = portrait.replace("edbbc7", tallGround)
        val preview = still.removePrefix("{\"dictionary\":").dropLast(1).replace(tallGround, motionGround)
            .let { if (matchingAsset) it else it.replace("/art/", "/other/") }
        val extras = ",\"videoArtwork\":{\"dictionary\":{\"motionDetailSquare\":{\"previewFrame\":{\"bgColor\":\"$squareGround\"}}}}," +
            "\"tallVideoArtwork\":{\"dictionary\":{\"motionDetailTall\":{\"previewFrame\":$preview}}}"
        val repo = repository(results(collection(1)), page = { id -> page(id, still, extras) })
        return checkNotNull(repo.artFor(release))
    }

    private fun repository(
        search: String,
        lookup: (Long) -> String = { tracks(it, "First Song", "Second Song") },
        songSearch: String = results(),
        page: (Long) -> String,
    ) = AppleAlbumArtRepository { url ->
        when {
            "/search?" in url && "entity=song&" in url -> songSearch
            "/search?" in url -> search
            "/lookup?" in url -> lookup(url.substringAfter("id=").substringBefore('&').toLong())
            else -> page(url.substringAfterLast('/').toLong())
        }
    }

    private fun results(vararg rows: String) = """{"resultCount":${rows.size},"results":[${rows.joinToString(",")}]}"""

    private fun collection(id: Long, title: String = "Same Title", artist: String = "The Artist") =
        """{"wrapperType":"collection","collectionId":$id,"collectionName":"$title","artistName":"$artist","trackCount":2}"""

    private fun tracks(id: Long, vararg names: String) = results(
        collection(id),
        *names.mapIndexed { index, name ->
            """{"wrapperType":"track","kind":"song","collectionId":$id,"discNumber":1,"trackNumber":${index + 1},"trackName":"$name"}"""
        }.toTypedArray(),
    )

    private fun page(id: Long, tall: String, extras: String = "") = """
        <script type="application/json" id="serialized-server-data">
        [{"data":{"id":"album-detail-header - $id","contentDescriptor":{"kind":"album","identifiers":{"storeAdamID":"$id"}},"tallArtwork":$tall$extras}}]
        </script>
    """.trimIndent()
}
