package com.music.bitchord.playback

import com.music.bitchord.data.settings.RecommendationFilter
import com.music.bitchord.data.model.Song

private val versionSeparator = Regex("""\s+[-–—|:]\s*|\s*[(\[【（]""")

private data class VersionKey(val artist: String, val title: String)

private val creditJoin = Regex("""\s+(?:및|and|feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)
private val artistDash = Regex("""\s+[-–—]\s+""")

private fun credits(value: String) = QueueBuilder.artistSet(value.replace(creditJoin, ", "))

private fun Song.versionKeys(): List<VersionKey> {
    val artists = credits(artist)

    val raw = title.trim()
    val dash = artistDash.find(raw)
    val name = if (dash != null && credits(raw.take(dash.range.first)).any { it in artists }) {
        raw.substring(dash.range.last + 1)
    } else raw
    val suffix = versionSeparator.find(name, startIndex = 1.coerceAtMost(name.length))
    val base = QueueBuilder.normalisedTitle(name.substring(0, suffix?.range?.first ?: name.length))
    return buildList {
        if (videoId.isNotBlank()) add(VersionKey("video:$videoId", "="))
        if (base.isBlank()) return@buildList
        artists.forEach { add(VersionKey(it, base)) }
        // Channel IDs survive localization and changes in credit order.
        (listOf(artistId) + this@versionKeys.artists.map { it.browseId })
            .filterNotNull().filter { it.isNotBlank() }.distinct()
            .forEach { add(VersionKey("channel:$it", base)) }
        // Use the full title within a release, never a prefix of it.
        if (!albumId.isNullOrBlank() && title.isNotBlank())
            add(VersionKey("album:$albumId", title.trim().lowercase().replace(' ', '_')))
    }
}

/** Match a shared credited artist even if the display order or another name changes. */
internal fun groupAutoplayVersions(existing: List<Song>, candidates: List<Song>, preferArt: Boolean = false): List<Song> {
    val queued = existing.flatMap { it.versionKeys() }
    val keys = candidates.map { it.versionKeys() }
    val known = (queued + keys.flatten()).toHashSet()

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
    val preference = compareBy<Song>({ preferArt && !it.isArtTrack }, { it.isVideo || it.isVideoOrigin }, { it.title.length })
    for ((index, song) in candidates.withIndex()) {
        val groups = keys[index].map(::group)
        if (groups.any { it in seen }) continue
        val position = groups.firstNotNullOfOrNull { positions[it] }
        if (position != null) {
            groups.forEach { positions.putIfAbsent(it, position) }
            if (preference.compare(song, result[position]) < 0) result[position] = song
            continue
        }
        for (group in groups) positions[group] = result.size
        result += song
    }
    return result
}

// Match performance labels, not words like "Alive" or titles like "Live and Let Die".
private val liveLabel = Regex(
    """(?:[(\[【（][^)\]】）]*|[–—|:]\s*|\s+-\s*)(?:\blive\b|라이브)(?!\s+and\s+let\b)""" +
        """|\s+live\s+(?:from|at|in|on)\s+\S+|\s+(?:live|라이브)\s*$""",
    RegexOption.IGNORE_CASE,
)

internal fun filterStationSongs(
    existing: List<Song>, songs: List<Song>, group: Boolean, excludeLive: Boolean,
): List<Song> {
    val eligible = if (excludeLive) songs.filterNot { liveLabel.containsMatchIn(it.title) } else songs
    return if (group) groupAutoplayVersions(existing, eligible) else eligible
}

internal fun groupTopPickVersions(
    songs: List<Song>, enabled: Boolean, excludeLive: Boolean = false,
): List<Song> = filterStationSongs(emptyList(), songs, enabled, excludeLive)

internal fun filterStationSongs(
    existing: List<Song>, songs: List<Song>, mode: RecommendationFilter,
): List<Song> {
    if (mode == RecommendationFilter.OFF) return songs
    val eligible = when (mode) {
        RecommendationFilter.STRICT -> songs.filter { it.isArtTrack && !it.isPodcast }
        RecommendationFilter.PREFER -> songs.filter {
            !it.isPodcast && (it.isArtTrack || (!it.isVideo && !it.isVideoOrigin))
        }
        else -> songs
    }
    if (mode == RecommendationFilter.PREFER) return groupAutoplayVersions(existing, eligible, preferArt = true)
    return filterStationSongs(existing, eligible, true, mode == RecommendationFilter.STRICT)
}
