package com.music.bitchord.data.settings

import com.music.bitchord.data.settings.PlaylistPins.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistPinsTest {
    private val prefs = mutableMapOf<String, String>()

    private fun open(listener: String = "account:a") =
        PlaylistPins(prefs::get, prefs::set).apply { select(listener) }

    @Test
    fun oneVisiblePinAndFourStalePinsLeaveRoomForAnother() {
        prefs["pinned_playlists"] = "deleted,a,unsaved,local:playlist:old,missing"
        val pins = open()

        assertEquals(Result.PINNED, pins.toggle("b", setOf("a", "b"), complete = true))
        assertEquals(listOf("a", "b"), pins.ids.value)
        assertEquals(pins.ids.value, open().ids.value)
    }

    @Test
    fun fiveLivePinsRejectASixthButUnpinningFreesASlot() {
        val pins = open()
        val shelf = setOf("a", "b", "c", "d", "e", "f")
        val order = listOf("b", "a", "d", "e", "c")
        for (id in order) assertEquals(Result.PINNED, pins.toggle(id, shelf, complete = true))
        assertEquals(Result.FULL, pins.toggle("f", shelf, complete = true))
        assertEquals(order, open().ids.value)
        assertEquals(Result.UNPINNED, pins.toggle("a", shelf, complete = true))
        assertEquals(Result.PINNED, pins.toggle("f", shelf, complete = true))
        assertEquals(listOf("b", "d", "e", "c", "f"), open().ids.value)
    }

    @Test
    fun incompleteShelfNeverDropsPinsFromLaterPages() {
        prefs["pinned_playlists"] = "a,b,c,d,e"
        val pins = open()
        val firstPage = setOf("a", "f")
        assertEquals(Result.INCOMPLETE, pins.toggle("f", firstPage, complete = false))
        assertEquals(Result.FULL, pins.toggle("f", setOf("a", "b", "c", "d", "e", "f"), complete = false))
        assertEquals(listOf("a", "b", "c", "d", "e"), pins.ids.value)
        assertEquals(Result.UNPINNED, pins.toggle("a", firstPage, complete = false))
        assertEquals(Result.PINNED, pins.toggle("f", firstPage, complete = false))
        assertEquals(listOf("b", "c", "d", "e", "f"), open().ids.value)
    }

    @Test
    fun cannotCreateInvisiblePinsAndCanRemoveTheLastLegacyPin() {
        prefs["pinned_playlists"] = "a,a,, "
        val pins = open()
        assertEquals(listOf("a"), pins.ids.value)
        assertEquals(Result.NOT_IN_LIBRARY, pins.toggle("x", emptySet(), complete = false))
        assertEquals(Result.UNPINNED, pins.toggle("a", emptySet(), complete = false))
        assertTrue(open().ids.value.isEmpty())
    }

    @Test
    fun profilesInheritLegacyPinsIndependently() {
        prefs["pinned_playlists"] = "a,b"
        val pins = open()
        pins.toggle("c", setOf("a", "c"), complete = true)
        pins.select("account:b")
        pins.toggle("d", setOf("b", "d"), complete = true)
        assertEquals(listOf("b", "d"), pins.ids.value)
        pins.select("account:a")
        assertEquals(listOf("a", "c"), pins.ids.value)
    }

    @Test
    fun confirmedRemovalOnlyAffectsTheProfileThatRequestedIt() {
        prefs["pinned_playlists"] = "a,b,c,d,e"
        val pins = open()
        pins.remove("account:a", "b")
        pins.remove("account:a", "b")
        assertEquals(listOf("a", "c", "d", "e"), pins.ids.value)
        pins.select("account:b")
        pins.remove("account:a", "a")
        assertEquals(listOf("a", "b", "c", "d", "e"), pins.ids.value)
        assertEquals(listOf("c", "d", "e"), open().ids.value)
    }
}
