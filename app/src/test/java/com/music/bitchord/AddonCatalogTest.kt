package com.music.bitchord

import com.music.bitchord.data.sources.addon.AddonClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonCatalogTest {

    private fun server(): MockWebServer = MockWebServer().apply { start() }

    @Test
    fun `manifest catalogs are parsed`() {
        val server = server()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"id":"music","name":"Music","version":"1.0.0",
                       "resources":["search"],
                       "catalogs":[{"type":"album","id":"top","name":"Top Albums","genres":["Pop"]}]}""",
                ),
            )
            val client = AddonClient(server.url("/").toString(), null)
            val manifest = runBlocking { client.manifest().getOrThrow() }
            assertEquals(1, manifest.catalogs.size)
            assertEquals("album", manifest.catalogs[0].type)
            assertEquals("top", manifest.catalogs[0].id)
            assertEquals(listOf("Pop"), manifest.catalogs[0].genres)
            assertEquals("/manifest.json", server.takeRequest().path?.substringBefore("?"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `catalog page maps to metas with artist fallback`() {
        val server = server()
        try {
            server.enqueue(MockResponse().setBody("""{"id":"m","name":"M","resources":["search"]}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"metas":[
                       {"id":"a1","type":"album","name":"Late Night","poster":"https://x/cover.jpg","artist":"Some Artist"},
                       {"id":"a2","type":"album","name":"Other Band - Second Record"}]}""",
                ),
            )
            val client = AddonClient(server.url("/").toString(), null)
            val page = runBlocking { client.catalog("album", "top").getOrThrow() }
            assertEquals(2, page.metas.size)
            assertEquals("Some Artist", page.metas[0].artistName)
            assertEquals("Late Night", page.metas[0].titleName)
            assertEquals("Other Band", page.metas[1].artistName)
            assertEquals("Second Record", page.metas[1].titleName)
            server.takeRequest()
            assertEquals("/catalog/album/top.json", server.takeRequest().path?.substringBefore("?"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `skip and genre ride the path stremio style`() {
        val server = server()
        try {
            server.enqueue(MockResponse().setBody("""{"id":"m","name":"M","resources":["search"]}"""))
            server.enqueue(MockResponse().setBody("""{"metas":[]}"""))
            val client = AddonClient(server.url("/").toString(), null)
            runBlocking { client.catalog("album", "top", skip = 20, genre = "Pop").getOrThrow() }
            server.takeRequest()
            val path = server.takeRequest().path?.substringBefore("?") ?: ""
            assertTrue(path.endsWith("/catalog/album/top/genre=Pop&skip=20.json"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `catalog file is validated before use`() = runBlocking {
        val server = server()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"id":"c","name":"Nice","version":"1.0.0",
                       "catalogs":[{"type":"album","id":"top","name":"Top Albums"}]}""",
                ),
            )
            server.enqueue(MockResponse().setBody("""{"id":"m","name":"M"}"""))
            val client = AddonClient(server.url("/").toString(), null)
            val manifest = runCatching { client.catalogManifest().getOrThrow() }
            assertTrue(manifest.isSuccess)
            assertEquals("Top Albums", manifest.getOrThrow().catalogs.single().name)
            val empty = runCatching { client.catalogManifest().getOrThrow() }
            assertTrue(empty.isFailure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `meta detail resolves by type and id`() {
        val server = server()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"meta":{"id":"a1","type":"album","name":"Late Night","artist":"Some Artist"}}""",
                ),
            )
            val client = AddonClient(server.url("/").toString(), null)
            val meta = runBlocking { client.meta("album", "a1").getOrThrow() }
            assertEquals("Late Night", meta?.name)
            assertEquals("/meta/album/a1", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }
}
