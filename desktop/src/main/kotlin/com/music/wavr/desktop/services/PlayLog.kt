package com.music.wavr.desktop.services

import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PlayEntry(val at: Long, val videoId: String, val title: String, val artist: String, val album: String? = null, val durationText: String? = null)

/** Local-only play history (one JSON object per line) used by Taste Evaluation. Never leaves the machine. */
class PlayLog(private val file: File) {
    @Synchronized
    fun append(s: Song, atSec: Long) {
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(Json.encodeToString(PlayEntry(atSec, s.videoId, s.title, s.artist, s.albumName, s.durationText)) + "\n")
        }
    }

    @Synchronized
    fun read(): List<PlayEntry> = runCatching {
        if (!file.exists()) emptyList() else file.readLines().mapNotNull { runCatching { Json.decodeFromString<PlayEntry>(it) }.getOrNull() }
    }.getOrDefault(emptyList())
}
