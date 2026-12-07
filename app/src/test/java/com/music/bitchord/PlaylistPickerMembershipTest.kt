package com.music.bitchord

import com.music.bitchord.ui.PlaylistMembershipHints
import com.music.bitchord.ui.needsPlaylistMembershipFallback
import com.music.bitchord.ui.togglePlaylistMembershipDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistPickerMembershipTest {
    @Test
    fun `only visible rows without an explicit answer need fallback after bulk completes`() {
        val bulk = mapOf("present" to true, "absent" to false)
        val rows = listOf("present", "absent", "missing", "offscreen")
        fun fallbacks(complete: Boolean) = rows.filter {
            needsPlaylistMembershipFallback(it != "offscreen", complete, bulk[it])
        }
        assertEquals(emptyList<String>(), fallbacks(false))
        assertEquals(listOf("missing"), fallbacks(true))
    }

    @Test
    fun `a lookup completing after an acknowledged edit cannot override it`() {
        val hints = PlaylistMembershipHints()
        val before = hints.revision
        hints.record("playlist", listOf("track"), false)

        assertEquals(emptyMap<String, Boolean>(), hints.acceptLookup(before, mapOf("playlist" to true)))
        assertEquals(mapOf("playlist" to false), hints.seed("track", setOf("playlist")))
    }

    @Test
    fun `single occurrence removal does not prove absence or revive a stale open match`() {
        val hints = PlaylistMembershipHints()
        hints.record("playlist", listOf("track"), null)

        assertEquals(mapOf("other" to true), hints.seed("track", setOf("playlist", "other")))
    }

    @Test
    fun `account reset discards lookups and edit hints`() {
        val hints = PlaylistMembershipHints()
        hints.record("playlist", listOf("track"), true)
        val before = hints.revision
        hints.reset()

        assertEquals(emptyMap<String, Boolean>(), hints.acceptLookup(before, mapOf("playlist" to true)))
        assertEquals(emptyMap<String, Boolean>(), hints.seed("track", emptySet()))
    }

    @Test
    fun `an unresolved tap cannot become a removal when the lookup later confirms presence`() {
        val earlyTap = togglePlaylistMembershipDraft(confirmed = null, draft = null)
        assertNull(earlyTap)

        val deliberateUncheck = togglePlaylistMembershipDraft(confirmed = true, draft = earlyTap)
        assertEquals(false, deliberateUncheck)
        assertEquals(true, togglePlaylistMembershipDraft(confirmed = false, draft = null))
        assertNull(togglePlaylistMembershipDraft(confirmed = true, draft = deliberateUncheck))
    }
}
