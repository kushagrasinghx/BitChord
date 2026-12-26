package com.music.bitchord.data.model

enum class SearchSectionKind {
    SONGS, ARTISTS, ALBUMS, PLAYLISTS, MORE;

    companion object {
        /** Ignore unknown or duplicate entries and append any new sections. */
        fun restore(saved: String?): List<SearchSectionKind> {
            val known = entries.associateBy { it.name }
            return (saved.orEmpty().split(',').mapNotNull { known[it] } + entries).distinct()
        }
    }
}
