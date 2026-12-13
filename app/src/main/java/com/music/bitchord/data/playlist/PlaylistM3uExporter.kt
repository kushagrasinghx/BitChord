package com.music.bitchord.data.playlist

import com.music.bitchord.data.model.Song

/**
 * Formats playlists and albums into standard UTF-8 M3U8 (`#EXTM3U`) files.
 */
object PlaylistM3uExporter {

    fun suggestedFileName(title: String): String {
        val sanitized = title
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), "_")
            .trim()
            .ifEmpty { "playlist" }
        return "$sanitized.m3u8"
    }

    fun parseDurationSeconds(durationText: String?): Int {
        val raw = durationText?.trim().orEmpty()
        if (raw.isEmpty()) return -1
        val parts = raw.split(':')
        if (parts.size !in 2..3) return -1
        val numbers = parts.map { it.toIntOrNull() ?: return -1 }
        if (numbers.any { it < 0 }) return -1
        return when (numbers.size) {
            2 -> numbers[0] * 60 + numbers[1]
            3 -> numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
            else -> -1
        }
    }

    fun formatM3u8(
        title: String,
        songs: List<Song>,
        resolveLocation: (Song) -> String = ::defaultLocation,
    ): String = buildString {
        append("#EXTM3U\n")
        val cleanTitle = sanitizeLine(title)
        if (cleanTitle.isNotEmpty()) {
            append("#PLAYLIST:").append(cleanTitle).append('\n')
        }
        for (song in songs) {
            val seconds = parseDurationSeconds(song.durationText)
            val cleanArtist = sanitizeLine(song.artist)
            val cleanSongTitle = sanitizeLine(song.title)
            val display = if (cleanArtist.isNotEmpty()) {
                "$cleanArtist - $cleanSongTitle"
            } else {
                cleanSongTitle
            }
            append("#EXTINF:").append(seconds).append(',').append(display).append('\n')
            append(sanitizeLine(resolveLocation(song))).append('\n')
        }
    }

    fun defaultLocation(song: Song): String {
        val local = song.localUri?.takeIf { it.isNotBlank() }
        if (local != null) return local
        return "https://music.youtube.com/watch?v=${song.videoId}"
    }

    private fun sanitizeLine(value: String): String =
        value.replace('\r', ' ').replace('\n', ' ').trim()
}
