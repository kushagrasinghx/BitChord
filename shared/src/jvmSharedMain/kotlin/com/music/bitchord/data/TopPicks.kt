package com.music.bitchord.data

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.ArtistPage
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.TopPick
import com.music.bitchord.data.model.TopPickKind
import com.music.bitchord.data.model.TopPickMood
import com.music.bitchord.data.model.WatchTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.music.bitchord.data.model.normalizedArtistName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.util.Locale
import kotlin.random.Random

/**
 * Builds Home's "Top Picks for You" row out of what the account already tells
 * YouTube Music, and starts the queue behind a card when it is tapped.
 *
 * Every card comes from YouTube's own data:
 *  - the listener's top artists are ranked from their YouTube listening
 *    history (the feed Recents was just built from, so normally no request),
 *    with this app's own play counts as a second opinion;
 *  - the three top artists' landing pages (one request each, in parallel)
 *    supply the latest release, the artist photos, related artists, and the
 *    header's Mix and Shuffle queues;
 *  - My Supermix, Discover Mix and New Release Mix come off Home's Mixed for
 *    you shelf when it is already loaded, or the Mixed for you page if not;
 *  - a mood is a fixed category id, so it costs nothing until tapped.
 *
 * A card with nothing behind it is left out rather than filled with a
 * placeholder. Queues are fetched only on tap.
 */
object TopPicks {

    private const val TAG = "BitChord"

    /** How many artists get a page fetched — and so a card. */
    private const val ARTISTS = 3

    /**
     * How far down the listener's chart those artists are drawn from. Every
     * build draws afresh, weighted toward the top, so the row changes each
     * time it is built without leaving the listener's own taste.
     */
    private const val ARTIST_POOL = 10

    /** How much of yesterday's affinity survives each build. */
    private const val AFFINITY_DECAY = 0.6

    /** How heavily learned affinity tips the ranking over today's signals. */
    private const val AFFINITY_WEIGHT = 1.5

    /** Affinity is a taste profile, not a history: keep only the strongest names. */
    private const val AFFINITY_LIMIT = 200

    /** One artist's chart play count stops counting past this, so one binge can't take over. */
    private const val PLAYS_CAP = 50

    /** How many artists and picks are remembered for rotation. */
    private const val RECENT_LIMIT = 60

    private const val ARTIST_PREFIX = "artist:"
    private const val PICK_PREFIX = "pick:"

    /** Below this, a filtered station would be over before it got going; keep it unfiltered. */
    private const val MIN_FILTERED_QUEUE = 12

    /**
     * What this app knows about the listener's taste without asking YouTube:
     * its own Replay chart. Second to the account's history when signed in,
     * and all there is when signed out.
     */
    data class LocalTaste(
        val artists: List<ArtistRef> = emptyList(),
        val songs: List<Song> = emptyList(),
        val genres: List<String> = emptyList(),
        /**
         * Play counts by artist channel, from this app's own Replay chart.
         * [artists] is already in that order, but the counts let a heavily
         * played artist outweigh a merely recent one when the two disagree.
         */
        val artistPlays: Map<String, Int> = emptyMap(),
    )

    /**
     * What one build leaves behind for the next: the row, plus the two pieces
     * of memory that steer the row that follows it — the listener's learned
     * artist affinity, and the artists and picks that have just been shown.
     */
    data class Build(
        val picks: List<TopPick>,
        val affinity: Map<String, Double> = emptyMap(),
        val recent: List<String> = emptyList(),
    )

