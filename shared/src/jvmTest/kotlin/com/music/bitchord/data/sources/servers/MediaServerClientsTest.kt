package com.music.bitchord.data.sources.servers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerClientsTest {

    @Test
    fun `OpenSubsonicClient builds valid salted MD5 auth and parses search3`() {
        val cfg = MediaServerConfig(
            id = "srv-1",
            name = "Home Navidrome",
            type = MediaServerType.NAVIDROME,
            baseUrl = "https://music.example.com/",
            username = "hemu",
            secret = "s3cr3t",
        )
        val client = OpenSubsonicClient(cfg)
        val query = client.buildAuthQuery(salt = "abc123")
        assertTrue(query.contains("u=hemu"))
        assertTrue(query.contains("s=abc123"))
        assertTrue(query.contains("t=${md5Hex("s3cr3tabc123")}"))

        val sample = """
            {
              "subsonic-response": {
                "status": "ok",
                "searchResult3": {
                  "song": [
                    {
                      "id": "tr-42",
                      "title": "Flac Track",
                      "artist": "M83",
                      "album": "HUWD",
                      "duration": 243,
                      "coverArt": "al-1",
                      "suffix": "flac",
                      "bitRate": 1024
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val tracks = client.parseSearchTracks(sample)
        assertEquals(1, tracks.size)
        assertEquals("Flac Track", tracks[0].title)
        assertEquals("flac", tracks[0].suffix)
        assertEquals(1024, tracks[0].bitRateKbps)
        assertTrue(tracks[0].streamUrl.startsWith("https://music.example.com/rest/stream?id=tr-42"))
    }

    @Test
    fun `JellyfinClient parses Items and builds universal audio stream URL`() {
        val cfg = MediaServerConfig(
            id = "jf-1",
            name = "Home Jellyfin",
            type = MediaServerType.JELLYFIN,
            baseUrl = "http://192.168.1.50:8096",
            username = "hemu",
            secret = "tok123",
            userId = "u1",
        )
        val client = JellyfinClient(cfg)
        val sample = """
            {
              "Items": [
                {
                  "Id": "item-9",
                  "Name": "Intro",
                  "Artists": ["The xx"],
                  "Album": "xx",
                  "RunTimeTicks": 1270000000
                }
              ]
            }
        """.trimIndent()
        val tracks = client.parseItems(sample)
        assertEquals(1, tracks.size)
        assertEquals("Intro", tracks[0].title)
        assertEquals("The xx", tracks[0].artist)
        assertEquals(127, tracks[0].durationSec)
        assertTrue(tracks[0].streamUrl.contains("/Audio/item-9/universal"))
        assertTrue(tracks[0].streamUrl.contains("api_key=tok123"))
    }
}
