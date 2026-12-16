package com.music.bitchord.mcp

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.LocalPlaylistStore
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.download.Downloads
import com.music.bitchord.playback.PlaybackService
import com.music.bitchord.playback.playSongs
import com.music.bitchord.playback.toSong
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.playback.toggleShuffle
import com.music.bitchord.playback.setQueueDragActive
import com.music.bitchord.playback.QueueCoordinator
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.LikeState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** Deliberately accepts catalogue IDs, never stream URLs, paths or client metadata. */
object McpTools {
    private val songCache = CatalogueCache<String, Song>(200, 15 * 60_000L)
    private val historyCache = CatalogueCache<String, JsonObject>(4, 5_000L)
    private val searchCache = CatalogueCache<String, List<Song>>(20, 5 * 60_000L)

    private data class Tool(val name: String, val permission: String, val description: String,
                            val fields: Map<String, String> = emptyMap(), val required: List<String> = emptyList())
    private val tools = listOf(
        Tool("catalog_search", "search", "Search songs, albums, artists or playlists with bounded results. Song criteria support year ranges and include/exclude artists/genres; metadata permission required for songs.", mapOf("query" to "string", "type" to "string", "criteria" to "object", "fields" to "string_array", "limit" to "integer", "cursor" to "string"), listOf("query", "type")),
        Tool("catalog_read", "search", "Read song details, first-page album tracks or artist songs. Playlist reads must use authorized playlist tools.", mapOf("type" to "string", "id" to "string", "fields" to "string_array", "limit" to "integer", "offset" to "integer"), listOf("type", "id")),
        Tool("playlist_rename", "playlist_write", "playlist rename", mapOf("playlist_id" to "string", "title" to "string"), listOf("playlist_id", "title")),
        Tool("playlist_delete", "playlist_delete", "Delete an owned account playlist permanently; explicit user request required.", mapOf("playlist_id" to "string"), listOf("playlist_id")),
        Tool("playlist_batch_add", "playlist_write", "playlist batch add", mapOf("playlist_id" to "string", "video_ids" to "string_array"), listOf("playlist_id", "video_ids")),
        Tool("playlist_batch_remove", "playlist_write", "playlist batch remove", mapOf("playlist_id" to "string", "entry_ids" to "string_array"), listOf("playlist_id", "entry_ids")),
        Tool("playlist_reorder", "playlist_write", "playlist reorder", mapOf("playlist_id" to "string", "entry_id" to "string", "before_entry_id" to "string"), listOf("playlist_id", "entry_id")),
        Tool("download_delete", "downloads_delete", "download delete", mapOf("video_id" to "string"), listOf("video_id")),
        Tool("playlist_download", "downloads_write", "Download permitted playlist offline, idempotently filling missing tracks; max200.", mapOf("playlist_id" to "string"), listOf("playlist_id")),
        Tool("playlist_download_status", "downloads_read", "playlist download status", mapOf("playlist_id" to "string"), listOf("playlist_id")),
        Tool("playlist_download_cancel", "downloads_write", "playlist download cancel", mapOf("playlist_id" to "string"), listOf("playlist_id")),
        Tool("playlist_download_delete", "downloads_delete", "Remove offline collection and unshared files only, never the account playlist.", mapOf("playlist_id" to "string"), listOf("playlist_id")),
        Tool("recommendations", "recommendations", "Get recommendation candidates without changing playback; optional seed video_id; limit 1..50", mapOf("video_id" to "string", "limit" to "integer"), emptyList()),
        Tool("listening_summary", "stats", "Device listening totals: period this_week, this_month, this_year or all_time; limit 1..50", mapOf("period" to "string", "limit" to "integer"), listOf("period")),
        Tool("sleep_timer_get", "sleep_timer", "Read sleep timer state", emptyMap(), emptyList()),
        Tool("sleep_timer_set", "sleep_timer", "Set minutes 1..720 OR after_track=true, exclusively", mapOf("minutes" to "integer", "after_track" to "boolean"), emptyList()),
        Tool("sleep_timer_cancel", "sleep_timer", "Cancel sleep timer", emptyMap(), emptyList()),
        Tool("downloads_list", "downloads_read", "List download states, limit 1..50; no paths", mapOf("limit" to "integer"), emptyList()),
        Tool("download_status", "downloads_read", "Read actual download state", mapOf("video_id" to "string"), listOf("video_id")),
        Tool("download_enqueue", "downloads_write", "Request download; acceptance is not completion", mapOf("video_id" to "string"), listOf("video_id")),
        Tool("download_cancel", "downloads_write", "Cancel a download without deleting saved files", mapOf("video_id" to "string"), listOf("video_id")),
        Tool("track_details", "metadata", "Select fields: video_id,title,artist,album,duration,artist_id,artists,album_id,explicit,is_video,source,genres,year,release_date,views,likes,comments,analysis,lyrics,track_number,radio_name,queue_tier,queue_entry_id,playback_source,playback_source_id,download_format. Only requested expensive fields are fetched; analysis reads existing results.", mapOf("video_id" to "string", "fields" to "string_array"), listOf("video_id", "fields")),
        Tool("search_filtered", "search", "Search max40 candidates/max20 results. criteria: artist,title,album,explicit,is_video,duration_min,duration_max (seconds),genre,year. Video category uses API; other criteria filter locally. Unknowns excluded. Requires metadata permission.", mapOf("query" to "string", "criteria" to "object", "fields" to "string_array", "limit" to "integer"), listOf("query")),
        Tool("skip_next", "playback", "Skip to the next queue item"),
        Tool("skip_previous", "playback", "Skip to the previous queue item"),
        Tool("playback_modes", "queue", "Read shuffle and repeat state"),
        Tool("shuffle_set", "playback", "Set shuffle explicitly", mapOf("enabled" to "boolean"), listOf("enabled")),
        Tool("repeat_set", "playback", "Set repeat: off, one or all", mapOf("mode" to "string"), listOf("mode")),
        Tool("queue_add", "queue_write", "Add a catalogue track without replacing playback; position is next or end", mapOf("video_id" to "string", "position" to "string"), listOf("video_id")),
        Tool("queue_remove", "queue_write", "Remove an entry only if index still matches expected_video_id", mapOf("index" to "integer", "expected_video_id" to "string"), listOf("index", "expected_video_id")),
        Tool("queue_move", "queue_write", "Move an entry only if index still matches expected_video_id", mapOf("index" to "integer", "to_index" to "integer", "expected_video_id" to "string"), listOf("index", "to_index", "expected_video_id")),
        Tool("rating_get", "likes_read", "Read account rating; null means unknown", mapOf("video_id" to "string"), listOf("video_id")),
        Tool("rating_set", "likes_write", "Set account rating: like, dislike or indifferent", mapOf("video_id" to "string", "status" to "string"), listOf("video_id", "status")),

        Tool("now_playing", "now_playing", "Current track and playback position"),
        Tool("listening_history", "history", "Device-local persisted listening totals per track, sorted by last listened time; not a per-play event log", mapOf("limit" to "integer")),
        Tool("account_history", "history", "YouTube Music account history; deduplicated, no timestamps", mapOf("limit" to "integer")),
        Tool("current_queue", "queue", "Current queue with previous tracks retained by the player", mapOf("offset" to "integer", "limit" to "integer")),
        Tool("play", "playback", "Play a YouTube catalogue video ID, replacing the queue; omit ID to resume", mapOf("video_id" to "string")),
        Tool("pause", "playback", "Pause playback"),
        Tool("resume", "playback", "Resume the current queue"),
        Tool("seek", "seek", "Seek within the current track in milliseconds", mapOf("position_ms" to "integer"), listOf("position_ms")),
        Tool("search", "search", "Search YouTube Music songs", mapOf("query" to "string", "limit" to "integer"), listOf("query")),
        Tool("playlist_list", "playlist_read", "List allowed local and current-account YouTube playlists"),
        Tool("playlist_read", "playlist_read", "Read an allowed local or account-scoped YouTube playlist", mapOf("playlist_id" to "string", "offset" to "integer", "limit" to "integer"), listOf("playlist_id")),
        Tool("playlist_entries", "playlist_read", "List an allowed playlist with its entry ids; a remove needs the entry id", mapOf("playlist_id" to "string", "offset" to "integer", "limit" to "integer"), listOf("playlist_id")),
        Tool("playlist_create", "playlist_create", "Create an account playlist; default privacy private; never creates device-local playlists", mapOf("title" to "string", "privacy" to "string"), listOf("title")),
        Tool("playlist_add", "playlist_write", "Append a catalogue track to an allowed editable playlist; video_id is a YouTube video ID", mapOf("playlist_id" to "string", "video_id" to "string"), listOf("playlist_id", "video_id")),
        Tool("playlist_remove", "playlist_write", "Remove one occurrence of an allowed editable playlist: entry_id for account playlists, index for local ones", mapOf("playlist_id" to "string", "index" to "integer", "entry_id" to "string"), listOf("playlist_id")),
    )

