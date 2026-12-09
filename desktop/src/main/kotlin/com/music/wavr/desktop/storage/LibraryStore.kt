package com.music.wavr.desktop.storage

import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class WavrThemeMode {
    OBSIDIAN,
    BONE,
}

@Serializable
enum class LibrarySortOrder(val label: String) {
    RECENT("Recently Added"),
    TITLE("Title A–Z"),
    ARTIST("Artist A–Z"),
}

@Serializable
data class DesktopSettings(
    val theme: WavrThemeMode = WavrThemeMode.OBSIDIAN,
    val audioQualityKbps: Int = Int.MAX_VALUE,
    val mpvCustomPath: String = "",
    val gaplessEnabled: Boolean = true,
    val autoplayEnabled: Boolean = true,
    val hideAiSongs: Boolean = true,
    val videoModeEnabled: Boolean = false,
    val libraryGridColumns: Int = 5,
    val librarySortOrder: LibrarySortOrder = LibrarySortOrder.RECENT,
    val volume: Int = 85,
)

@Serializable
data class StoredSong(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val isVideo: Boolean = false,
    val trackNumber: Int? = null,
) {
    fun toSong(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
        trackNumber = trackNumber,
    )

    companion object {
        fun from(song: Song): StoredSong = StoredSong(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnailUrl = song.thumbnailUrl,
            durationText = song.durationText,
            artistId = song.artistId,
            albumId = song.albumId,
            albumName = song.albumName,
            isVideo = song.isVideo,
            trackNumber = song.trackNumber,
        )
    }
}

@Serializable
data class SavedAlbum(
    val id: String,
    val title: String,
    val artist: String,
    val year: String = "",
    val trackCount: Int = 0,
    val thumbnailUrl: String? = null,
    val browseId: String? = null,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val tracks: List<StoredSong> = emptyList(),
)

@Serializable
data class SavedPlaylist(
    val id: String,
    val name: String,
    val description: String = "",
    val thumbnailUrl: String? = null,
    val source: String = "local",
    val browseId: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val tracks: List<StoredSong> = emptyList(),
)

@Serializable
data class PersistedLibrary(
    val settings: DesktopSettings = DesktopSettings(),
    val savedAlbums: List<SavedAlbum> = emptyList(),
    val savedPlaylists: List<SavedPlaylist> = emptyList(),
    val likedSongs: List<StoredSong> = emptyList(),
    val history: List<StoredSong> = emptyList(),
)

class LibraryStore(
    private val file: File = File(DesktopPaths.dataDir, "library.json"),
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun load(): PersistedLibrary {
        if (!file.isFile) return PersistedLibrary()
        return runCatching {
            json.decodeFromString<PersistedLibrary>(file.readText())
        }.getOrElse { PersistedLibrary() }
    }

    @Synchronized
    fun save(library: PersistedLibrary) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(library))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }
}
