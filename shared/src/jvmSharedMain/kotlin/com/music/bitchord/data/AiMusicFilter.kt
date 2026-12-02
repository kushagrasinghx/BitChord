package com.music.bitchord.data

import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.normalizedArtistName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * One artist the listener blocked themselves.
 *
 * The channel id is the reliable half: names are shared by different people
 * (and change), while a channel is one page. It is null when the row that
 * offered the action carried no link — most home cards don't — and then the
 * name is what there is.
 */
@Serializable
data class BlockedArtist(
    val name: String,
    val channelId: String? = null,
)

/**
 * The one place that decides whether a track or artist is kept out of a
 * recommendation surface.
 *
 * ## What it is for
 *
 * YouTube Music will happily recommend AI-generated music, because its own
 * ranking has no opinion about who made a track. This filter is the listener's
 * opinion instead, applied only where the app is choosing for them: Home,
 * Quick Picks, radio/AutoPlay, Top Picks, playlist suggestions and the queues
 * those feed. Library pages, history, downloads and search stay exactly as they
 * were — the listener asked for those explicitly, and hiding a result there
 * would be answering a question they did not ask.
 *
 * ## Two layers, one switch
 *
 * [State.enabled] governs the community blocklist ([setDataset]). The
 * listener's own blocks ([setUserBlocked]) always apply, even while the
 * community list is switched off: pressing "Block this artist" is an explicit
 * instruction, not a preference that needs another switch. With the community
 * list off and no personal blocks, every method here returns its input
 * unchanged, so a listener who never touches the feature sees no difference at
 * all.
 *
 * ## Matching
 *
 * YouTube rows carry a display name and, sometimes, a channel id. The
 * community list is almost entirely `@handle` lines, so handles are folded to
 * the same form as display names: case, accents, and the separators YouTube
 * allows in handles (`_`, `.`, `-`) are ignored, and a second, punctuation-free
 * form catches `@tylerthecreator` against "Tyler, The Creator". Matching is
 * exact on those folded forms, never a substring: a block for `Suno` must not
 * take `Sunofficial` with it.
 *
 * Channel ids match exactly, and are the only match used for a personal block
 * that has one — the name beside it is for the management list, not a licence
 * to hide every artist who shares it.
 */
object AiMusicFilter {