    internal fun registeredNames(): Set<String> = tools.map { it.name }.toSet()
    internal fun registeredPermissions(): Set<String> = tools.map { it.permission }.toSet()

    fun listTools(context: Context): JsonArray = buildJsonArray {
        tools.filter { McpSettings.allowed(it.permission) }.forEach { tool ->
            add(buildJsonObject {
                put("name", tool.name)
                put("description", tool.description)
                putJsonObject("inputSchema") {
                    put("type", "object")
                    put("additionalProperties", false)
                    putJsonObject("properties") {
                        tool.fields.forEach { (name, type) -> putJsonObject(name) { if (type == "string_array") { put("type", "array"); putJsonObject("items") { put("type", "string") }; put("maxItems", if (name == "fields") 24 else 50) }
                            else put("type", type) } }
                    }
                    put("required", JsonArray(tool.required.map(::JsonPrimitive)))
                }
            })
        }
    }

    /** MCP CallToolResult envelope; transport must not wrap a second time. */
    suspend fun call(context: Context, name: String, args: JsonObject): JsonElement {
        var result = callRaw(context, name, args)
        // Recheck after every suspended read, before any metadata reaches the client.
        val tool = tools.firstOrNull { it.name == name }
        if (tool != null && !McpSettings.allowed(tool.permission)) {
            result = error("permission_denied", "Permission was revoked")
        }
        if ((name == "search_filtered" || (name in setOf("catalog_search", "catalog_read") && args["type"]?.jsonPrimitive?.content == "song")) && !McpSettings.allowed("metadata")) result = error("permission_denied", "Metadata permission revoked")
        if (name in setOf("playlist_read", "playlist_entries", "playlist_add", "playlist_remove")) {
            val id = (args["playlist_id"] as? JsonPrimitive)?.content
            if (id != null && !McpSettings.playlistAllowed(id))
                result = error("permission_denied", "Playlist permission was revoked")
        }
        if (name == "playlist_read" || name == "playlist_entries") {
            val id = (args["playlist_id"] as? JsonPrimitive)?.content
            if (id != null && McpPlaylistCatalog.isRemote(id)) {
                try { McpPlaylistCatalog.remoteBrowseId(context, id) }
                catch (_: Exception) { result = error("permission_denied", "Account playlist access changed") }
            }
        }
        if (name == "playlist_list" && result is JsonObject) {
            val rows = result["playlists"] as? JsonArray
            val warnings = result["warnings"]
            if (rows != null) result = buildJsonObject {
                if (warnings != null) put("warnings", warnings)
                put("playlists", JsonArray(rows.filter { row ->
                    val id = ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.content
                    id != null && McpSettings.playlistAllowed(id) && (!McpPlaylistCatalog.isRemote(id) ||
                        runCatching { McpPlaylistCatalog.remoteBrowseId(context, id) }.isSuccess)
                }))
            }
        }
        return buildJsonObject {
            put("isError", result is JsonObject && "error" in result)
            putJsonArray("content") {
                add(buildJsonObject { put("type", "text"); put("text", result.toString()) })
            }
        }
    }