    /**
     * Builds the row.
     *
     * [affinity] and [recent] are the previous build's memory (see [Stored]).
     * Affinity slowly reinforces artists the listener actually plays; recent
     * names the artists and picks that have just been on the row, so the next
     * one leads somewhere else before it returns to a familiar face. Both are
     * optional, so a first run and every existing stored row build exactly as
     * they did before.
     */
    suspend fun build(
        homeShelves: List<HomeShelf>,
        local: LocalTaste,
        now: LocalDateTime = LocalDateTime.now(),
        affinity: Map<String, Double> = emptyMap(),
        recent: List<String> = emptyList(),
        random: Random = Random.Default,
    ): Build = coroutineScope {
        val historyAsync = async { YtMusicRepository.recentHistory().getOrNull().orEmpty() }
        val mixesAsync = async { findMixes(homeShelves) }

        val history = historyAsync.await()
        // Learn first, then rank against what was learned, so today's listening
        // moves the row even on a build where the history request came back
        // empty (signed out, or offline with only the local chart).
        val learned = updateAffinity(affinity, history, local)
        val recentArtists = recent.asSequence()
            .filter { it.startsWith(ARTIST_PREFIX) }
            .map { it.removePrefix(ARTIST_PREFIX) }
            .toSet()
        val ranked = rankArtists(history, local.artists, learned)
        // Drawing from the whole pool, freshest-first, is the discovery half:
        // an artist on the last row sits behind every artist that wasn't.
        val picked = selectArtists(ranked.take(ARTIST_POOL), ARTISTS, recentArtists, random)
        val pages = picked.map { artist ->
            async { YtMusicRepository.artistLanding(artist.browseId!!).getOrNull() }
        }.awaitAll()
        val artists = picked.zip(pages).mapNotNull { (ref, page) ->
            page?.let { ArtistCard(it.copy(name = it.name ?: ref.name), ref.browseId!!) }
        }
            // One person can be two channels (an artist's own and a "Topic"
            // one, or a spelling of their name); two of them would be the
            // same face on two cards.
            .distinctBy { normalizedArtistName(it.name) }
        // Every artist face on the row is Apple Music's photo of them, not
        // YouTube's channel art: the artists themselves, and the people their
        // fans also play. Looked up together, a few at a time.
        val photos = applePhotos(artists)
        val mixes = mixesAsync.await()
        Log.d(TAG, "topPicks: history=${history.size} artists=${artists.map { it.name }} mixes=${mixes.keys}")

        // The first card is always the new release when there is one, as on
        // Apple Music; the rest come in a different order every build. A
        // release the previous row already carried is passed over for the next
        // best when there is one, so the lead doesn't sit still for days.
        val shownPicks = recent.filter { it.startsWith(PICK_PREFIX) }.toSet()
        val lead = latestRelease(artists, shownPicks)
        // One card per artist: the lead's artist must not come straight back
        // as one of the artist cards, or a single name owns half the row.
        val rest = onePerArtist(
            cards = listOf(
                personalStation(mixes, history, local),
                moodPick(now, local, random),
                artists.getOrNull(0)?.let { andSimilar(it, photos) },
                artists.getOrNull(1)?.let { featured(it, photos) },
                mixes[Mix.NEW_RELEASE]?.let { mix ->
                    TopPick(
                        kind = TopPickKind.NEW_RELEASE_MIX,
                        title = mix.title,
                        subtitle = mix.subtitle,
                        images = listOfNotNull(mix.thumbnailUrl),
                        watch = mix.watchTarget(),
                    )
                },
                artists.getOrNull(2)?.let { andSimilar(it, photos) },
                discoveryStation(mixes, artists, history),
            ),
            preUsed = lead?.artistName?.let(::normalizedArtistName)?.let { setOf(it) }.orEmpty(),
        ).shuffled(random)
        val picks = listOfNotNull(lead) + rest
        Build(
            picks = picks,
            affinity = learned,
            recent = recentAfter(picks, picked, recent),
        )
    }

    /**
     * [count] of [ranked] at random, the higher an artist sits the likelier —
     * the top of the chart turns up most builds, the rest often enough to
     * keep the row moving.
     */
    internal fun <T> weightedSample(
        ranked: List<T>,
        count: Int,
        random: Random = Random.Default,
    ): List<T> {
        val pool = ranked.withIndex().toMutableList()
        val picked = mutableListOf<T>()
        while (picked.size < count && pool.isNotEmpty()) {
            val weights = pool.map { (ranked.size - it.index).toDouble() }
            var roll = random.nextDouble() * weights.sum()
            val index = weights.indexOfFirst { roll -= it; roll <= 0 }.coerceAtLeast(0)
            picked += pool.removeAt(index).value
        }
        return picked
    }

