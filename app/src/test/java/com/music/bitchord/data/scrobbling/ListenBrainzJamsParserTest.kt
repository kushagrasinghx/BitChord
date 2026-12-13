package com.music.bitchord.data.scrobbling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenBrainzJamsParserTest {

    @Test
    fun `parseValidateUsername returns username only when valid`() {
        assertEquals(
            "aadi",
            ListenBrainzJams.parseValidateUsername("""{"code":200,"valid":true,"user_name":"aadi"}"""),
        )
        assertNull(
            ListenBrainzJams.parseValidateUsername("""{"code":401,"valid":false}"""),
        )
    }

    @Test
    fun `parseCreatedForPlaylists extracts mbid, title, and jam kind`() {
        val raw = """
            {
              "playlists": [
                {
                  "playlist": {
                    "identifier": "https://listenbrainz.org/playlist/11111111-2222-3333-4444-555555555555",
                    "title": "Daily Jams for aadi",
                    "extension": {
                      "https://musicbrainz.org/doc/jspf#playlist": {
                        "additional_metadata": {
                          "algorithm_metadata": { "source_patch": "daily-jams" }
                        }
                      }
                    }
                  }
                },
                {
                  "playlist": {
                    "identifier": "https://listenbrainz.org/playlist/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                    "title": "Weekly Exploration for aadi"
                  }
                }
              ]
            }
        """.trimIndent()

        val result = ListenBrainzJams.parseCreatedForPlaylists(raw)

        assertEquals(2, result.size)
        assertEquals("11111111-2222-3333-4444-555555555555", result[0].mbid)
        assertEquals("Daily Jams for aadi", result[0].title)
        assertEquals("Daily Jams", result[0].kindLabel)
        assertEquals("Weekly Exploration", result[1].kindLabel)
    }

    @Test
    fun `parsePlaylistTracks extracts title, artist, album, and duration`() {
        val raw = """
            {
              "playlist": {
                "title": "Daily Jams",
                "track": [
                  { "title": "Midnight City", "creator": "M83", "album": "Hurry Up", "duration": 243000 },
                  { "title": "", "creator": "Skip Me" }
                ]
              }
            }
        """.trimIndent()

        val tracks = ListenBrainzJams.parsePlaylistTracks(raw)

        assertEquals(1, tracks.size)
        assertEquals("Midnight City", tracks[0].title)
        assertEquals("M83", tracks[0].artist)
        assertEquals("Hurry Up", tracks[0].album)
        assertEquals(243000L, tracks[0].durationMs)
    }
}
