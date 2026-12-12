package com.music.azmusic.data.search

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SearchPublicationTest {
    @Test fun typeaheadCannotPublishAfterSubmissionClearOrSourceChange() {
        assertTrue(acceptsSearchTypeahead("yellow", "yellow", false, true))
        assertFalse(acceptsSearchTypeahead("yellow", "yellow", true, true))
        assertFalse(acceptsSearchTypeahead("yellow", "", false, true))
        assertFalse(acceptsSearchTypeahead("yellow", "yellow", false, false))
        assertFalse(acceptsSearchTypeahead("", "", false, true))
    }

    @Test fun repeatedAndCyclicCursorsTerminatePagination() {
        assertEquals("c", nextSearchContinuation("c", setOf("a", "b")))
        assertNull(nextSearchContinuation("b", setOf("a", "b")))
        assertNull(nextSearchContinuation("a", setOf("a", "b")))
        assertNull(nextSearchContinuation(" ", emptySet()))
        assertNull(nextSearchContinuation(null, emptySet()))
    }
}