    /**
     * [count] artists from [ranked], preferring names that were not on the
     * previous row.
     *
     * The fresh part of the chart is sampled first, weighted toward its top as
     * [weightedSample] does; only if there are too few fresh names does the
     * row fall back to the ones it just showed. That is what makes the row
     * change between builds without wandering off the listener's taste: a new
     * face from the same chart rather than a stranger.
     */
    internal fun selectArtists(
        ranked: List<ArtistRef>,
        count: Int,
        recent: Set<String>,
        random: Random = Random.Default,
    ): List<ArtistRef> {
        if (ranked.isEmpty() || count <= 0) return emptyList()
        val fresh = ranked.filter { it.browseId !in recent }
        val stale = ranked.filter { it.browseId in recent }
        val picked = weightedSample(fresh, count, random).toMutableList()
        if (picked.size < count) {
            picked += weightedSample(stale, count - picked.size, random)
        }
        return picked.distinctBy { it.browseId }
    }

    /**
     * [cards] with one card per artist, first come first served. A card with no
     * artist — a mood, a station, a mix — always passes, since it names nobody
     * to duplicate. [preUsed] is for the lead, which is drawn before these and
     * whose artist must not appear again.
     */
    internal fun onePerArtist(
        cards: List<TopPick?>,
        preUsed: Set<String> = emptySet(),
    ): List<TopPick> {
        val used = preUsed.toMutableSet()
        return cards.mapNotNull { card ->
            if (card == null) {
                null
            } else {
                val artist = card.artistName?.let(::normalizedArtistName)
                if (artist == null || used.add(artist)) card else null
            }
        }
    }

    /** The queue a card starts. Never called for [TopPickKind.LATEST_RELEASE], which opens a page. */
    suspend fun queue(pick: TopPick): Result<List<Song>> {
        if (pick.kind == TopPickKind.MOOD) return moodQueue(pick)
        val target = pick.watch ?: return Result.failure(IllegalStateException("no queue behind ${pick.kind}"))
        if (pick.kind == TopPickKind.PERSONAL_STATION || pick.kind == TopPickKind.DISCOVERY_STATION) {
            return freshStation(pick, target)
        }
        return YtMusicRepository.watchQueue(target)
    }

    /**
     * A Made for You station that sounds different on every tap.
     *
     * My Supermix and Discover Mix are rebuilt by YouTube about once a day
     * and come back in the same order every time they're asked for, so
     * played as they are, the station opened on the same songs every time.
     * Here the mix is the core — a random half of it — blended with the
     * radios of a few tracks drawn at random from the listener's history, and
     * the whole thing shuffled.
     *
     * A Discovery Station leaves out everything already in that history (and
     * the seed artist, when it's built off an artist's Mix rather than
     * Discover Mix), so what it adds stays new to the listener.
     */
    private suspend fun freshStation(pick: TopPick, target: WatchTarget): Result<List<Song>> = coroutineScope {
        val mixAsync = async { YtMusicRepository.watchQueue(target) }
        val history = YtMusicRepository.recentHistory().getOrNull().orEmpty()
        val seeds = history.take(SEED_POOL).shuffled().take(SEED_RADIOS)
        val radios = seeds.map { seed ->
            async {
                YtMusicRepository.watchQueue(WatchTarget(playlistId = "RDAMVM${seed.videoId}", videoId = seed.videoId))
                    .getOrNull().orEmpty()
            }
        }
        val mix = mixAsync.await().getOrElse { failure ->
            if (seeds.isEmpty()) return@coroutineScope Result.failure(failure)
            emptyList()
        }
        val around = radios.awaitAll().flatten()

        val discovery = pick.kind == TopPickKind.DISCOVERY_STATION
        val heard = if (discovery) history.mapTo(HashSet()) { it.videoId } + pick.exclude else emptySet()
        val seedArtist = pick.artistName?.takeIf { discovery }?.lowercase(Locale.ROOT)
        fun keep(song: Song): Boolean =
            song.videoId !in heard &&
                (seedArtist == null || !song.artist.lowercase(Locale.ROOT).contains(seedArtist))
        val core = mix.filter(::keep).shuffled().take(STATION_FROM_MIX)
        val coreIds = core.mapTo(HashSet()) { it.videoId }
        val extra = around.filter { keep(it) && it.videoId !in coreIds }
            .distinctBy { it.videoId }
            .shuffled()
            .take(STATION_SIZE - core.size)
        val station = (core + extra).shuffled()
        Log.d(TAG, "station ${pick.kind}: mix=${mix.size} core=${core.size} radios=${seeds.size} extra=${extra.size}")
        when {
            station.size >= MIN_FILTERED_QUEUE -> Result.success(station)
            mix.isNotEmpty() -> Result.success(mix.shuffled())
            else -> Result.failure(IllegalStateException("${pick.kind} came back empty"))
        }
    }

