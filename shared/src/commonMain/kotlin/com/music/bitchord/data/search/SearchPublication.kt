package com.music.azmusic.data.search

/** Typing results must not overwrite a committed search or a different catalogue. */
fun acceptsSearchTypeahead(request: String, current: String, submitted: Boolean, youtubeSource: Boolean): Boolean =
    request.isNotBlank() && request == current && !submitted && youtubeSource

/** Some providers repeat a cursor; never request a page we've already consumed. */
fun nextSearchContinuation(next: String?, consumed: Set<String>): String? =
    next?.takeIf { it.isNotBlank() && it !in consumed }