    /**
     * What the settings screen and Home's reloader watch.
     *
     * [revision] changes whenever the effective filter changes — the switch,
     * the community list, or the personal blocklist — so a collector can reload
     * the surfaces that were built under the old rules without having to
     * compare the sets themselves.
     */
    data class State(
        val enabled: Boolean = false,
        val userBlocked: List<BlockedArtist> = emptyList(),
        val datasetSize: Int = 0,
        val datasetUpdated: String? = null,
        val revision: Long = 0,
    ) {
        /** Whether any rule at all can hide something right now. */
        val active: Boolean
            get() = userBlocked.isNotEmpty() || (enabled && datasetSize > 0)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Folded names from the downloaded community list. */
    @Volatile private var datasetNames: Set<String> = emptySet()

    /** Punctuation-free forms of [datasetNames], for handles written without separators. */
    @Volatile private var datasetCompactNames: Set<String> = emptySet()

    /** Channel ids from the downloaded community list. */
    @Volatile private var datasetChannels: Set<String> = emptySet()

    /** Folded names the listener blocked themselves. */
    @Volatile private var userNameKeys: Set<String> = emptySet()

    /** Channel ids the listener blocked themselves. */
    @Volatile private var userChannelIds: Set<String> = emptySet()

    /** Switches the community list on or off. Personal blocks are unaffected. */
    fun setEnabled(enabled: Boolean) {
        if (_state.value.enabled == enabled) return
        _state.update { it.copy(enabled = enabled, revision = it.revision + 1) }
    }

    /**
     * Installs a parsed community list.
     *
     * [handles] are already folded by [AiMusicBlocklistFormat]; [channelIds]
     * are YouTube channel ids. [size] is what the settings screen reports and
     * defaults to the number of entries actually usable.
     */
    fun setDataset(
        handles: Set<String>,
        channelIds: Set<String>,
        updated: String? = null,
        size: Int = handles.size + channelIds.size,
    ) {
        val compact = handles.mapTo(HashSet(handles.size)) { compactKey(it) }
        synchronized(this) {
            datasetNames = handles
            datasetCompactNames = compact
            datasetChannels = channelIds
        }
        _state.update {
            it.copy(
                datasetSize = size,
                datasetUpdated = updated,
                revision = it.revision + 1,
            )
        }
    }

    /** Replaces the listener's own blocklist, as read back from disk. */
    fun setUserBlocked(blocked: List<BlockedArtist>) {
        val clean = blocked
            .filter { it.name.isNotBlank() || !it.channelId.isNullOrBlank() }
            .distinctBy(::identity)
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        // A block with a channel id is decided by that id alone; only a block
        // with no channel behind it has to fall back to the name.
        val names = clean
            .filter { it.channelId.isNullOrBlank() }
            .mapNotNullTo(HashSet()) { normalizedKey(it.name) }
        val channels = clean.mapNotNullTo(HashSet()) { it.channelId?.trim()?.takeIf(String::isNotEmpty) }
        synchronized(this) {
            userNameKeys = names
            userChannelIds = channels
        }
        _state.update { it.copy(userBlocked = clean, revision = it.revision + 1) }
    }

    /**
     * Adds one artist to the listener's blocklist.
     *
     * Returns the entry that was added, or null when there was nothing to add
     * or the artist was already blocked. The caller persists the new
     * [State.userBlocked] list.
     */
    fun blockArtist(name: String, channelId: String? = null): BlockedArtist? {
        val cleanName = name.trim()
        val cleanId = channelId?.trim()?.takeIf(String::isNotEmpty)
        if (cleanName.isEmpty() && cleanId == null) return null
        val entry = BlockedArtist(cleanName.ifEmpty { cleanId!! }, cleanId)
        val current = _state.value.userBlocked
        if (current.any { identity(it) == identity(entry) }) return null
        setUserBlocked(current + entry)
        return entry
    }

    /** Removes one artist from the listener's blocklist. */
    fun unblockArtist(artist: BlockedArtist) {
        val current = _state.value.userBlocked
        val remaining = current.filterNot { identity(it) == identity(artist) }
        if (remaining.size != current.size) setUserBlocked(remaining)
    }

    /**
     * Whether [name] (and, when known, [channelId]) is blocked.
     *
     * A personal block with a channel id is decided by the id alone. Otherwise
     * the name is folded and compared exactly; the community list additionally
     * accepts its punctuation-free form, because its entries are handles.
     */
    fun isBlockedArtist(name: String?, channelId: String? = null): Boolean {
        val id = channelId?.trim()?.takeIf(String::isNotEmpty)
        if (id != null && id in userChannelIds) return true
        val key = name?.let(::normalizedKey)
        if (key != null && key in userNameKeys) return true
        if (!_state.value.enabled) return false
        if (id != null && id in datasetChannels) return true
        if (key == null) return false
        return key in datasetNames || compactKey(key) in datasetCompactNames
    }

    /** Whether this track is hidden. Local files are never touched. */
    fun blocks(song: Song): Boolean {
        if (!_state.value.active || song.localUri != null) return false
        if (isBlockedArtist(null, song.artistId)) return true
        if (song.artists.any { isBlockedArtist(it.name, it.browseId) }) return true
        return isBlockedArtist(song.artist)
    }

    /** [songs] without the blocked ones; the same list when nothing is hidden. */
    fun filterSongs(songs: List<Song>): List<Song> {
        if (!_state.value.active || songs.isEmpty()) return songs
        val kept = songs.filterNot(::blocks)
        return if (kept.size == songs.size) songs else kept
    }

    /**
     * Home's shelves without blocked artists and without any shelf left empty.
     *
     * History-like shelves are returned untouched: Recents, YouTube's "Listen
     * again" and anything with history in its name are the listener's own past,
     * not a recommendation, and the dedicated history surfaces are unfiltered
     * for the same reason.
     */
    fun filterShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        if (!_state.value.active || shelves.isEmpty()) return shelves
        var changed = false
        val kept = shelves.mapNotNull { shelf ->
            if (shelf.isHistoryLike()) return@mapNotNull shelf
            val items = filterShelfItems(shelf.items)
            if (items === shelf.items) return@mapNotNull shelf
            changed = true
            if (items.isEmpty()) null else shelf.copy(items = items)
        }
        return if (changed) kept else shelves
    }

    /** [items] without the blocked cards; the same list when nothing is hidden. */
    fun filterShelfItems(items: List<ShelfItem>): List<ShelfItem> {
        if (!_state.value.active || items.isEmpty()) return items
        val kept = items.filterNot(::blocks)
        return if (kept.size == items.size) items else kept
    }