    /** History tracks a station's extra radios are seeded from: the recent end of it. */
    private const val SEED_POOL = 40
    private const val SEED_RADIOS = 3
    private const val STATION_FROM_MIX = 30
    private const val STATION_SIZE = 60

    // ---- Cards --------------------------------------------------------------

    private class ArtistCard(val page: ArtistPage, val browseId: String) {
        val name: String get() = page.name.orEmpty()

        /**
         * The page's "Fans might also like", by name, without the artist
         * themselves — YouTube can list a second channel of the same person
         * there — and without repeats. A few more than a card shows, so an
         * artist Apple has no photo of can be passed over.
         */
        val relatedNames: List<String> get() = related.keys.toList()

        /** [relatedNames] → each one's channel, which their Apple photo is checked against. */
        val related: Map<String, String> by lazy {
            val own = normalizedArtistName(name)
            page.sections
                .firstOrNull { shelf -> shelf.items.isNotEmpty() && shelf.items.all { it.browseId?.startsWith("UC") == true } }
                ?.items.orEmpty()
                .filter { it.browseId != browseId }
                .filter { normalizedArtistName(it.title).let { key -> key.isNotEmpty() && key != own } }
                .distinctBy { normalizedArtistName(it.title) }
                .take(RELATED_CANDIDATES)
                .associate { it.title to it.browseId!! }
        }
    }

    private const val RELATED_CANDIDATES = 4
    private const val PHOTO_LOOKUPS_AT_ONCE = 4

    /**
     * Apple Music photos for [artists] and the people their fans also play, by
     * name; an artist Apple has none of (or none provably theirs) is left out.
     * A card's own artist is checked against the page already in hand; a
     * related one's page is fetched only if their photo isn't known yet.
     */
    private suspend fun applePhotos(artists: List<ArtistCard>): Map<String, String> = coroutineScope {
        val catalogues = LinkedHashMap<String, suspend () -> Collection<String>>()
        artists.forEach { artist -> catalogues.putIfAbsent(artist.name) { AppleCatalogue.titlesOf(artist.page) } }
        artists.forEach { artist ->
            artist.related.forEach { (name, channel) ->
                catalogues.putIfAbsent(name) {
                    YtMusicRepository.artistLanding(channel).getOrNull()?.let(AppleCatalogue::titlesOf).orEmpty()
                }
            }
        }
        val limiter = Semaphore(PHOTO_LOOKUPS_AT_ONCE)
        catalogues.map { (name, catalogue) ->
            async { limiter.withPermit { AppleArtistPhotos.photoFor(name, catalogue)?.let { name to it } } }
        }.awaitAll().filterNotNull().toMap()
    }

    private fun latestRelease(
        artists: List<ArtistCard>,
        shownPicks: Set<String> = emptySet(),
    ): TopPick? {
        data class Candidate(val rank: Int, val artist: ArtistCard, val item: ShelfItem, val year: Int, val single: Boolean)
        val candidates = artists.flatMapIndexed { rank, artist ->
            // The release shelves are the ones of albums (MPRE… pages). Each is
            // newest first, so only its lead card is a candidate.
            artist.page.sections
                .mapNotNull { shelf -> shelf.items.firstOrNull()?.takeIf { it.browseId?.startsWith("MPRE") == true } }
                .map { item ->
                    Candidate(rank, artist, item, yearOf(item.subtitle), SINGLE.containsMatchIn(item.subtitle))
                }
        }
        // Newest year first. Within a year a single wins: a bare-year "album"
        // on a big artist's page is as often one of YouTube's auto-made
        // compilations as a real record, and a single never is.
        val ordered = candidates.sortedWith(
            compareByDescending<Candidate> { it.year }.thenByDescending { it.single }.thenBy { it.rank },
        )
        // The best release the last row didn't already carry; if every
        // candidate is one it carried, the best of them still wins — a row
        // with no lead release is worse than one repeating itself.
        val best = ordered.firstOrNull { candidate ->
            pickSignature(
                TopPickKind.LATEST_RELEASE,
                candidate.artist.name,
                candidate.item.title,
            ) !in shownPicks
        } ?: ordered.firstOrNull() ?: return null
        return TopPick(
            kind = TopPickKind.LATEST_RELEASE,
            title = best.item.title,
            subtitle = best.item.subtitle,
            artistName = best.artist.name,
            images = listOfNotNull(best.item.thumbnailUrl),
            browseId = best.item.browseId,
        )
    }

