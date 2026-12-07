package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddToPlaylistMembershipTest {

    @Test
    fun `parses containsSelectedVideos states and strips VL prefix`() {
        val response = Json.parseToJsonElement(
            """
            {
              "contents": [
                {
                  "addToPlaylistRenderer": {
                    "playlists": [
                      {
                        "playlistAddToOptionRenderer": {
                          "playlistId": "VLPL111",
                          "containsSelectedVideos": "ALL"
                        }
                      },
                      {
                        "playlistAddToOptionRenderer": {
                          "playlistId": "PL222",
                          "containsSelectedVideos": "NONE"
                        }
                      },
                      {
                        "playlistAddToOptionRenderer": {
                          "playlistId": "PL333",
                          "containsSelectedVideos": "SOME"
                        }
                      },
                      {
                        "playlistAddToOptionRenderer": {
                          "playlistId": "PL444",
                          "containsSelectedVideos": "ALL"
                        }
                      }
                    ]
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseAddToPlaylistMembership(response)
        assertTrue(parsed.hasContainsState)
        assertEquals(setOf("PL111", "PL444"), parsed.playlistIds)
    }

    @Test
    fun `flags missing containsSelectedVideos so caller can fall back`() {
        val response = Json.parseToJsonElement(
            """
            {
              "contents": [
                {
                  "addToPlaylistRenderer": {
                    "playlists": [
                      {
                        "playlistAddToOptionRenderer": {
                          "playlistId": "PL111"
                        }
                      }
                    ]
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseAddToPlaylistMembership(response)
        assertFalse(parsed.hasContainsState)
        assertEquals(emptySet(), parsed.playlistIds)
    }
}