    /**
     * Whether one home card belongs to a blocked artist.
     *
     * An artist card is its title. Everything else — a track, album or playlist
     * card — names its artist in the subtitle, in the same "Artist • Release"
     * shape [InnertubeParser.artistFromSubtitle] already reads.
     */
    fun blocks(item: ShelfItem): Boolean {
        if (!_state.value.active) return false
        val channel = item.browseId?.takeIf { it.startsWith("UC") }
        if (channel != null) return isBlockedArtist(item.title, channel)
        val artist = InnertubeParser.artistFromSubtitle(item.subtitle)
        return isBlockedArtist(artist)
    }

    /**
     * The key both sides of a name comparison are folded to.
     *
     * A leading `@` is handle syntax, not part of a name; a `- Topic` suffix is
     * YouTube's own marker on an auto-generated artist channel; and the
     * separators allowed in handles are written as spaces so `@suno_ai` and
     * "Suno AI" meet in the middle.
     */
    private fun normalizedKey(raw: String): String? {
        val text = raw.trim()
            .removePrefix("@")
            .replace(TOPIC_SUFFIX, "")
            .replace(HANDLE_SEPARATORS, " ")
        return normalizedArtistName(text).takeIf { it.isNotEmpty() }
    }

    /** The form that ignores punctuation entirely, for handles written as one word. */
    private fun compactKey(normalized: String): String =
        normalized.filter { it.isLetterOrDigit() }

    private fun identity(artist: BlockedArtist): String =
        artist.channelId?.trim()?.takeIf(String::isNotEmpty)?.let { "id:$it" }
            ?: "name:${normalizedKey(artist.name).orEmpty()}"

    private fun HomeShelf.isHistoryLike(): Boolean {
        val lower = title.lowercase(Locale.ROOT)
        return "recent" in lower || "history" in lower || "listen again" in lower
    }

    /** Handle separators, which carry no more meaning than a space. */
    private val HANDLE_SEPARATORS = Regex("[._\\-]+")

    /** YouTube's suffix on an auto-generated artist channel, e.g. "Suno - Topic". */
    private val TOPIC_SUFFIX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
}

/**
 * The on-disk shape of the AiSList community blocklist.
 *
 * The file is one entry per line. Lines beginning with `!` are comments and
 * carry the list's own metadata — its last-modified date and declared count —
 * which the settings screen shows so a stale download is visible. An entry is
 * either a `@handle` or a `UC…` channel id; anything else is ignored rather
 * than guessed at.
 *
 * Handles are folded here, once, rather than on every comparison: the list is
 * tens of thousands of entries long and matching happens on every feed row.
 */
object AiMusicBlocklistFormat {

    data class Parsed(
        /** Folded handle keys, ready for [AiMusicFilter.setDataset]. */
        val handles: Set<String>,
        val channelIds: Set<String>,
        val updated: String? = null,
        val declaredCount: Int? = null,
    ) {
        val size: Int get() = handles.size + channelIds.size
    }

    fun parse(text: String): Parsed {
        val handles = LinkedHashSet<String>()
        val channels = LinkedHashSet<String>()
        var updated: String? = null
        var declared: Int? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("!")) {
                when {
                    line.startsWith("! Last Modified:", ignoreCase = true) ->
                        updated = line.substringAfter(':').trim().takeIf(String::isNotEmpty)
                    line.startsWith("! Total Channels:", ignoreCase = true) ->
                        declared = line.substringAfter(':').trim().toIntOrNull()
                }
                continue
            }
            when {
                line.startsWith("UC") && line.length > 2 && line.all(::isChannelCharacter) ->
                    channels += line
                line.startsWith("@") -> foldedHandle(line)?.let(handles::add)
            }
        }
        return Parsed(handles, channels, updated, declared)
    }

    /**
     * A handle in the same form [AiMusicFilter] compares display names in.
     *
     * Kept here as well as in the filter so a caller can test a line without
     * installing a whole list; the two must fold identically.
     */
    internal fun foldedHandle(raw: String): String? {
        val text = raw.trim()
            .removePrefix("@")
            .replace(TOPIC_SUFFIX, "")
            .replace(HANDLE_SEPARATORS, " ")
        return normalizedArtistName(text).takeIf { it.isNotEmpty() }
    }

    private fun isChannelCharacter(char: Char): Boolean =
        char.isLetterOrDigit() || char == '_' || char == '-'

    private val HANDLE_SEPARATORS = Regex("[._\\-]+")
    private val TOPIC_SUFFIX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
}