    private fun personalStation(mixes: Map<Mix, ShelfItem>, history: List<Song>, local: LocalTaste): TopPick? {
        val watch = mixes[Mix.SUPERMIX]?.watchTarget()
            // No Supermix (signed out, or a feed without one): a radio off the
            // track the listener plays most, which is the same idea built by hand.
            ?: (local.songs.firstOrNull() ?: history.firstOrNull())?.let { song ->
                WatchTarget(playlistId = "RDAMVM${song.videoId}", videoId = song.videoId)
            }
            ?: return null
        return TopPick(kind = TopPickKind.PERSONAL_STATION, watch = watch)
    }

    private fun moodPick(now: LocalDateTime, local: LocalTaste, random: Random = Random.Default): TopPick =
        TopPick(
            kind = TopPickKind.MOOD,
            mood = moodFor(now, random),
            hints = if (local.genres.isNotEmpty()) {
                local.genres.map { it.lowercase(Locale.ROOT) }.distinct()
            } else {
                regionHints()
            },
        )

    private fun andSimilar(artist: ArtistCard, photos: Map<String, String>): TopPick? {
        val radio = artist.page.radio ?: return null
        // No Apple photo of the artist, no card: the big circle is the card.
        val face = photos[artist.name] ?: return null
        val related = artist.relatedNames
            .mapNotNull { photos[it] }
            // Two names can share one photo; one face per circle.
            .filter { it != face }
            .distinct()
            .take(2)
        return TopPick(
            kind = TopPickKind.ARTIST_AND_SIMILAR,
            title = artist.name,
            artistName = artist.name,
            artistBrowseId = artist.browseId,
            images = listOf(face) + related,
            watch = radio,
        )
    }

    private fun featured(artist: ArtistCard, photos: Map<String, String>): TopPick? {
        val shuffle = artist.page.shuffle ?: artist.page.radio ?: return null
        val face = photos[artist.name] ?: return null
        return TopPick(
            kind = TopPickKind.FEATURED_ARTIST,
            title = artist.name,
            subtitle = artist.page.monthlyListenerCount ?: artist.page.subscriberCountText.orEmpty(),
            artistName = artist.name,
            artistBrowseId = artist.browseId,
            images = listOf(face),
            watch = shuffle,
        )
    }

    private fun discoveryStation(
        mixes: Map<Mix, ShelfItem>,
        artists: List<ArtistCard>,
        history: List<Song>,
    ): TopPick? {
        mixes[Mix.DISCOVER]?.watchTarget()?.let { watch ->
            return TopPick(kind = TopPickKind.DISCOVERY_STATION, watch = watch)
        }
        // No Discover Mix: the top artist's Mix with everything already heard
        // filtered out at play time — see [queue].
        val seed = artists.firstOrNull() ?: return null
        val radio = seed.page.radio ?: return null
        return TopPick(
            kind = TopPickKind.DISCOVERY_STATION,
            artistName = seed.name,
            watch = radio,
            exclude = history.take(200).map { it.videoId },
        )
    }

    // ---- Artists ------------------------------------------------------------

