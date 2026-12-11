package com.music.bitchord.data.innertube

import com.music.bitchord.data.model.HomeChip
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** Shapes trimmed from an `FEmusic_home` browse response: the chip cloud over the feed. */
class HomeChipsTest {

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun chip(title: String, params: String?, browseId: String = "FEmusic_home") = """
        { "chipCloudChipRenderer": {
          "text": { "runs": [ { "text": "$title" } ] },
          "navigationEndpoint": { "browseEndpoint": {
            "browseId": "$browseId"${params?.let { """, "params": "$it"""" }.orEmpty()}
          } },
          "isSelected": false
        } }"""

    private fun home(vararg chips: String) = json(
        """
        { "contents": { "singleColumnBrowseResultsRenderer": { "tabs": [
          { "tabRenderer": { "content": { "sectionListRenderer": {
            "contents": [],
            "header": { "chipCloudRenderer": { "chips": [ ${chips.joinToString(",")} ] } }
          } } } }
        ] } } }
        """,
    )

    @Test
    fun readsEachChipWithTheParamsThatNarrowHome() {
        val chips = InnertubeParser.parseHomeChips(
            home(chip("Energize", "p-energize"), chip("Workout", "p-workout"), chip("Relax", "p-relax")),
        )
        assertEquals(
            listOf(HomeChip("Energize", "p-energize"), HomeChip("Workout", "p-workout"), HomeChip("Relax", "p-relax")),
            chips,
        )
    }

    @Test
    fun skipsChipsThatLeaveHomeOrCarryNoParams() {
        val chips = InnertubeParser.parseHomeChips(
            home(
                chip("Podcasts", "p-podcasts"),
                chip("Elsewhere", "p-x", browseId = "FEmusic_explore"),
                chip("Bare", null),
                chip("Podcasts", "p-again"),
            ),
        )
        assertEquals(listOf(HomeChip("Podcasts", "p-podcasts")), chips)
    }

    @Test
    fun aPageWithoutChipsHasNone() {
        val response = json(
            """{ "contents": { "singleColumnBrowseResultsRenderer": { "tabs": [
              { "tabRenderer": { "content": { "sectionListRenderer": { "contents": [] } } } } ] } } }""",
        )
        assertEquals(emptyList(), InnertubeParser.parseHomeChips(response))
    }
}
