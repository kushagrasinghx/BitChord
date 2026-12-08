package com.music.bitchord

import com.music.bitchord.data.stats.ArtistFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Genres for the Replay, read from a MusicBrainz artist search. */
class ArtistGenresTest {

    private fun artist(name: String, vararg tags: Pair<String, Int>, aliases: List<String> = emptyList()) =
        """{"name":"$name","sort-name":"$name",""" +
            """"aliases":[${aliases.joinToString(",") { """{"name":"$it"}""" }}],""" +
            """"tags":[${tags.joinToString(",") { (tag, count) -> """{"name":"$tag","count":$count}""" }}]}"""

    private fun search(vararg artists: String) = """{"artists":[${artists.joinToString(",")}]}"""

    @Test
    fun `most voted genres first, non-genres dropped`() {
        val body = search(
            artist("Radiohead", "british" to 40, "rock" to 10, "alternative rock" to 30, "seen live" to 50),
        )
        assertEquals(listOf("Alternative Rock", "Rock"), ArtistFacts.genresFromMusicBrainz(body, "radiohead"))
    }

    @Test
    fun `somebody else with a similar name is not used`() {
        val body = search(artist("Radiohead Tribute Band", "rock" to 5))
        assertTrue(ArtistFacts.genresFromMusicBrainz(body, "Radiohead").isEmpty())
    }

    @Test
    fun `an alias is the same artist`() {
        val body = search(artist("Ye", "hip hop" to 9, aliases = listOf("Kanye West")))
        assertEquals(listOf("Hip-Hop"), ArtistFacts.genresFromMusicBrainz(body, "Kanye West"))
    }

    @Test
    fun `nothing usable in the response gives nothing`() {
        assertTrue(ArtistFacts.genresFromMusicBrainz("""{"artists":[]}""", "x").isEmpty())
        assertTrue(ArtistFacts.genresFromMusicBrainz("not json", "x").isEmpty())
    }

    @Test
    fun `quotes in a name can't break out of the phrase`() {
        assertEquals("""artist:"The \"Band\""""", ArtistFacts.musicBrainzQuery(""" The "Band" """))
    }
}
