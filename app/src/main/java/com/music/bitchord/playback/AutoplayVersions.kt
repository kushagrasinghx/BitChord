package com.music.bitchord.playback

import com.music.bitchord.data.model.Song

private val versionSeparator = Regex("""\s+[-–—|:]\s*|\s*[(\[【（]""")

private data class VersionKey(val artist: String, val title: String)

private fun Song.versionKey(): VersionKey? {
    val artistKey = QueueBuilder.artistSet(artist).firstOrNull() ?: return null
    val raw = title.trim()
    val name = if (QueueBuilder.normalisedTitle(raw.substringBefore(" - ")) == artistKey) {
        raw.substringAfter(" - ")
    } else raw
    // Keep leading parentheticals such as "(I Can't Get No) Satisfaction".
    val suffix = versionSeparator.find(name, startIndex = 1.coerceAtMost(name.length))
    val base = QueueBuilder.normalisedTitle(name.substring(0, suffix?.range?.first ?: name.length))
    return if (base.isBlank()) null else VersionKey(artistKey, base)
}

/** Only filter incoming suggestions. Never remove or reorder tracks already queued. */
internal fun groupAutoplayVersions(existing: List<Song>, candidates: List<Song>): List<Song> {
    val queued = existing.mapNotNull { it.versionKey() }
    val keys = candidates.map { it.versionKey() }
    val known = (queued + keys.filterNotNull()).toHashSet()

    // A free-form suffix counts only if a shorter title exists at a word boundary.
    fun group(key: VersionKey): VersionKey {
        for (index in key.title.indices) {
            if (key.title[index] != ' ') continue
            val shorter = key.copy(title = key.title.substring(0, index))
            if (shorter in known) return shorter
        }
        return key
    }

    val seen = queued.map(::group).toSet()
    val result = mutableListOf<Song>()
    val positions = mutableMapOf<VersionKey, Int>()
    val preference = compareBy<Song>({ it.isVideo }, { it.title.length })
    for ((index, song) in candidates.withIndex()) {
        val key = keys[index]?.let(::group)
        if (key != null) {
            if (key in seen) continue
            val position = positions[key]
            if (position != null) {
                if (preference.compare(song, result[position]) < 0) result[position] = song
                continue
            }
            positions[key] = result.size
        }
        result += song
    }
    return result
}