    /**
     * The listener's artists, best first. Each history row counts once, with
     * a little extra the more recent it is; the app's own chart adds a smaller
     * share by position. Only artists with a channel id take part — a card
     * needs the page, and a bare name would need a search to find one.
     */
    internal fun rankArtists(
        history: List<Song>,
        local: List<ArtistRef>,
        affinity: Map<String, Double> = emptyMap(),
    ): List<ArtistRef> {
        val scores = LinkedHashMap<String, Pair<String, Double>>()
        fun credit(id: String?, name: String, weight: Double) {
            if (id == null || !id.startsWith("UC") || name.isBlank()) return
            if (name.equals("Various Artists", ignoreCase = true)) return
            val (_, score) = scores[id] ?: (name to 0.0)
            scores[id] = name to score + weight
        }
        // The account's history is the strongest signal: every row counts
        // once, with a little extra the more recent it is.
        history.forEachIndexed { index, song ->
            val recency = 1.0 - index.toDouble() / history.size.coerceAtLeast(1)
            val lead = song.artists.firstOrNull { it.browseId != null }
            if (lead != null) credit(lead.browseId, lead.name, 1.0 + recency * 0.5)
            else credit(song.artistId, song.artist, 1.0 + recency * 0.5)
        }
        // The app's own chart is the second opinion, and all there is signed
        // out. It is also the only signal that keeps score while history is
        // unavailable, which is why it feeds [updateAffinity] too.
        local.forEachIndexed { index, artist ->
            credit(artist.browseId, artist.name, (local.size - index).toDouble() * 0.5)
        }
        // Affinity is the long memory: it was built from past history and
        // charts, decayed a little each build, and only reinforces artists
        // still present in one of today's signals. A name we no longer have a
        // channel or spelling for is dropped rather than guessed at.
        if (affinity.isNotEmpty()) {
            scores.entries.toList().forEach { (id, value) ->
                val bonus = affinity[id] ?: return@forEach
                if (bonus <= 0.0) return@forEach
                scores[id] = value.first to value.second + bonus * AFFINITY_WEIGHT
            }
        }
        return scores.entries
            .sortedByDescending { it.value.second }
            .map { ArtistRef(name = it.value.first, browseId = it.key) }
    }

    /**
     * The next build's affinity map: yesterday's scores decayed, then each
     * artist in [history] credited by how recently they were heard and each
     * artist in the local chart credited by position and play count.
     *
     * Decaying before crediting is what makes it learn rather than total: a
     * month of steady listening stays near the top, a burst of one album fades
     * back over a few builds, and the row follows.
     */
    internal fun updateAffinity(
        previous: Map<String, Double>,
        history: List<Song>,
        local: LocalTaste,
    ): Map<String, Double> {
        val next = LinkedHashMap<String, Double>()
        previous.forEach { (id, score) ->
            if (id.startsWith("UC") && score > 0.0) next[id] = score * AFFINITY_DECAY
        }
        history.forEachIndexed { index, song ->
            val id = song.artists.firstOrNull { it.browseId != null }?.browseId
                ?: song.artistId
            if (id == null || !id.startsWith("UC")) return@forEachIndexed
            val recency = 1.0 - index.toDouble() / history.size.coerceAtLeast(1)
            next[id] = (next[id] ?: 0.0) + 1.0 + recency * 0.75
        }
        local.artists.forEachIndexed { index, artist ->
            val id = artist.browseId?.takeIf { it.startsWith("UC") } ?: return@forEachIndexed
            val position = (local.artists.size - index).toDouble()
            val plays = local.artistPlays[id]?.coerceAtMost(PLAYS_CAP)?.toDouble() ?: 0.0
            next[id] = (next[id] ?: 0.0) + position * 0.5 + plays * 0.2
        }
        return next.entries
            .filter { it.value > 0.01 }
            .sortedByDescending { it.value }
            .take(AFFINITY_LIMIT)
            .associate { it.key to it.value }
    }

    /**
     * The memory the next build reads. The picks just drawn and the artists
     * they were built from are named first, then what was already remembered;
     * the list is trimmed to [RECENT_LIMIT] so it stays a rotation window
     * rather than a permanent ban.
     */
    private fun recentAfter(
        picks: List<TopPick>,
        artists: List<ArtistRef>,
        previous: List<String>,
    ): List<String> {
        val fresh = buildList {
            addAll(picks.map(::pickSignature))
            addAll(artists.mapNotNull { it.browseId?.takeIf { id -> id.startsWith("UC") } }
                .map { ARTIST_PREFIX + it })
        }
        return (fresh + previous).distinct().take(RECENT_LIMIT)
    }

