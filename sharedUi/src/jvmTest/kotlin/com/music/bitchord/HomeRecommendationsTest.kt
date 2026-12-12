package com.music.azmusic.ui.screens

import com.music.azmusic.data.model.HomeShelf
import com.music.azmusic.data.model.ShelfItem
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class HomeRecommendationsTest {
    private fun song(id: String, artist: String = "Other") = ShelfItem(id, artist, null, id, null)
    private fun shelf(title: String, vararg ids: String, artist: String = "Other") =
        HomeShelf(title, ids.map { song(it, artist) })

    @After fun resetHiddenPolicy() { HomeHidden.isHidden = { false } }

    @Test fun `rejected short shelf does not consume items from later shelves`() {
        val result = listOf(
            shelf("Recents", "recent"),
            shelf("For you short", "a", "b"),
            shelf("For you full", "a", "b", "c"),
        ).recommendationShelves()
        assertEquals(listOf("For you full"), result.map { it.title })
        assertEquals(listOf("a", "b", "c"), result.single().items.map { it.videoId })
    }

    @Test fun `favourite artist breaks ties without outranking personal shelves`() {
        val result = listOf(
            shelf("Recents", "recent"),
            shelf("Discovery", "a", "b", "c"),
            shelf("New releases", "d", "e", "f", artist = "Favourite"),
            shelf("Mixed for you", "g", "h", "i"),
        ).recommendationShelves(listOf("Favourite"))
        assertEquals(listOf("Mixed for you", "New releases", "Discovery"), result.map { it.title })
    }

    @Test fun `hidden duplicate and recent songs are excluded`() {
        HomeHidden.isHidden = { it == "hidden" }
        val result = listOf(
            shelf("Recents", "recent"),
            shelf("For you", "recent", "hidden", "a", "a", "b", "c"),
            shelf("Discover", "a", "d", "e", "f"),
        ).recommendationShelves()
        val ids = result.flatMap { it.items }.map { it.videoId }
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), ids)
    }

    @Test fun `feed offers multiple kinds before a third similar shelf`() {
        val result = listOf(
            shelf("Recents", "recent"),
            shelf("For you one", "a", "b", "c"),
            shelf("For you two", "d", "e", "f"),
            shelf("For you three", "g", "h", "i"),
            shelf("New releases", "j", "k", "l"),
            shelf("Discover", "m", "n", "o"),
        ).recommendationShelves()
        assertEquals(listOf("For you one", "For you two", "New releases", "Discover"), result.map { it.title })
    }
}
