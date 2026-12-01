package com.music.bitchord

import android.content.ComponentName
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AndroidAutoMediaLibraryTest {

    private lateinit var mediaBrowser: MediaBrowser

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val latch = CountDownLatch(1)
        var browserInstance: MediaBrowser? = null

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val future = MediaBrowser.Builder(context, token).buildAsync()
            future.addListener(
                {
                    browserInstance = future.get()
                    latch.countDown()
                },
                { command -> command.run() },
            )
        }

        assertTrue("MediaBrowser connection timed out", latch.await(10, TimeUnit.SECONDS))
        assertNotNull("MediaBrowser instance must not be null", browserInstance)
        mediaBrowser = browserInstance!!
    }

    @After
    fun tearDown() {
        if (::mediaBrowser.isInitialized) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                mediaBrowser.release()
            }
        }
    }

    @Test
    fun testGetLibraryRoot() = runBlocking {
        val rootResult = withContext(Dispatchers.Main) {
            mediaBrowser.getLibraryRoot(/* params = */ null).get(10, TimeUnit.SECONDS)
        }
        assertNotNull("Library root result must not be null", rootResult)
        assertNotNull("Library root item must not be null", rootResult.value)
        assertEquals("root", rootResult.value?.mediaId)
        assertTrue("Root must be browsable", rootResult.value?.mediaMetadata?.isBrowsable == true)
    }

    @Test
    fun testRecentRootHoldsAtMostOnePlayableItem() = runBlocking {
        val recent = androidx.media3.session.MediaLibraryService.LibraryParams.Builder().setRecent(true).build()
        val root = withContext(Dispatchers.Main) {
            mediaBrowser.getLibraryRoot(recent).get(10, TimeUnit.SECONDS)
        }.value!!
        assertEquals("resume", root.mediaId)
        val children = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren(root.mediaId, 0, 20, recent).get(10, TimeUnit.SECONDS)
        }.value!!
        // System UI shows the first child as its resume card; more than one is a contract break.
        assertTrue(children.size <= 1)
        children.forEach { assertTrue(it.mediaMetadata.isPlayable == true) }
    }

    @Test
    fun testGetTopLevelChildren() = runBlocking {
        val childrenResult = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren("root", /* page = */ 0, /* pageSize = */ 20, /* params = */ null)
                .get(10, TimeUnit.SECONDS)
        }
        assertNotNull("Children result must not be null", childrenResult)
        val items = childrenResult.value
        assertNotNull("Children list must not be null", items)
        assertTrue("Top-level children must not be empty", items!!.isNotEmpty())

        // Android Auto shows at most four root tabs and drops the rest.
        val expectedRootOrder = listOf("quick_picks", "recents", "liked", "more")
        assertEquals("Root must expose the pinned Android Auto folders", expectedRootOrder, items.map { it.mediaId })
        items.forEach {
            assertTrue("Root child ${it.mediaId} must be browsable", it.mediaMetadata.isBrowsable == true)
        }

        val library = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren("more", 0, 20, null).get(10, TimeUnit.SECONDS)
        }.value!!
        // "party" leads the list only while a Listen Together party is on.
        assertEquals(listOf("playlists", "explore", "downloads", "local_music"), library.map { it.mediaId }.filterNot { it == "party" })
    }

    @Test
    fun testGetItem() = runBlocking {
        for (id in listOf("quick_picks", "recents", "playlists", "liked", "more")) {
            val itemResult = withContext(Dispatchers.Main) {
                mediaBrowser.getItem(id).get(10, TimeUnit.SECONDS)
            }
            assertNotNull("Item result for $id must not be null", itemResult)
            assertNotNull("Item for $id must not be null", itemResult.value)
            assertEquals(id, itemResult.value?.mediaId)
        }
    }

    @Test
    fun testPaginationBoundaries() = runBlocking {
        val firstPage = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren("root", 0, 2, null).get(10, TimeUnit.SECONDS)
        }
        assertNotNull(firstPage.value)
        assertTrue(firstPage.value!!.size <= 2)

        val outOfRange = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren("root", 99, 20, null).get(10, TimeUnit.SECONDS)
        }
        assertNotNull(outOfRange.value)
        assertTrue(outOfRange.value!!.isEmpty())

        val overflowAttempt = withContext(Dispatchers.Main) {
            mediaBrowser.getChildren("root", Int.MAX_VALUE, 50, null).get(10, TimeUnit.SECONDS)
        }
        assertNotNull(overflowAttempt.value)
        assertTrue(overflowAttempt.value!!.isEmpty())
    }

    @Test
    fun testSearchAndGetSearchResult() = runBlocking {
        val searchLatch = CountDownLatch(1)
        var resultCount = 0

        val listener = object : MediaBrowser.Listener {
            override fun onSearchResultChanged(
                browser: MediaBrowser,
                query: String,
                itemCount: Int,
                params: androidx.media3.session.MediaLibraryService.LibraryParams?,
            ) {
                if (query == "Adele") {
                    resultCount = itemCount
                    searchLatch.countDown()
                }
            }
        }

        // The shared browser has no listener, so this test builds its own that does.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        // Built on the main thread, waited for off it: the connection completes on the main
        // thread, so blocking there for it never connects.
        val browser = withContext(Dispatchers.Main) {
            MediaBrowser.Builder(context, token).setListener(listener).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        try {
            withContext(Dispatchers.Main) { browser.search("Adele", null) }
            assertTrue("Search never reported its results", searchLatch.await(15, TimeUnit.SECONDS))

            val results = withContext(Dispatchers.Main) {
                browser.getSearchResult("Adele", 0, 10, null).get(10, TimeUnit.SECONDS)
            }.value!!
            // Online, YouTube's results; offline, matching downloads or a "No results" row. Never blank.
            assertTrue(results.isNotEmpty())
            assertTrue("The reported count must match what the car can list", resultCount > 0)
        } finally {
            withContext(Dispatchers.Main) { browser.release() }
        }
    }

    /** Plays [mediaId] as a car or the Google app's card would, and returns the queue it left. */
    private suspend fun playFromId(mediaId: String): List<String> {
        withContext(Dispatchers.Main) {
            mediaBrowser.setMediaItem(androidx.media3.common.MediaItem.Builder().setMediaId(mediaId).build())
            mediaBrowser.prepare()
        }
        repeat(60) {
            val ids = withContext(Dispatchers.Main) { (0 until mediaBrowser.mediaItemCount).map { mediaBrowser.getMediaItemAt(it).mediaId } }
            if (ids.isNotEmpty() && ids.none { it == mediaId }) return ids
            Thread.sleep(250)
        }
        return emptyList()
    }

    @Test
    fun aSongRowFromAnEarlierRunStillPlaysItsSong() = runBlocking {
        // The Google app's "For you" card keeps rows across restarts; the list they pointed into is gone.
        val recents = withContext(Dispatchers.Main) { mediaBrowser.getChildren("recents", 0, 50, null).get(15, TimeUnit.SECONDS) }.value.orEmpty()
        val song = recents.firstNotNullOfOrNull { com.music.bitchord.playback.parseAutoBrowseRowId(it.mediaId)?.videoId }
        assertNotNull("Recents has no song rows to test with: ${recents.map { it.mediaId }}", song)
        val stale = com.music.bitchord.playback.autoBrowseRowId("from-an-earlier-run", 0, song!!, "recents")
        val queue = playFromId(stale)
        assertTrue("a stale row should play its song, queue was $queue", song in queue)
    }

    @Test
    fun aShuffleRowFromAnEarlierRunStillShufflesItsList() = runBlocking {
        // The car gets 50 rows a page, so read every page the list has.
        val liked = mutableSetOf<String>()
        for (page in 0 until 20) {
            val rows = withContext(Dispatchers.Main) { mediaBrowser.getChildren("liked", page, 50, null).get(15, TimeUnit.SECONDS) }.value.orEmpty()
                .mapNotNull { com.music.bitchord.playback.parseAutoBrowseRowId(it.mediaId)?.videoId }
            if (!liked.addAll(rows)) break
        }
        assertTrue("Liked songs has too few songs to test with", liked.size >= 2)
        val before = withContext(Dispatchers.Main) { (0 until mediaBrowser.mediaItemCount).map { mediaBrowser.getMediaItemAt(it).mediaId } }
        val stale = com.music.bitchord.playback.autoShuffleId("from-an-earlier-run", "liked")
        val queue = playFromId(stale)
        // A failed request leaves the queue as it was; a played one is Liked songs, shuffled.
        assertTrue("a stale Shuffle row left the queue unchanged: $queue", queue != before)
        // It starts on a song from the list; the rest of the queue can be topped up from
        // further on in Liked songs than the car's pages show, so only the start is checked.
        val playing = withContext(Dispatchers.Main) { mediaBrowser.currentMediaItem?.mediaId }
        assertTrue("a stale Shuffle row should start on a Liked song, played $playing from $queue", queue.size >= 2 && playing in liked)
        assertTrue("a Shuffle row plays with shuffle on", withContext(Dispatchers.Main) { mediaBrowser.shuffleModeEnabled })
    }

    @Test
    fun browsedSongsCarryTheirCoverInline() = runBlocking {
        // Android Auto draws a row's own bitmap at full size; a cover it loads from a URI comes
        // out at about a third of the tile.
        val recents = withContext(Dispatchers.Main) { mediaBrowser.getChildren("recents", 0, 50, null).get(20, TimeUnit.SECONDS) }.value.orEmpty()
        val covers = recents.take(5).mapNotNull { it.mediaMetadata.artworkData }
        assertTrue("no song row carried its cover inline: ${recents.take(5).map { it.mediaId }}", covers.isNotEmpty())
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(covers.first(), 0, covers.first().size)
        assertNotNull("an inline cover must decode", bitmap)
        assertTrue("an inline cover should be at least 320px square, was ${bitmap.width}x${bitmap.height}", bitmap.width >= 320 && bitmap.width == bitmap.height)
    }
}
