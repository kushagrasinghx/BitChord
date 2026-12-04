package com.music.bitchord.data.sources.servers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

@Serializable
enum class MediaServerType {
    NAVIDROME,
    JELLYFIN,
}

@Serializable
data class MediaServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: MediaServerType,
    val baseUrl: String,
    val username: String,
    /** Password for Navidrome/Subsonic, or AccessToken for Jellyfin. */
    val secret: String,
    val userId: String? = null,
    val enabled: Boolean = true,
)

data class ServerTrack(
    val id: String,
    val serverId: String,
    val serverName: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int,
    val streamUrl: String,
    val artworkUrl: String?,
    val suffix: String? = null,
    val bitRateKbps: Int? = null,
)

data class ServerAlbum(
    val id: String,
    val serverId: String,
    val serverName: String,
    val title: String,
    val artist: String,
    val year: Int?,
    val artworkUrl: String?,
)

private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

internal fun md5Hex(input: String): String {
    val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8_000
        readTimeout = 12_000
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

private fun httpPostJson(url: String, jsonBody: String, headers: Map<String, String> = emptyMap()): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        doOutput = true
        connectTimeout = 8_000
        readTimeout = 12_000
        setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
    return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

/**
 * OpenSubsonic / Navidrome REST client (`v=1.16.1`, salted MD5 token auth).
 */
class OpenSubsonicClient(private val config: MediaServerConfig) {
    private val json = Json { ignoreUnknownKeys = true }
    private val root = config.baseUrl.trimEnd('/')

    fun buildAuthQuery(salt: String = UUID.randomUUID().toString().take(8)): String {
        val token = md5Hex(config.secret + salt)
        return "u=${urlEncode(config.username)}&t=$token&s=$salt&v=1.16.1&c=Hemu&f=json"
    }

    fun streamUrl(songId: String): String =
        "$root/rest/stream?id=${urlEncode(songId)}&${buildAuthQuery()}"

    fun coverArtUrl(coverId: String?, size: Int = 512): String? =
        coverId?.takeIf { it.isNotBlank() }?.let {
            "$root/rest/getCoverArt?id=${urlEncode(it)}&size=$size&${buildAuthQuery()}"
        }

    suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val raw = httpGet("$root/rest/ping?${buildAuthQuery()}")
            val resp = json.parseToJsonElement(raw).jsonObject["subsonic-response"]?.jsonObject
            resp?.get("status")?.jsonPrimitive?.contentOrNull == "ok"
        }.getOrDefault(false)
    }

    suspend fun searchTracks(query: String, limit: Int = 30): List<ServerTrack> = withContext(Dispatchers.IO) {
        val raw = httpGet("$root/rest/search3?query=${urlEncode(query)}&songCount=$limit&albumCount=0&artistCount=0&${buildAuthQuery()}")
        parseSearchTracks(raw)
    }

    internal fun parseSearchTracks(rawJson: String): List<ServerTrack> {
        val resp = json.parseToJsonElement(rawJson).jsonObject["subsonic-response"]?.jsonObject ?: return emptyList()
        val songs = resp["searchResult3"]?.jsonObject?.get("song") as? JsonArray ?: return emptyList()
        return songs.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ServerTrack(
                id = id,
                serverId = config.id,
                serverName = config.name,
                title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Unknown",
                artist = obj["artist"]?.jsonPrimitive?.contentOrNull ?: "Unknown Artist",
                album = obj["album"]?.jsonPrimitive?.contentOrNull,
                durationSec = obj["duration"]?.jsonPrimitive?.intOrNull ?: 0,
                streamUrl = streamUrl(id),
                artworkUrl = coverArtUrl(obj["coverArt"]?.jsonPrimitive?.contentOrNull),
                suffix = obj["suffix"]?.jsonPrimitive?.contentOrNull,
                bitRateKbps = obj["bitRate"]?.jsonPrimitive?.intOrNull,
            )
        }
    }

    suspend fun getAlbums(type: String = "newest", size: Int = 30): List<ServerAlbum> = withContext(Dispatchers.IO) {
        val raw = httpGet("$root/rest/getAlbumList2?type=${urlEncode(type)}&size=$size&${buildAuthQuery()}")
        val resp = json.parseToJsonElement(raw).jsonObject["subsonic-response"]?.jsonObject ?: return@withContext emptyList()
        val albums = resp["albumList2"]?.jsonObject?.get("album") as? JsonArray ?: return@withContext emptyList()
        albums.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ServerAlbum(
                id = id,
                serverId = config.id,
                serverName = config.name,
                title = obj["name"]?.jsonPrimitive?.contentOrNull ?: obj["title"]?.jsonPrimitive?.contentOrNull ?: "Album",
                artist = obj["artist"]?.jsonPrimitive?.contentOrNull ?: "Unknown Artist",
                year = obj["year"]?.jsonPrimitive?.intOrNull,
                artworkUrl = coverArtUrl(obj["coverArt"]?.jsonPrimitive?.contentOrNull),
            )
        }
    }
}