    private suspend fun callRaw(context: Context, name: String, args: JsonObject): JsonElement {
        val tool = tools.firstOrNull { it.name == name } ?: return error("unknown_tool", "Unknown tool")
        // Never rely on discovery filtering: permissions can change while a client stays connected.
        if (!McpSettings.allowed(tool.permission)) return error("permission_denied", "Permission disabled: ${tool.permission}")
        return try {
            validateToolArguments(args, tool.fields, tool.required)
            currentCoroutineContext().ensureActive()
            withTimeout(20_000) {
                withContext(Dispatchers.IO) {
                    when (name) {
                        "catalog_search" -> {
                            if (args["type"]?.jsonPrimitive?.content == "song") checkPermission("metadata")
                            McpCatalog.search(context, args, catalogScope(context))
                        }
                        "catalog_read" -> {
                            if (args["type"]?.jsonPrimitive?.content == "song") checkPermission("metadata")
                            McpCatalog.read(context, args)
                        }
                        "playlist_rename", "playlist_delete", "playlist_batch_add", "playlist_batch_remove", "playlist_reorder" -> McpAccountPlaylists.call(context, name, args)
                        "downloads_list", "download_status", "download_enqueue", "download_cancel", "download_delete", "playlist_download", "playlist_download_status", "playlist_download_cancel", "playlist_download_delete" -> McpDownloadTools.call(context, name, args)

                        "recommendations", "listening_summary", "sleep_timer_get", "sleep_timer_set", "sleep_timer_cancel" -> McpUtilities.call(context, name, args)
                        "track_details" -> McpMetadata.details(context, args.text("video_id", 11), (args["fields"] as JsonArray).map { it.jsonPrimitive.content })
                        "search_filtered" -> {
                            checkPermission("metadata")
                            McpMetadata.search(context, args)
                        }
                        "rating_get" -> {
                            val menu = YtMusicRepository.songMenu(args.text("video_id", 11)).getOrThrow()
                            buildJsonObject { put("rating", menu.likeStatus?.name?.lowercase()?.let(::JsonPrimitive) ?: JsonNull) }
                        }
                        "rating_set" -> {
                            val status = when (args.text("status", 20)) {
                                "like" -> LikeStatus.LIKE; "dislike" -> LikeStatus.DISLIKE; "indifferent" -> LikeStatus.INDIFFERENT
                                else -> throw IllegalArgumentException("Invalid rating")
                            }
                            val id = args.text("video_id", 11)
                            checkPermission(tool.permission)
                            YtMusicRepository.rate(id, status).getOrThrow()
                            LikeState.set(id, status)
                            ok()
                        }
                        "search" -> {
                            val query = args.text("query", 300)
                            val limit = args.limit()
                            var cached = false
                            val songs = try {
                                YtMusicRepository.search(query, SearchFilter.SONGS).getOrThrow()
                                    .filterIsInstance<SearchResult.Track>().map { it.song }.take(200).also { rows ->
                                        currentCoroutineContext().ensureActive()
                                        checkPermission(tool.permission)
                                        searchCache.put(query, rows)
                                        rows.forEach { songCache.put(it.videoId, it) }
                                    }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                if (!e.isCatalogueDnsFailure()) throw e
                                searchCache.get(query)?.also { cached = true } ?: throw e
                            }
                            buildJsonObject { put("songs", songsJson(songs.take(limit))); put("cached", cached) }
                        }
                        "listening_history" -> {
                            historyCache.get("local:${args.limit()}")?.let { return@withContext it }
                            val tracks = ListeningStats.exportAll().flatMap { it.tracks }.groupBy { it.id }
                                .values.sortedByDescending { entries -> entries.maxOf { it.last } }
                                .take(args.limit())
                            buildJsonObject {
                                put("source", "device_listening_stats")
                                put("aggregated_per_track", true)
                                put("event_log_available", false)
                                put("tracks", buildJsonArray {
                                    tracks.forEach { entries ->
                                        val newest = entries.maxByOrNull { it.last }!!
                                        add(buildJsonObject {
                                            put("track", songJson(Song(newest.id, newest.title, newest.artist, null, albumName = newest.album)))
                                            put("last_listened_at_ms", newest.last)
                                            put("listened_ms", entries.sumOf { it.ms })
                                            put("plays", entries.sumOf { it.plays })
                                        })
                                    }
                                })
                            }.also {
                                currentCoroutineContext().ensureActive()
                                checkPermission(tool.permission)
                                historyCache.put("local:${args.limit()}", it)
                            }
                        }
                        "account_history" -> buildJsonObject {
                            put("source", "youtube_music_account")
                            put("deduplicated", true)
                            put("songs", songsJson(YtMusicRepository.history().getOrThrow().take(args.limit())))
                        }
                        "playlist_list" -> {
                            val scope = McpPlaylistCatalog.currentScope(context)
                            val catalog = McpPlaylistCatalog.loadResult(context)
                            val entries = catalog.entries
                            if (scope != null) McpPlaylistCatalog.assertScope(context, scope)
                            buildJsonObject {
                                put("warnings", JsonArray(catalog.warnings.map(::JsonPrimitive)))
                                put("playlists", buildJsonArray {
                                    entries.filter { McpSettings.playlistAllowed(it.id) }.forEach { p ->
                                        add(buildJsonObject {
                                            put("id", p.id); put("title", p.title)
                                            put("source", p.source); put("ownership_known", p.ownershipKnown); if (p.ownershipKnown) put("read_only", !p.editable)
                                        })
                                    }
                                })
                            }
                        }
                        "playlist_create" -> McpAccountPlaylists.call(context, name, args)
                        "playlist_read", "playlist_entries", "playlist_add", "playlist_remove" -> {
                            val id = args.text("playlist_id", 200)
                            // Check before lookup: disallowed and nonexistent IDs are indistinguishable.
                            requirePlaylist(id)
                            // Editing is the "edit playlists" permission; reading only needs read.
                            if (name != "playlist_read" && name != "playlist_entries" && !McpSettings.allowed("playlist_write"))
                                return@withContext error("permission_denied", "Edit permission is disabled")
                            if (OfflinePlaylists.isOfflinePlaylist(id)) {
                                if (name != "playlist_read" && name != "playlist_entries")
                                    return@withContext error("unsupported_remote_write", "Offline file playlist editing is not supported by these catalogue-track tools")
                                val offline = OfflinePlaylists.get(id)
                                    ?: return@withContext error("not_found", "Allowed playlist not found")
                                return@withContext buildJsonObject {
                                    put("id", id); put("title", offline.title); put("source", "offline")
                                    put("read_only", true); put("total", offline.songs.size)
                                    put("songs", songsJson(offline.songs.drop(args.offset()).take(args.limit())))
                                }
                            }
                            if (id.startsWith("spotify:"))
                                return@withContext error("unsupported_source", "Spotify account playlists are no longer supported; import the playlist locally")
                            if (McpPlaylistCatalog.isRemote(id)) {
                                McpPlaylistCatalog.remoteBrowseId(context, id)
                                // Reading and entry listing never need ownership; writing does.
                                if (name == "playlist_entries") {
                                    val (rows, hasMore) = McpPlaylistCatalog.read(context, id, args.offset(), args.limit())
                                    val editable = McpPlaylistCatalog.editable(context, id)
                                    checkPermission(tool.permission); requirePlaylist(id)
                                    return@withContext buildJsonObject {
                                        put("id", id); put("source", "youtube"); put("editable", editable)
                                        put("offset", args.offset()); put("has_more", hasMore)
                                        putJsonArray("entries") {
                                            rows.forEach { song -> add(buildJsonObject {
                                                put("entry_id", song.setVideoId); put("track", songJson(song))
                                            }) }
                                        }
                                    }
                                }
                                if (name == "playlist_read") {
                                    val (songs, hasMore) = McpPlaylistCatalog.read(context, id, args.offset(), args.limit())
                                    val editable = McpPlaylistCatalog.editable(context, id)
                                    checkPermission(tool.permission); requirePlaylist(id)
                                    return@withContext buildJsonObject {
                                        put("id", id); put("source", "youtube"); put("read_only", !editable)
                                        put("offset", args.offset()); put("has_more", hasMore)
                                        put("songs", songsJson(songs))
                                    }
                                }
                                val browseId = McpPlaylistCatalog.remoteBrowseId(context, id)
                                val scope = id.split(':')[1]
                                // A saved playlist cannot be written to; fail before any request.
                                val owned = McpPlaylistCatalog.editable(context, id)
                                if (!owned) return@withContext error("read_only_playlist", "Only the playlist owner can edit it")
                                McpPlaylistCatalog.assertScope(context, scope)
                                val result = if (name == "playlist_add") {
                                    val videoId = args.text("video_id", 11)
                                    val song = catalogueSong(context, videoId)
                                    currentCoroutineContext().ensureActive()
                                    checkPermission(tool.permission); requirePlaylist(id)
                                    McpPlaylistCatalog.assertScope(context, scope)
                                    YtMusicRepository.addToPlaylist(browseId, listOf(song.videoId)).getOrThrow()
                                    ok()
                                } else {
                                    val entryId = args.text("entry_id", 200)
                                    val rows = McpPlaylistCatalog.entries(context, id)
                                    val match = rows.firstOrNull { it.setVideoId == entryId }
                                        ?: return@withContext error("not_found", "Entry not in playlist; list entries again")
                                    currentCoroutineContext().ensureActive()
                                    checkPermission(tool.permission); requirePlaylist(id)
                                    McpPlaylistCatalog.assertScope(context, scope)
                                    YtMusicRepository.removeFromPlaylist(browseId, listOf(entryId to match.videoId)).getOrThrow()
                                    ok()
                                }
                                McpPlaylistCatalog.assertScope(context, scope)
                                return@withContext result
                            }
                            val p = LocalPlaylistStore.getPlaylist(id)
                                ?: return@withContext error("not_found", "Allowed playlist not found")
                            when (name) {
                                "playlist_read" -> buildJsonObject {
                                    put("id", p.id); put("title", p.title); put("total", p.songs.size)
                                    put("songs", songsJson(p.songs.drop(args.offset()).take(args.limit())))
                                }
                                "playlist_entries" -> buildJsonObject {
                                    put("id", p.id); put("title", p.title); put("editable", true)
                                    putJsonArray("entries") {
                                        p.songs.take(args.limit()).forEachIndexed { index, song -> add(buildJsonObject {
                                            put("index", index); put("track", songJson(song))
                                        }) }
                                    }
                                }
                                "playlist_add" -> {
                                    val song = catalogueSong(context, args.text("video_id", 11))
                                    withContext(Dispatchers.Main) {
                                        currentCoroutineContext().ensureActive()
                                        checkPermission(tool.permission); requirePlaylist(id)
                                        check(LocalPlaylistStore.appendSong(p.id, song)) { "Playlist no longer exists" }
                                        ok()
                                    }
                                }
                                else -> {
                                    val index = args.integer("index")
                                    require(index in p.songs.indices) { "Index outside playlist" }
                                    withContext(Dispatchers.Main) {
                                        currentCoroutineContext().ensureActive()
                                        checkPermission(tool.permission); requirePlaylist(id)
                                        check(LocalPlaylistStore.removeSong(p.id, index, p.songs)) { "Playlist changed; read it again" }
                                        ok()
                                    }
                                }
                            }
                        }
                        else -> {
                            val song = if (name in setOf("play", "queue_add") && "video_id" in args)
                                catalogueSong(context, args.text("video_id", 11)) else null
                            controller(context) { c ->
                                currentCoroutineContext().ensureActive()
                                checkPermission(tool.permission)
                                when (name) {
                                    "now_playing" -> buildJsonObject {
                                        put("track", c.currentMediaItem?.toSong()?.let { if (McpSettings.detailedNowPlaying) McpMetadata.summary(it) else McpMetadata.basic(it) } ?: JsonNull)
                                        put("is_playing", c.isPlaying); put("position_ms", c.currentPosition)
                                        put("duration_ms", if (c.duration == C.TIME_UNSET) JsonNull else JsonPrimitive(c.duration))
                                    }
                                    "current_queue" -> buildJsonObject {
                                        put("total", c.mediaItemCount); put("current_index", c.currentMediaItemIndex)
                                        put("offset", args.offset())
                                        put("tracks", buildJsonArray {
                                            val end = minOf(c.mediaItemCount.toLong(), args.offset().toLong() + args.limit()).toInt()
                                            for (i in args.offset() until end) add(buildJsonObject {
                                                put("index", i); put("previous", i < c.currentMediaItemIndex)
                                                put("track", songJson(c.getMediaItemAt(i).toSong()))
                                            })
                                        })
                                    }
                                    "skip_next" -> { check(c.hasNextMediaItem()) { "No next item" }; c.seekToNextMediaItem(); ok() }
                                    "skip_previous" -> { check(c.hasPreviousMediaItem()) { "No previous item" }; c.seekToPreviousMediaItem(); ok() }
                                    "playback_modes" -> buildJsonObject { put("shuffle", c.shuffleModeEnabled); put("repeat", when(c.repeatMode) { Player.REPEAT_MODE_ONE -> "one"; Player.REPEAT_MODE_ALL -> "all"; else -> "off" }) }
                                    "shuffle_set" -> { if (c.shuffleModeEnabled != args.getValue("enabled").jsonPrimitive.boolean) c.toggleShuffle(); ok() }
                                    "repeat_set" -> {
                                        c.repeatMode = when(args.text("mode", 10)) { "off" -> Player.REPEAT_MODE_OFF; "one" -> Player.REPEAT_MODE_ONE; "all" -> Player.REPEAT_MODE_ALL; else -> throw IllegalArgumentException("Invalid repeat mode") }; ok()
                                    }
                                    "queue_add" -> {
                                        val position = args["position"]?.jsonPrimitive?.content ?: "end"
                                        require(position in setOf("next", "end")) { "position must be next or end" }
                                        val entry = QueueCoordinator.run { requireNotNull(song).asQueueEntry(QueueTier.USER_QUEUE) }
                                        val at = if (position == "next") (c.currentMediaItemIndex + 1).coerceIn(0, c.mediaItemCount) else QueueCoordinator.findUserQueueInsertionIndex((0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }, c.currentMediaItemIndex, false)
                                        c.addMediaItem(at, entry.toMediaItem()); ok()
                                    }
                                    "queue_remove", "queue_move" -> {
                                        val index = args.integer("index")
                                        require(index in 0 until c.mediaItemCount) { "Queue index outside range" }
                                        check(c.getMediaItemAt(index).mediaId == args.text("expected_video_id", 200)) { "Queue changed; read it again" }
                                        c.setQueueDragActive(true)
                                        try {
                                            if (name == "queue_remove") c.removeMediaItem(index) else {
                                                val to = args.integer("to_index"); require(to in 0 until c.mediaItemCount) { "Destination outside range" }; c.moveMediaItem(index, to)
                                            }
                                        } finally { c.setQueueDragActive(false) }
                                        ok()
                                    }
                                    "pause" -> { c.pause(); ok() }
                                    "play", "resume" -> {
                                        if (song != null) c.playSongs(listOf(song), 0) else {
                                            check(c.mediaItemCount > 0) { "Queue is empty" }
                                            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0L)
                                            if (c.playbackState == Player.STATE_IDLE) c.prepare()
                                            c.play()
                                        }
                                        ok()
                                    }
                                    "seek" -> {
                                        val value = args["position_ms"] as? JsonPrimitive
                                        require(value != null && !value.isString) { "position_ms must be an integer" }
                                        val position = value.longOrNull
                                            ?: throw IllegalArgumentException("position_ms must be an integer")
                                        require(position >= 0) { "Position must be nonnegative" }
                                        check(c.currentMediaItem != null) { "No current track" }
                                        require(c.duration == C.TIME_UNSET || position <= c.duration) { "Position exceeds duration" }
                                        // A restored IDLE queue has not prepared its timeline yet.
                                        // Prepare without starting playback, then submit Media3's pending seek.
                                        // Controller position is optimistic, not proof the service applied it.
                                        val wasPlayWhenReady = c.playWhenReady
                                        val wasIdle = c.playbackState == Player.STATE_IDLE
                                        if (wasIdle) {
                                            c.prepare()
                                            c.playWhenReady = wasPlayWhenReady
                                        }
                                        c.seekTo(position)
                                        buildJsonObject {
                                            put("ok", true)
                                            put("status", "pending")
                                            put("requested_position_ms", position)
                                            put("prepared_from_idle", wasIdle)
                                            put("play_when_ready", wasPlayWhenReady)
                                            put("verification", "Read now_playing after the player has prepared")
                                        }
                                    }
                                    else -> error("unknown_tool", "Unknown tool")
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive() // Never swallow the transport's cancellation.
            error("timeout", "Music operation timed out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            error("permission_denied", "Access is not allowed")
        } catch (e: IllegalArgumentException) {
            error("invalid_arguments", e.message ?: "Invalid argument")
        } catch (e: Exception) {
            // Backend exceptions may contain URLs, account data or filesystem paths.
            if (e.isCatalogueDnsFailure()) error("network_unavailable", "Catalogue hostname could not be resolved; check network or DNS and retry")
            else error("operation_failed", "Music operation failed; check playback/account availability")
        }
    }

    private suspend fun <T> controller(context: Context, block: suspend (MediaController) -> T): T =
        withContext(Dispatchers.Main) {
            val app = context.applicationContext
            val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
            try { block(future.await()) } finally { MediaController.releaseFuture(future) }
        }

    private fun catalogScope(context: Context): String {
        val raw = McpSettings.token + ":" + McpPlaylistCatalog.currentScope(context).orEmpty() + ":" + McpSettings.permissions.joinToString { "$it=${McpSettings.allowed(it)}" }
        return java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun checkPermission(permission: String) {
        if (!McpSettings.allowed(permission)) throw SecurityException("Permission revoked")
    }
    private fun requirePlaylist(id: String) {
        // Canonical IDs only: aliases must not bypass the explicit per-playlist allowlist.
        if (id.startsWith("local:playlist:") || !McpSettings.playlistAllowed(id)) throw SecurityException("Playlist not allowed")
    }
    private suspend fun catalogueSong(context: Context, id: String): Song {
        require(Regex("[A-Za-z0-9_-]{11}").matches(id)) { "Expected an 11-character YouTube video ID, not a URL or path" }
        // Only trusted app-owned metadata. Never accept playback URIs or metadata from the client.
        val queued = if (McpSettings.allowed("queue") || McpSettings.allowed("now_playing")) try {
            withTimeoutOrNull(1_000) {
                controller(context) { c ->
                    c.currentMediaItem?.takeIf { it.mediaId == id }?.toSong()
                        ?: (0 until (if (McpSettings.allowed("queue")) minOf(c.mediaItemCount, 500) else 0)).firstOrNull {
                            c.getMediaItemAt(it).mediaId == id
                        }?.let { c.getMediaItemAt(it).toSong() }
                }
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { null } else null
        currentCoroutineContext().ensureActive()
        if (queued != null) return queued
        // Do not use a non-allowed playlist as a metadata oracle.
        LocalPlaylistStore.playlists.value.asSequence()
            .filter { McpSettings.allowed("playlist_read") && McpSettings.playlistAllowed(it.id) }
            .flatMap { it.songs.asSequence() }.firstOrNull { it.videoId == id }?.let { return it }
        if (McpSettings.allowed("search")) songCache.get(id)?.let { return it }
        val downloaded = try {
            withTimeoutOrNull(1_500) { Downloads.getDownloadedSongs(context).firstOrNull { it.videoId == id } }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { null }
        if (downloaded != null) return downloaded
        return YtMusicRepository.trackLinks(id).getOrThrow().also {
            require(it.videoId == id) { "Catalogue returned a different track" }
            currentCoroutineContext().ensureActive()
            if (McpSettings.allowed("search")) songCache.put(id, it)
        }
    }
    private fun JsonObject.text(key: String, max: Int): String {
        val p = get(key) as? JsonPrimitive
        require(p != null && p.isString) { "$key must be a string" }
        return p.content.trim().also { require(it.isNotEmpty() && it.length <= max) { "Invalid $key length" } }
    }
    private fun JsonObject.integer(key: String): Int {
        val p = get(key) as? JsonPrimitive
        require(p != null && !p.isString) { "$key must be an integer" }
        return p.intOrNull ?: throw IllegalArgumentException("$key must be an integer")
    }
    private fun JsonObject.limit(): Int = if ("limit" in this) integer("limit").also {
        require(it in 1..200) { "limit must be 1..200" }
    } else 50
    private fun JsonObject.offset(): Int = if ("offset" in this) integer("offset").also {
        require(it >= 0) { "offset must be nonnegative" }
    } else 0
    private fun songJson(song: Song): JsonObject = McpMetadata.summary(song)

    private fun songsJson(songs: List<Song>): JsonArray = JsonArray(songs.map(::songJson))
    private fun ok(): JsonObject = buildJsonObject { put("ok", true); put("status", "command_sent") }
    private fun error(code: String, message: String): JsonObject = buildJsonObject {
        putJsonObject("error") { put("code", code); put("message", message) }
    }
}