    // ---- Mixes --------------------------------------------------------------

    private enum class Mix { SUPERMIX, DISCOVER, NEW_RELEASE }

    /**
     * The account's mixes. All of them are `RDTMAK…` playlists, so the id says
     * "a mix" but not which; the title does, in English. In another interface
     * language only the Supermix is placed, as the lead mix, which is where
     * YouTube puts it.
     */
    private suspend fun findMixes(homeShelves: List<HomeShelf>): Map<Mix, ShelfItem> {
        val onHome = homeShelves.flatMap { it.items }.filter { it.isMix() }
        val mixes = onHome.takeIf { it.isNotEmpty() }
            ?: YtMusicRepository.mixedForYou().getOrNull().orEmpty().filter { it.isMix() }
        if (mixes.isEmpty()) return emptyMap()
        val found = mutableMapOf<Mix, ShelfItem>()
        mixes.forEach { item ->
            val title = item.title.lowercase(Locale.ROOT)
            val kind = when {
                "supermix" in title -> Mix.SUPERMIX
                "discover" in title -> Mix.DISCOVER
                "new release" in title -> Mix.NEW_RELEASE
                else -> null
            }
            if (kind != null) found.putIfAbsent(kind, item)
        }
        if (found.isEmpty()) found[Mix.SUPERMIX] = mixes.first()
        return found
    }

    private fun ShelfItem.isMix(): Boolean =
        browseId?.removePrefix("VL")?.startsWith("RDTMAK") == true

    private fun ShelfItem.watchTarget(): WatchTarget? =
        browseId?.removePrefix("VL")?.let { WatchTarget(playlistId = it) }

    // ---- Moods --------------------------------------------------------------

    /**
     * A mood at random, leaning on the hour: most of the time one that suits
     * it (Focus mid-morning, Love late in the evening), sometimes any of
     * them. Only Apple's seven Find Your Mood moods, as on Apple Music's own
     * Top Picks — the activities live in Find Your Mood's Show all.
     */
    fun moodFor(now: LocalDateTime, random: Random = Random.Default): TopPickMood {
        val suited = when (now.hour) {
            in 5..8 -> listOf(TopPickMood.ENERGY, TopPickMood.FEEL_GOOD, TopPickMood.FOCUS)
            in 9..11 -> listOf(TopPickMood.FOCUS, TopPickMood.FEEL_GOOD, TopPickMood.ENERGY)
            in 12..16 -> listOf(TopPickMood.FEEL_GOOD, TopPickMood.FOCUS, TopPickMood.ENERGY, TopPickMood.RELAX)
            in 17..19 -> listOf(TopPickMood.ENERGY, TopPickMood.FEEL_GOOD, TopPickMood.RELAX)
            in 20..22 -> listOf(TopPickMood.LOVE, TopPickMood.RELAX, TopPickMood.HEARTBREAK, TopPickMood.FEEL_GOOD)
            else -> listOf(TopPickMood.RELAX, TopPickMood.FEELING_BLUE, TopPickMood.HEARTBREAK, TopPickMood.LOVE)
        }
        return if (random.nextFloat() < 0.7f) suited.random(random)
        else TopPickMood.entries.filter { it.isCoreMood }.random(random)
    }