/**
 * Jellyfin REST client for multi-server music browsing & universal audio streaming.
 */
class JellyfinClient(private val config: MediaServerConfig) {
    private val json = Json { ignoreUnknownKeys = true }
    private val root = config.baseUrl.trimEnd('/')

    private fun authHeaders(): Map<String, String> = mapOf(
        "X-Emby-Authorization" to
            """MediaBrowser Client="Hemu", Device="Android", DeviceId="hemu-android", Version="1.0.0", Token="${config.secret}"""",
    )

    fun streamUrl(itemId: String): String {
        val uid = config.userId ?: ""
        return "$root/Audio/${urlEncode(itemId)}/universal?UserId=${urlEncode(uid)}&Container=opus,mp3,aac,m4a,flac,wav,ogg&AudioCodec=aac,mp3,flac,opus&MaxStreamingBitrate=320000000&api_key=${urlEncode(config.secret)}"
    }

    fun artworkUrl(itemId: String): String =
        "$root/Items/${urlEncode(itemId)}/Images/Primary?maxWidth=512&api_key=${urlEncode(config.secret)}"

    suspend fun authenticate(password: String): MediaServerConfig = withContext(Dispatchers.IO) {
        val body = """{"Username":"${config.username.replace("\"", "\\\"")}","Pw":"${password.replace("\"", "\\\"")}"}"""
        val raw = httpPostJson("$root/Users/AuthenticateByName", body, authHeaders())
        val obj = json.parseToJsonElement(raw).jsonObject
        val token = obj["AccessToken"]?.jsonPrimitive?.contentOrNull ?: error("Missing Jellyfin AccessToken")
        val userId = obj["User"]?.jsonObject?.get("Id")?.jsonPrimitive?.contentOrNull
        config.copy(secret = token, userId = userId)
    }

    suspend fun searchTracks(query: String, limit: Int = 30): List<ServerTrack> = withContext(Dispatchers.IO) {
        val uid = config.userId ?: return@withContext emptyList()
        val raw = httpGet(
            "$root/Users/${urlEncode(uid)}/Items?SearchTerm=${urlEncode(query)}&IncludeItemTypes=Audio&Recursive=true&Limit=$limit",
            authHeaders(),
        )
        parseItems(raw)
    }

    internal fun parseItems(rawJson: String): List<ServerTrack> {
        val items = json.parseToJsonElement(rawJson).jsonObject["Items"]?.jsonArray ?: return emptyList()
        return items.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["Id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val ticks = obj["RunTimeTicks"]?.jsonPrimitive?.longOrNull ?: 0L
            val artists = (obj["Artists"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.joinToString(", ")
                ?.takeIf { it.isNotBlank() }
                ?: obj["AlbumArtist"]?.jsonPrimitive?.contentOrNull
                ?: "Unknown Artist"
            ServerTrack(
                id = id,
                serverId = config.id,
                serverName = config.name,
                title = obj["Name"]?.jsonPrimitive?.contentOrNull ?: "Unknown",
                artist = artists,
                album = obj["Album"]?.jsonPrimitive?.contentOrNull,
                durationSec = (ticks / 10_000_000L).toInt(),
                streamUrl = streamUrl(id),
                artworkUrl = artworkUrl(id),
            )
        }
    }
}

/**
 * Persists configured Navidrome / Jellyfin servers and fans out searches across all enabled servers.
 */
class MediaServerRepository(private val storeFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun loadServers(): List<MediaServerConfig> {
        if (!storeFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<MediaServerConfig>>(storeFile.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    fun saveServers(servers: List<MediaServerConfig>) {
        storeFile.parentFile?.mkdirs()
        storeFile.writeText(json.encodeToString(servers), Charsets.UTF_8)
    }

    suspend fun searchAll(query: String): List<ServerTrack> {
        val enabled = loadServers().filter { it.enabled }
        val results = mutableListOf<ServerTrack>()
        for (server in enabled) {
            runCatching {
                when (server.type) {
                    MediaServerType.NAVIDROME -> OpenSubsonicClient(server).searchTracks(query)
                    MediaServerType.JELLYFIN -> JellyfinClient(server).searchTracks(query)
                }
            }.onSuccess { results.addAll(it) }
        }
        return results
    }
}
