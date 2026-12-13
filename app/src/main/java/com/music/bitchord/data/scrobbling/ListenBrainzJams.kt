package com.music.bitchord.data.scrobbling

import com.music.bitchord.data.Http
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.net.URLEncoder

const val LISTENBRAINZ_PLAYLIST_PREFIX = "lb:playlist:"

data class ListenBrainzPlaylistSummary(
    val mbid: String,
    val title: String,
    val kindLabel: String,
)

data class ListenBrainzTrackEntry(
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
)

@Serializable
private data class ValidateTokenDto(
    val valid: Boolean = false,
    @SerialName("user_name") val userName: String? = null,
)

@Serializable
private data class CreatedForResponseDto(
    val playlists: List<PlaylistWrapperDto> = emptyList(),
)

@Serializable
private data class PlaylistDetailResponseDto(
    val playlist: JspfPlaylistDto? = null,
)

@Serializable
private data class PlaylistWrapperDto(
    val playlist: JspfPlaylistDto? = null,
)

@Serializable
private data class JspfPlaylistDto(
    val identifier: String = "",
    val title: String = "",
    val extension: JspfPlaylistExtensionDto? = null,
    val track: List<JspfTrackDto> = emptyList(),
)

@Serializable
private data class JspfPlaylistExtensionDto(
    @SerialName("https://musicbrainz.org/doc/jspf#playlist")
    val meta: JspfPlaylistMetaDto? = null,
)

@Serializable
private data class JspfPlaylistMetaDto(
    @SerialName("additional_metadata")
    val additionalMetadata: JspfAdditionalMetadataDto? = null,
)

@Serializable
private data class JspfAdditionalMetadataDto(
    @SerialName("algorithm_metadata")
    val algorithmMetadata: JspfAlgorithmMetadataDto? = null,
)

@Serializable
private data class JspfAlgorithmMetadataDto(
    @SerialName("source_patch")
    val sourcePatch: String? = null,
)

@Serializable
private data class JspfTrackDto(
    val title: String = "",
    val creator: String = "",
    val album: String? = null,
    val duration: Long? = null,
)

/**
 * Fetches ListenBrainz "Created for you" personalized playlists
 * (Daily Jams, Weekly Jams, Weekly Exploration).
 */
object ListenBrainzJams {

    private const val BASE_URL = "https://api.listenbrainz.org/1"
    private val json = Json { ignoreUnknownKeys = true }

    fun parseValidateUsername(rawJson: String): String? {
        val dto = runCatching { json.decodeFromString<ValidateTokenDto>(rawJson) }.getOrNull() ?: return null
        return dto.userName?.takeIf { dto.valid && it.isNotBlank() }
    }

    fun parseCreatedForPlaylists(rawJson: String): List<ListenBrainzPlaylistSummary> {
        val dto = runCatching { json.decodeFromString<CreatedForResponseDto>(rawJson) }.getOrNull() ?: return emptyList()
        return dto.playlists.mapNotNull { wrapper ->
            val pl = wrapper.playlist ?: return@mapNotNull null
            val mbid = pl.identifier.trimEnd('/').substringAfterLast('/').trim()
            if (mbid.isEmpty() || pl.title.isBlank()) return@mapNotNull null
            val patch = pl.extension?.meta?.additionalMetadata?.algorithmMetadata?.sourcePatch.orEmpty()
            val kindLabel = when {
                patch.contains("daily-jams", ignoreCase = true) ||
                    pl.title.contains("Daily Jams", ignoreCase = true) -> "Daily Jams"
                patch.contains("weekly-jams", ignoreCase = true) ||
                    pl.title.contains("Weekly Jams", ignoreCase = true) -> "Weekly Jams"
                patch.contains("weekly-exploration", ignoreCase = true) ||
                    pl.title.contains("Weekly Exploration", ignoreCase = true) -> "Weekly Exploration"
                else -> "ListenBrainz"
            }
            ListenBrainzPlaylistSummary(
                mbid = mbid,
                title = pl.title.trim(),
                kindLabel = kindLabel,
            )
        }
    }

    fun parsePlaylistTracks(rawJson: String): List<ListenBrainzTrackEntry> {
        val dto = runCatching { json.decodeFromString<PlaylistDetailResponseDto>(rawJson) }.getOrNull()
        val tracks = dto?.playlist?.track.orEmpty()
        return tracks.mapNotNull { t ->
            val title = t.title.trim()
            val artist = t.creator.trim()
            if (title.isEmpty() || artist.isEmpty()) return@mapNotNull null
            ListenBrainzTrackEntry(
                title = title,
                artist = artist,
                album = t.album?.takeIf { it.isNotBlank() },
                durationMs = t.duration?.takeIf { it > 0L },
            )
        }
    }

    fun fetchCreatedForPlaylists(token: String): List<ListenBrainzPlaylistSummary> {
        if (token.isBlank()) return emptyList()
        val username = fetchUsername(token) ?: return emptyList()
        val encodedUser = URLEncoder.encode(username, "UTF-8").replace("+", "%20")
        val request = Request.Builder()
            .url("$BASE_URL/user/$encodedUser/playlists/createdfor")
            .header("Authorization", "Token $token")
            .build()
        return runCatching {
            Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                parseCreatedForPlaylists(response.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())
    }

    fun fetchPlaylistTracks(token: String, mbid: String): List<ListenBrainzTrackEntry> {
        if (mbid.isBlank()) return emptyList()
        val encodedMbid = URLEncoder.encode(mbid, "UTF-8")
        val builder = Request.Builder().url("$BASE_URL/playlist/$encodedMbid")
        if (token.isNotBlank()) {
            builder.header("Authorization", "Token $token")
        }
        return runCatching {
            Http.client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                parsePlaylistTracks(response.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchUsername(token: String): String? {
        val request = Request.Builder()
            .url("$BASE_URL/validate-token")
            .header("Authorization", "Token $token")
            .build()
        return runCatching {
            Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                parseValidateUsername(response.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}