    /**
     * A mood's queue: the mood's own playlists, played as they are and
     * shuffled together. Not a playlist *radio* — a radio wanders off to
     * whatever sounds like the seed, and a Love station drifted into plain
     * feel-good pop within a few tracks.
     *
     * The category is shelves of playlists by scene ("Romantic Bollywood &
     * Indian", "Pop romance", …). A shelf naming the listener's own scene
     * wins; two of its playlists are drawn at random and mixed.
     */
    private suspend fun moodQueue(pick: TopPick): Result<List<Song>> = coroutineScope {
        val mood = pick.mood ?: return@coroutineScope Result.failure(IllegalStateException("mood card without a mood"))
        val shelves = YtMusicRepository.moodGenreShelves(TopPickMood.CATEGORY_BROWSE_ID, mood.params)
            .getOrElse { return@coroutineScope Result.failure(it) }
        val playlists = { shelf: HomeShelf -> shelf.items.filter { it.browseId?.startsWith("VL") == true } }
        val candidates = shelves.filter { playlists(it).isNotEmpty() }
        val score = { shelf: HomeShelf ->
            val title = shelf.title.lowercase(Locale.ROOT)
            2 * mood.shelfWords.count { it in title } + pick.hints.count { it.isNotBlank() && it in title }
        }
        val best = candidates.maxOfOrNull(score)
            ?: return@coroutineScope Result.failure(IllegalStateException("no playlists for $mood"))
        // With no scene in common, any shelf of the mood will do.
        val shelf = candidates.filter { score(it) == best }.random()
        val chosen = playlists(shelf).take(6).shuffled().take(MOOD_PLAYLISTS)
        val songs = chosen.map { item ->
            async {
                val playlistId = item.browseId!!.removePrefix("VL")
                // As a watch queue, so YouTube hands over each official video's
                // song version directly; the playlist page only lists videos.
                YtMusicRepository.playlistAsAudio(playlistId).getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: YtMusicRepository.browseSongs(item.browseId!!).getOrNull()?.songs.orEmpty()
            }
        }.awaitAll().flatten()
            // A row YouTube couldn't pair stays the video, and plays as one;
            // the player menu's version switch turns it into the song.
            .distinctBy { it.videoId }
            .shuffled()
            .take(MOOD_QUEUE)
        if (songs.isEmpty()) Result.failure(IllegalStateException("$mood playlists were empty"))
        else Result.success(songs)
    }

    private const val MOOD_PLAYLISTS = 3
    private const val MOOD_QUEUE = 60

    /**
     * A mood station for a Find Your Mood tile — the same queue the Mood for
     * You card plays, steered toward the listener's scene by [hints].
     */
    fun moodStation(mood: TopPickMood, hints: List<String> = regionHints()): TopPick =
        TopPick(kind = TopPickKind.MOOD, mood = mood, hints = hints)

    fun regionHints(): List<String> = when (Locale.getDefault().country) {
        "IN" -> listOf("bollywood", "indian", "hindi", "punjabi", "desi")
        "PK" -> listOf("pakistani", "urdu", "punjabi")
        "KR" -> listOf("k-pop", "korean")
        "JP" -> listOf("j-pop", "japanese")
        "BR" -> listOf("brazil", "sertanejo", "funk")
        "MX", "ES", "AR", "CO", "CL", "PE" -> listOf("latin", "latino", "reggaeton")
        else -> emptyList()
    }

    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val SINGLE = Regex("""\b(Single|EP)\b""")

    private fun yearOf(subtitle: String): Int =
        YEAR.findAll(subtitle).lastOrNull()?.value?.toIntOrNull() ?: 0

    // ---- Memory -------------------------------------------------------------

    /**
     * What one pick is called in [Build.recent]: kind, artist and title, in a
     * form that survives the feed's spelling and capitalisation drifting.
     */
    private fun pickSignature(pick: TopPick): String = pickSignature(
        kind = pick.kind,
        artist = pick.artistName.orEmpty(),
        title = pick.title,
    )

    private fun pickSignature(kind: TopPickKind, artist: String, title: String): String =
        PICK_PREFIX + kind.name + ":" + normalizedArtistName(artist) + ":" + title.trim().lowercase(Locale.ROOT)

    // ---- Storage ------------------------------------------------------------

    /** A day's row as stored on disk, so Home can paint it before any request. */
    @Serializable
    data class Stored(
        val listener: String?,
        /** The hour it was built in, e.g. `2026-10-21T15`. */
        val day: String,
        val picks: List<TopPick>,
        /** [AppleArtistPhotos]' answers, misses included, so the next build doesn't ask again. */
        val photos: Map<String, String> = emptyMap(),
        /** Artists the listener actually plays, decayed each build — see [updateAffinity]. */
        val affinity: Map<String, Double> = emptyMap(),
        /** Artists and picks the last rows carried, so the next one rotates — see [recentAfter]. */
        val recent: List<String> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(stored: Stored): String = json.encodeToString(Stored.serializer(), stored)

    fun decode(text: String): Stored? = runCatching { json.decodeFromString(Stored.serializer(), text) }.getOrNull()
}
