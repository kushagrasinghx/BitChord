package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import kotlin.math.abs
import java.text.Normalizer
import java.util.Locale

/**
 * Decides whether one catalogue's track is the same recording as another's,
 * and what to ask that catalogue for in the first place.
 *
 * Split out of [SourceResolver] because it is the only part of the source
 * layer that is a judgement rather than plumbing, and because both of its
 * failure modes are silent:
 *
 *  - **Too loose** and the wrong recording plays under the right title — a
 *    cover, a remix, an hour-long loop — with nothing on screen to say so.
 *  - **Too strict** and the module the user configured is quietly never used,
 *    which is what "Paniyon Sa (From "Satyamev Jayate")" by Atif Aslam did
 *    against a catalogue holding the same audio as "Paniyon Sa" by
 *    Atif Aslam, Tulsi Kumar.
 *
 * The way out of both is to be explicit about *what part of a title carries
 * identity*. Services disagree constantly about the packaging — the film a
 * song is from, the "Official Audio" tag, which of the credited singers make
 * it into the title — and agree about the recording underneath. So the title
 * is taken apart into three pieces:
 *
 *  - [TitleParts.words], the title proper. Must agree exactly.
 *  - [TitleParts.versions], the words that mean *a different take* — remix,
 *    live, acoustic. Must agree exactly, in both directions: "Song (Live)"
 *    is not "Song", and neither is the other way round.
 *  - [TitleParts.context], everything else thrown away with the brackets.
 *    Never a veto, only a tie-break, because one service writing the film
 *    name in the title is not a disagreement about the audio.
 *
 * Artist and duration are then checked against that: a shared credit is
 * required when both sides name one, and a runtime far from the one asked for
 * rules a candidate out however well its title reads.
 */
object TrackMatcher {

    /** The recording being looked for, as much of it as the queue knows. */
    data class Target(
        val title: String,
        val artist: String = "",
        /** Runtime in whole seconds; null when the queue row never carried one. */
        val durationSec: Int? = null,
        /** Release name, when the queue knows it. Used to separate catalogue collisions. */
        val album: String? = null,
        /** Explicit/clean edition, null when the originating catalogue did not say. */
        val isExplicit: Boolean? = null,
        /** Music-video timing includes visual intros/outros that catalogue audio omits. */
        val isVideo: Boolean = false,
    )

    fun targetOf(song: Song) = Target(
        song.title,
        song.artist,
        secondsOf(song.durationText),
        song.albumName,
        song.isExplicit,
        song.isVideo,
    )

    // ── Asking ──────────────────────────────────────────────────────────────

    /**
     * What to put to a source's search box, best query first.
     *
     * The raw title is deliberately *not* one of them. A YouTube title carries
     * the packaging — `Paniyon Sa (From "Satyamev Jayate")` — and handing that
     * verbatim to a catalogue that lists the track as `Paniyon Sa` is asking it
     * to match on words it has never stored. Most search backends score that as
     * a poor hit or no hit at all, and the track was then written off as
     * missing before any of the matching below ever ran.
     *
     * Two queries, not one: the second drops the artist, for the catalogues
     * that credit a track to the composer or the film rather than the singer
     * and would otherwise score every result down. A kana title gets a third,
     * in the other script (below).
     */
    fun queries(target: Target): List<String> {
        val title = searchableTitle(target.title, target.artist)
        if (title.isBlank()) return emptyList()
        val artist = primaryArtist(target.artist)
        val out = if (artist.isBlank()) mutableListOf(title) else mutableListOf("$title $artist", title)
        // The other script, asked once and without the artist: a pure-katakana
        // title ("コイコガレ") never meets its romaji-filed row ("Koi Kogare")
        // when only one script is asked for, and neither index answers the
        // other script of a transliterated pair ("コイコガレ - koikogare").
        // One extra query, not a second pair: every query is a search on every
        // source, and the download lookup budget is sized off the count.
        // Romaji is skipped when kana leaves non-Latin behind (kanji has no
        // reading) — a half-garbled query helps nobody.
        val latin = romajiOf(title).trim()
        val otherScript = latin.takeIf { it.isNotBlank() && it != title && it.all { c -> c in LATIN_QUERY_CHARS } }
            ?: scriptMates(target.title).firstOrNull { it.isNotBlank() && it != title }
        otherScript?.let { out += it }
        return out.distinct()
    }

    /** The title with the packaging taken off, version markers kept. */
    internal fun searchableTitle(title: String, artist: String = ""): String =
        parseTitle(title, artist).let { (it.words + it.versions).joinToString(" ") }

    /** The first credited artist — who a catalogue is most likely to file the track under. */
    internal fun primaryArtist(artist: String): String {
        val primary = normalize(artist).split(ARTIST_SEPARATORS).firstOrNull()?.trim().orEmpty()
        return primary.takeUnless { it in YOUTUBE_TYPE_LABELS }.orEmpty()
    }

    /** Whether both credits name at least one of the same artists. */
    fun sharesArtist(wanted: String, got: String): Boolean {
        val want = artistNames(wanted)
        val have = artistNames(got)
        return want.isNotEmpty() && have.isNotEmpty() &&
                want.any { w -> have.any { h -> sameArtist(w, h) } }
    }

    // ── Judging ─────────────────────────────────────────────────────────────

    /**
     * The best of [candidates] that is genuinely [target], or null if none is.
     *
     * Best, not first. A search for a track routinely answers with the single,
     * the album cut, a sped-up edit and a karaoke version, in whatever order
     * the backend felt like — and taking the first acceptable one means the
     * ranking of somebody else's search engine decides which copy plays.
     * Scoring them all and taking the top lets the runtime and the fuller
     * artist credit break that tie instead.
     */
    fun best(candidates: List<Song>, target: Target): Song? =
        ranked(candidates, target).firstOrNull()

    /**
     * The catalogue counterpart for a music-video upload selected explicitly
     * by the listener.
     *
     * A video and the song it promotes can legitimately differ by well over a
     * minute: the video includes an intro, an outro and sometimes dialogue.
     * The ordinary source matcher must reject that gap because it is choosing
     * a stream without anyone watching it. The player audio switch is a
     * different contract: it asks YouTube Music's *Songs* shelf for the
     * official release of a known video. Here an exact recording title,
     * identical version markers and a shared artist are enough to establish
     * that relationship; duration only ranks equivalent releases and never
     * vetoes one.
     *
     * This remains deliberately stricter than a search engine's first row.
     * A cover, remix or karaoke version still cannot cross the switch just
     * because it happens to share a title.
     */
    fun bestOfficialAudioForVideo(candidates: List<Song>, target: Target): Song? {
        val wanted = parseTitle(target.title, target.artist)
        if (wanted.core.isEmpty()) return null
        return candidates
            .mapNotNull { candidate ->
                val got = parseTitle(candidate.title, candidate.artist)
                if (wanted.core != got.core || wanted.versions != got.versions) return@mapNotNull null
                val artist = artistScore(target.artist, candidate.artist) ?: return@mapNotNull null
                val duration = target.durationSec?.let { expected ->
                    secondsOf(candidate.durationText)?.let { actual -> -abs(expected - actual) }
                        ?: -120
                } ?: 0
                candidate to (artist * 1_000 + duration)
            }
            .sortedByDescending { it.second }
            .firstOrNull()
            ?.first
    }

    /**
     * The music-video counterpart for a catalogue track selected explicitly
     * by the listener — [bestOfficialAudioForVideo] in the other direction.
     * A video's runtime includes its visual intro/outro and can run well
     * past [best]'s drift window, so exact title/version plus a shared
     * artist establishes the relationship and duration only ranks.
     */
    fun bestOfficialVideoForAudio(candidates: List<Song>, target: Target): Song? =
        bestOfficialAudioForVideo(candidates, target)

    /**
     * Strict convert-to-video match: the OFFICIAL video or nothing.
     *
     * [best] is deliberately looser — a different credit can still win on an
     * exact runtime (film catalogues credit composer vs singer), and a blank
     * credit scores zero instead of failing. On the video shelf both holes
     * admit a third-party cover: it mimics the runtime to the second and
     * often carries no artist field at all, so "Starboy" converted to a
     * stranger's upload while the official video existed. Here a shared
     * artist is mandatory (channel spellings like "TheWeekndVEVO" /
     * "The Weeknd - Topic" count as the artist), the title core and version
     * markers must agree exactly, cover/tribute/karaoke wording anywhere in
     * the listing is a veto, and duration must sit inside the video-drift
     * window. No match is a normal answer: staying on audio beats playing
     * somebody else's video.
     */
    fun bestStrictVideo(candidates: List<Song>, target: Target): Song? {
        val scored = candidates.mapNotNull { c ->
            strictVideoScore(c, target)?.let { c to it }
        }.filter { it.second >= 500 }
        // Credited artist-channel matches first; blank-credit / label
        // admissions are fallback only, so a blank "(Official Video)"
        // fake can never beat the bare official MV (Circles).
        val credited = scored.filter { sharesArtistStrict(target.artist, it.first.artist) }
        return (credited.ifEmpty { scored }).maxByOrNull { it.second }?.first
    }

    /**
     * Official lyrics-video fallback, used only when no official music
     * video exists (Krishna: TIT FOR TAT played a stranger's lyrics
     * upload while Tate's own official lyrics video sat on her page).
     * The word "official" alone proves nothing — a third-party upload
     * titles itself that too — so the credit/channel must be the artist
     * (VEVO/Topic spellings count), or the row must come off the artist's
     * own Videos shelf ([fromArtistList], provenance search cannot give).
     * Exact core title, lyrics wording present, every other wrong-take
     * word still a veto, runtime close: a lyrics video is the audio cut
     * with words on it, so it does not get the MV intro drift allowance.
     */
    fun officialLyricsVideoScore(
        candidate: Song,
        target: Target,
        fromArtistList: Boolean = false,
    ): Int? {
        val wanted = parseTitle(target.title, target.artist)
        if (wanted.core.isEmpty() || target.artist.isBlank()) return null
        val got0 = parseTitle(candidate.title, candidate.artist)
        val got1 = if (coreEq(wanted, got0)) got0
            else parseTitle(candidate.title, target.artist)
        val got = if (coreEq(wanted, got1)) got1
            else parseTitle(candidate.title, target.artist + ", " + candidate.artist)
        if (!coreEq(wanted, got)) return null
        val listing = normalize(candidate.title + " " + candidate.artist)
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        if ("lyric" !in listing && "lyrics" !in listing) return null
        if (listing.any {
                it in VIDEO_REJECT_WORDS && it !in setOf("lyric", "lyrics") &&
                    it !in wanted.versions && it !in wanted.words
            }) return null
        val credited = sharesArtistStrict(target.artist, candidate.artist)
        if (!credited && !fromArtistList) return null
        val drift = target.durationSec?.let { expected ->
            secondsOf(candidate.durationText)?.let { abs(expected - it) }
        }
        if (drift != null && drift > 90) return null
        val official = if ("official" in listing) 200 else 0
        val provenance = if (fromArtistList) 200 else 0
        return 400 + official + provenance + (if (credited) 100 else 0) -
            minOf(drift ?: 30, 60)
    }

    fun bestOfficialLyricsVideo(candidates: List<Song>, target: Target): Song? =
        candidates.mapNotNull { c ->
            officialLyricsVideoScore(c, target)?.let { c to it }
        }.maxByOrNull { it.second }?.first

    /** Strict score for one candidate, null = rejected. Pairing is scored
     *  against search with this, never trusted by fiat: a stripped-title
     *  live pair (SNL Blinding Lights) must lose to explicit official MV. */
    fun strictVideoScore(candidate: Song, target: Target): Int? {
        val wanted = parseTitle(target.title, target.artist)
        if (wanted.core.isEmpty() || target.artist.isBlank()) return null
        return run {
                // "The Weeknd - Starboy ft. Daft Punk (Official Video)":
                // parsing with the channel credit keeps the artist as the
                // title core and the official video is rejected. Re-parse
                // with the wanted artist so the dash head is recognised;
                // the credit gate below still rejects stranger channels.
                val got0 = parseTitle(candidate.title, candidate.artist)
                // "G-Eazy & Halsey - Him & I (Official Music Video)": the
                // dash head names BOTH credited artists, but the channel
                // credit is only one of them, so neither parse alone
                // recognised the head as the artist and the official
                // video was rejected. Re-parse with the full credit
                // (target + channel) so artist-order / feat. heads meet.
                val got1 = if (coreEq(wanted, got0)) got0
                    else parseTitle(candidate.title, target.artist)
                val got = if (coreEq(wanted, got1)) got1
                    else parseTitle(candidate.title, target.artist + ", " + candidate.artist)
                val listingWords = normalize(candidate.title + " " + candidate.artist)
                    .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
                val listing = listingWords.toSet()
                val drift = target.durationSec?.let { expected ->
                    secondsOf(candidate.durationText)?.let { abs(expected - it) }
                }
                // Label-channel official upload: "Xyz (Official Music Video)
                // Real Boss | Hip Hop Rap" on THUG NATION STUDIOS. The title
                // core reads "xyz real boss" (song + artist trailing) and the
                // channel is the label, not the artist, so both ordinary gates
                // rejected the artist's own video. Admit only the tight shape:
                // exact song words + exact artist words, the full official
                // phrase, runtime within 15s, no reject words (checked below).
                val artistWords = artistNames(target.artist).flatten()
                // General label shapes, not one song: song+artist or
                // artist+song trailing/leading without a dash, and the
                // exact-core upload on a label channel that names the
                // artist in its title ("Song - Artist (Official Video)"
                // on a label). All still need the official phrase, the
                // artist named, a close runtime, and no reject words.
                val officialPhrase = normalize(candidate.title).let {
                    it.contains("official music video") || it.contains("official video") ||
                        it.contains("music video")
                }
                val labelOfficial = officialPhrase && drift != null && drift <= 90 && (
                    got.words == wanted.words + artistWords ||
                    got.words == artistWords + wanted.words ||
                    got.words.take(wanted.words.size + artistWords.size) == wanted.words + artistWords ||
                    (coreEq(wanted, got) && artistWords.isNotEmpty() &&
                        artistWords.all { it in listing })
                    )
                // "(Official Video Version)" / "(Radio Edit)" packaging is
                // not a different take; version/edit alone never vetoes.
                val gotVersions = got.versions - setOf("version", "edit")
                if ((!coreEq(wanted, got) && !labelOfficial) ||
                    !wanted.versions.containsAll(gotVersions)
                ) return@run null
                // Video-shelf rows often carry no artist field at all (the
                // channel is the credit, and it is dropped): "Starboy
                // (Official Video)" then failed the shared-artist gate and
                // convert said no video version exists. A blank credit is
                // admitted only when the listing itself says official and
                // the core title already matched exactly above.
                val blankCreditOfficial = (candidate.artist.isBlank() ||
                    candidate.artist.equals("Unknown artist", ignoreCase = true)) &&
                    "official" in normalize(candidate.title).split(WORD_SPLIT)
                        .map { it.replace(NON_ALNUM, "") }
                // The credit/channel must be the artist. The title naming
                // the artist proves nothing: reuploads title themselves
                // "(8D AUDIO) - The Weeknd | Starboy" under a stranger
                // channel ("3D Music") and converted to that instead of
                // the official video.
                if (!blankCreditOfficial && !labelOfficial &&
                    !sharesArtistStrict(target.artist, candidate.artist)
                ) return@run null
                // A reject word that is part of the song's own title
                // ("Live Your Life", "Take Cover") is not a wrong take.
                if (listing.any {
                        it in VIDEO_REJECT_WORDS && it !in wanted.versions &&
                            it !in wanted.words
                    }) {
                    return@run null
                }
                // A long dialogue intro can push a genuine official MV
                // past the drift window (Starboy already runs +43s).
                // Duration only vetoes when the listing is not explicit:
                // official-music-video wording on the artist's own
                // channel with an exact core is identity enough.
                val explicitOfficial = normalize(candidate.title)
                    .contains("official music video") &&
                    sharesArtistStrict(target.artist, candidate.artist)
                // Long visual intro/outro: Without Me MV runs ~2min past
                // the audio, Dusk radio-edit ~98s. Evidence (OMV type,
                // official phrase, bare artist-title) exempts drift up
                // to a hard cap; beyond that it is a loop/compilation.
                val driftEvidence = candidate.isOfficialVideoType ||
                    explicitOfficial || officialPhrase ||
                    (candidate.isVideo && sharesArtistStrict(target.artist, candidate.artist))
                if (drift != null && drift > VIDEO_DURATION_LIMIT_SEC &&
                    !(driftEvidence && drift <= 240)
                ) return@run null
                // "Official music video" and a VEVO channel outrank a generic
                // "official" upload; a blank credit admitted on the word
                // official alone ranks below every artist-channel match, so
                // it can never beat the artist's own video (52 Bars shape).
                val officialMusicVideo =
                    if (normalize(candidate.title).contains("official music video")) 2_000 else 0
                val vevo = if (normalize(candidate.artist).replace(NON_ALNUM, "").endsWith("vevo")) 500 else 0
                val official = if ("official" in listing) 1_000
                    else if (officialPhrase) 800 else 0
                // "Halsey - Without Me" on HalseyVEVO carries no
                // official/music-video wording, and the search shelf
                // normalises the channel credit to plain "Halsey", so
                // wording/VEVO tiers never fired and the >=500 gate
                // rejected the official MV. YouTube's typed video row
                // (OMV/UGC type or its own "Video" label, never a
                // thumbnail guess) is the evidence instead; the plain
                // audio upload is untyped/ATV and stays below the gate.
                val typedVideo = if (candidate.isOfficialVideoType) 800 else 0
                val credit = when {
                    artistNames(target.artist) == artistNames(candidate.artist) -> 400
                    sharesArtistStrict(target.artist, candidate.artist) -> 200
                    labelOfficial -> 50
                    else -> 0
                }
                val credited = artistNames(candidate.artist)
                val exactCredit = credited.isNotEmpty() &&
                    credited.all { it in artistNames(target.artist) }
                val dashHead = DASH.find(normalize(candidate.title))?.let {
                    normalize(candidate.title).substring(0, it.range.first)
                }
                // Bare exact shape: the video shelf also normalises an
                // official MV to just the song title under the plain artist
                // credit — no "Official Music Video" wording, no VEVO
                // channel spelling, no "Artist - Title" dash head, and the
                // OMV type does not always survive the search row. That
                // left credit alone (400 - drift) under the >=500 gate, so
                // convert reported no distinct official video for a video
                // that plainly exists (e.g. a 3:58 MV against 3:19 audio).
                // Exact core (checked above) + exact credit is admitted
                // when something still separates it from a plain audio
                // copy: YouTube typed/labelled it a video, the dash head
                // names the artist ("Halsey - Without Me"), or the runtime
                // drifts past what two copies of one audio master do
                // (>3s of visual intro/outro; the drift veto above still
                // caps an untyped row at the ordinary window). A distinct
                // audio copy at the master's own runtime stays below the
                // gate, and the bonus keeps this below every
                // official-worded upload.
                val dashArtistHead = dashHead != null &&
                    isArtistName(dashHead, target.artist)
                val bareExactTitle = if (
                    exactCredit && drift != null && drift <= 240 &&
                    (candidate.isVideo || candidate.isOfficialVideoType ||
                        dashArtistHead || drift > 3)
                ) 400 else 0
                officialMusicVideo + vevo + official + typedVideo + credit +
                    bareExactTitle - minOf(drift ?: 60, 90)
        }
    }

    /**
     * Whether YouTube's own Song/Video pairing may be trusted for [target].
     * The pairing is authoritative about identity, not about take: it has
     * handed back a live-concert cut for Blinding Lights / New Rules while
     * the official music video existed. Reject only the clear wrong-take
     * shapes (reject words the wanted title doesn't carry, or a title core
     * that is neither the song nor song+artist); duration and channel are
     * not re-judged, so a long-intro official video still passes.
     */
    fun isPlausibleOfficialVideo(candidate: Song, target: Target): Boolean {
        val wanted = parseTitle(target.title, target.artist)
        if (wanted.core.isEmpty()) return false
        val got0 = parseTitle(candidate.title, target.artist)
        val got = if (coreEq(wanted, got0)) got0
            else parseTitle(candidate.title, target.artist + ", " + candidate.artist)
        val listing = normalize(candidate.title + " " + candidate.artist)
            .split(WORD_SPLIT).map { it.replace(NON_ALNUM, "") }.toSet()
        if (listing.any { it in VIDEO_REJECT_WORDS && it !in wanted.versions && it !in wanted.words }) return false
        val artistWords = artistNames(target.artist).flatten()
        return coreEq(wanted, got) || got.words == wanted.words + artistWords ||
            got.words == artistWords + wanted.words
    }

    /** Core equality allowing a leading "the" on either side
     *  ("The Song" filed as "Song" and vice versa). */
    private fun coreEq(a: TitleParts, b: TitleParts): Boolean {
        if (a.core == b.core) return true
        val strip = { p: TitleParts ->
            if (p.words.firstOrNull() == "the") p.words.drop(1).joinToString("") else p.core
        }
        return strip(a) == strip(b) && strip(a).isNotEmpty()
    }

    /** [sharesArtist] plus channel spellings: "TheWeekndVEVO", "X - Topic", "XOfficial". */
    private fun sharesArtistStrict(wanted: String, got: String): Boolean {
        if (got.isBlank()) return false
        if (sharesArtist(wanted, got)) return true
        val squash = { s: String ->
            foldLatin(normalize(s)).replace(NON_ALNUM, "")
                .removeSuffix("vevo").removeSuffix("official").removeSuffix("topic")
        }
        val want = artistNames(wanted).map { squash(it.joinToString("")) }.filter { it.length > 2 }
        val have = squash(got)
        return want.any { it.isNotEmpty() && have == it }
    }

    private val VIDEO_REJECT_WORDS = setOf(
        "cover", "tribute", "karaoke", "instrumental", "remix", "nightcore",
        "sped", "slowed", "reverb", "lofi", "acoustic", "live", "mashup",
        "performance", "concert", "stage", "tour",
        "parody", "reaction", "tutorial", "lesson", "8d", "3d", "8daudio",
        "3daudio", "bass", "boosted", "surround",
        "audio", "lyric", "lyrics", "visualizer", "fan", "unofficial",
        "fancam", "dance", "choreography", "teaser", "trailer", "preview",
        "snippet", "loop", "spedup",
    )

    /**
     * Every candidate that really is [target], most confident first.
     *
     * The whole list rather than the winner, because identity is not the only
     * question worth asking of it: two catalogues can both genuinely hold a
     * recording and offer it at different qualities, and that choice belongs
     * to [SourceResolver], which knows what was asked for. Confidence orders
     * what it is given; it does not get to spend it.
     */
    fun ranked(candidates: List<Song>, target: Target): List<Song> =
        candidates
            .mapNotNull { candidate -> score(candidate, target)?.let { candidate to it } }
            // A runtime-identical cover is only a last-resort explanation for
            // catalogues crediting the same master differently. If this search
            // also returned anything carrying the requested artist, there is
            // no reason to keep the different-artist rows in contention. Apart
            // from preventing covers winning ties, this avoids opening their
            // stream URLs while a correct lossy result waits to be returned.
            .let { scored ->
                val credited = scored.filter { (candidate, _) ->
                    artistScore(target.artist, candidate.artist) != null
                }
                credited.ifEmpty { scored }
            }
            .sortedByDescending { it.second }
            .map { it.first }

    /**
     * How confident this is the same recording, or null when it is not one.
     *
     * Null is the common answer and the safe one: it costs a source its turn,
     * and the next source — ultimately YouTube, which by definition has the
     * track — still plays what the user asked for.
     */
    fun score(candidate: Song, target: Target): Int? {
        val wanted = parseTitle(target.title, target.artist)
        val got = parseTitle(candidate.title, candidate.artist)
        if (wanted.core.isBlank() || got.core.isBlank()) return null
        // Same word, different script: katakana vs romaji is bridged by
        // Hepburn transliteration; kanji has no algorithmic reading and stays
        // exact-only. Past that, a guarded containment absorbs minor
        // punctuation and symbol differences. A bracketed translation is the
        // same title in another script: the bracket word lives in
        // [TitleParts.context], so a core appearing verbatim as the other
        // side's context is accepted — but only across scripts (CJK-only vs
        // Latin), so same-script packaging never rescues a different title.
        val isTitleMatch = when {
            wanted.core == got.core -> true
            romajiOf(wanted.core) == romajiOf(got.core) -> true
            isTranslationMatch(wanted, got) -> true
            wanted.core.length <= 3 || got.core.length <= 3 -> false
            else -> wanted.core.contains(got.core) || got.core.contains(wanted.core)
        }
        if (!isTitleMatch) return null
        // Direction matters both ways round: asking for the album cut must not
        // land on the live take, and asking for the live take must not land on
        // the album cut. Markers living on the release rather than the row come
        // in two kinds. A wanted take found on the album completes the row
        // (Tidal's "KALYANI" + "KALYANI (Remix)"), but only ever in that
        // direction. The no-vocal takes are bidirectional instead: a row from
        // an "INSTRUMENTAL EDITION" album *is* the instrumental even when its
        // title says nothing, so it must neither stand in for the vocal nor be
        // refused its own instrumental request. Anything else on an album
        // ("Party Mix 2024", "Deluxe Version") is compilation naming and is
        // rightly ignored in both directions.
        // Only markers the request asked for are taken from the album: the
        // rest of an album name ("Song (Remixes)", "MTV Unplugged") describes
        // the release, and adding it would refuse the right row.
        val albumMarks = albumVersionMarkers(candidate.albumName)
        val effectiveVersions = got.versions + (albumMarks intersect NOVOCAL_TAKES) +
            (albumMarks intersect wanted.versions)
        if (wanted.versions != effectiveVersions) return null

        val creditedArtist = artistScore(target.artist, candidate.artist)
        val duration = durationScore(
            target.durationSec,
            secondsOf(candidate.durationText),
            // A music video may carry a long visual intro or outro. That drift
            // is credible only when the catalogue row names the same artist;
            // duration must never make an unrelated artist into the song.
            // YouTube does not reliably label official music videos as video
            // rows (square release artwork is common), so the flag cannot be
            // the only way through the wider window. Exact title/version plus
            // a shared artist is strong enough; a different artist still gets
            // the ordinary 30-second ceiling below.
            allowVideoDrift = creditedArtist != null,
        ) ?: return null
        val artist = creditedArtist
        // The credits don't merely differ in spelling, they name different
        // people — and sometimes that is because they are describing the
        // same recording from different ends of it. Film catalogues are
        // full of this: YouTube Music files "Jhak Maar Ke" under Pritam,
        // who *wrote* it, while every store files it under Neeraj
        // Shridhar, who *sang* it. Neither is wrong and nothing in either
        // credit hints at the other, so a matcher that insists on an
        // overlap refuses the correct track every time.
        //
        // What breaks the tie is length. Two recordings that share an
        // exact title and agree on their runtime to the second are the
        // same master; a cover, a remix or a re-recording essentially
        // never lands there — of the four candidates for that track, the
        // remix ran 241s and the acoustic cover 66s against the 233s being
        // played. So an exact runtime is allowed to stand in for a shared
        // credit, and *only* an exact one: with no runtime on either side
        // there is nothing corroborating anything, and the strict refusal
        // stands. The match still scores below a genuine credit match, so
        // it never wins where a properly-credited copy exists.
        // A music video's runtime includes visuals and therefore cannot
        // vouch for a catalogue row credited to completely different
        // people. This exact exception is what admitted the 3:30 Lovely
        // track for Yo Yo Honey Singh's 3:31 "Brown Rang" video.
            ?: CREDITS_DISAGREE.takeIf {
                !target.isVideo && withinSeconds(candidate, target, CREDIT_OVERRIDE_SEC)
            }
            ?: return null
        val explicit = explicitScore(target.isExplicit, candidate.isExplicit) ?: return null
        return BASE + artist + duration + albumScore(target.album, candidate.albumName) + explicit +
                contextScore(wanted, got)
    }

    /**
     * Whether otherwise valid rows describe more than one release while the
     * requested track gives us no release with which to choose between them.
     *
     * JioSaavn has catalogue collisions where title and artist are identical
     * but the audio is not. Picking the runtime-nearest row is unsafe there:
     * a different recording can be only a second nearer than the wanted one.
     * The caller uses this as a conservative source miss and leaves the track
     * on YouTube instead of guessing.
     */
    fun hasConflictingAlbums(candidates: List<Song>, target: Target): Boolean {
        if (!target.album.isNullOrBlank()) return false
        val comparable = if (target.durationSec != null) {
            candidates.filter { withinSeconds(it, target, DURATION_LIMIT_SEC) }
        } else {
            candidates
        }
        // No catalogue audio is within the normal song window. This is the
        // shape of an unlabelled music video with a long visual intro/outro;
        // release disagreement cannot be resolved from that video runtime and
        // must not veto the search engine's top same-artist result.
        if (target.durationSec != null && comparable.isEmpty()) return false
        return comparable.mapNotNull { albumKey(it.albumName) }.distinct().size > 1
    }

    /**
     * Resolves a JioSaavn release collision only when one candidate is plainly
     * more specifically credited than every other close-duration candidate.
     *
     * A film's original release often names the complete vocal ensemble while
     * compilation rows reduce it to the lead singer or add composer/lyricist
     * credits. That is useful evidence, but not enough to guess on a tie: a
     * unique, fuller credit may win; otherwise callers must keep the fallback.
     */
    fun uniquelyMostCreditedCloseMatch(candidates: List<Song>, target: Target): Song? {
        val close = candidates.filter { withinSeconds(it, target, DURATION_LIMIT_SEC) }
        if (close.size < 2) return null
        val ranked = close.map { it to artistNames(it.artist).size }
        val topCredits = ranked.maxOfOrNull { it.second } ?: return null
        // A single name cannot establish that a row is the canonical recording
        // rather than a compilation's abbreviated credit.
        if (topCredits < 2) return null
        val winners = ranked.filter { it.second == topCredits }.map { it.first }
        return winners.singleOrNull()
    }

    /**
     * Whether [candidate] states a runtime, and one within [seconds] of
     * [target]'s.
     *
     * Both halves are requirements. A candidate that doesn't say how long it
     * is fails this — for the callers that ask, an unstated runtime is not a
     * near miss, it is a candidate that cannot be checked, and the whole
     * reason to ask is that the check is the last thing standing between a
     * listener and the wrong recording.
     */
    fun withinSeconds(candidate: Song, target: Target, seconds: Int): Boolean {
        val wanted = target.durationSec ?: return false
        val got = secondsOf(candidate.durationText) ?: return false
        return abs(wanted - got) <= seconds
    }

    /**
     * Kept for the callers that only want a yes or no — the YouTube seed
     * lookup behind AutoPlay, and the tests.
     */
    fun matches(candidate: Song, title: String, artist: String, durationSec: Int? = null): Boolean =
        score(candidate, Target(title, artist, durationSec)) != null

    // ── Title ───────────────────────────────────────────────────────────────

    /**
     * A title split into the part that is the recording's identity and the
     * parts that are the listing's.
     */
    internal data class TitleParts(
        /** The title proper, lowercased, one entry per word. */
        val words: List<String>,
        /** [words] with everything but letters and digits removed — what identity is compared on. */
        val core: String,
        /** Markers that mean a different take of the same song: `remix`, `live`, `acoustic`. */
        val versions: Set<String>,
        /** Words dropped with the packaging. A hint for scoring, never a veto. */
        val context: Set<String>,
    )

    internal fun parseTitle(raw: String, artist: String = ""): TitleParts {
        val versions = sortedSetOf<String>()
        val context = mutableSetOf<String>()
        var text = normalize(raw)

        // A guest credit printed in Portuguese — YouTube Music Brazil writes
        // "O Mundo É Mal (part. Clara Lima)" — is a feat. credit, and `part`
        // alone is a [VERSION_WORDS] marker: left to the bracket pass, the
        // aside comes back out as the query "… part", a word no catalogue
        // files a track under. The dot is what tells it apart from an English
        // title ("Part of Me"), and a numeral after it is still the title
        // ("Part. 2").
        text = text.replace(PT_BR_FEATURING, " ")

        // Bracketed asides, innermost first: "(From "Satyamev Jayate")",
        // "[Official Audio]", "(Live at Wembley)".
        repeat(BRACKET_PASSES) {
            if (!BRACKETED.containsMatchIn(text)) return@repeat
            text = BRACKETED.replace(text) { match ->
                classify(match.groupValues[1], versions, context)
                " "
            }
        }
        // An unbalanced bracket — a title truncated mid-aside — takes the rest
        // of the line with it rather than leaving half an aside in the core.
        text.indexOfFirst { it == '(' || it == '[' }.takeIf { it >= 0 }?.let { open ->
            classify(text.substring(open), versions, context)
            text = text.substring(0, open)
        }

        // Dash- and pipe-separated tails: "Paniyon Sa - Satyamev Jayate",
        // "Song | Official Video". The head is normally the title, but the
        // "Artist - Title" upload convention inverts that, so a head that is
        // just the artist's name hands over to the tail instead of eating it.
        // A mixed-script head with no Latin in it ("第ゼロ感 - Dai Zero Kan")
        // is the transliteration shape: catalogues file the track under the
        // Latin tail, so the tail becomes the identity and the head is kept
        // as context rather than the other way round.
        repeat(DASH_PASSES) {
            val dash = DASH.find(text) ?: return@repeat
            val head = text.substring(0, dash.range.first)
            val tail = text.substring(dash.range.last + 1)
            text = if (isArtistName(head, artist)) {
                classify(head, versions, context)
                tail
            } else if (!hasFilingLatin(head) && hasFilingLatin(tail) && !isArtistName(tail, artist)) {
                // "紅蓮華 - LiSA" is the title and its artist, not a
                // transliteration: the Latin tail only takes over when it
                // isn't just the credit.
                classify(head, versions, context)
                tail
            } else {
                classify(tail, versions, context)
                head
            }
        }

        // A feat. credit belongs to the artist field wherever a catalogue
        // chooses to print it.
        text = text.replace(FEATURING, " ")

        // CJK languages do not use spaces between
        // words. Standard word splitting and non-alphanumeric filtering fragment
        // these titles into empty or broken strings, so CJK titles keep their
        // raw character sequence intact (stripping only punctuation and whitespace).
        val containsCJK = text.any { Character.UnicodeBlock.of(it) in CJK_BLOCKS }

        var words = text.split(WORD_SPLIT)
            .map { it.replace(NON_ALNUM, "") }
            .filter { it.isNotEmpty() && it !in JOINING_WORDS }
        // "Paniyon Sa Full Song", "Tum Hi Ho Audio" — an upload's trailing
        // label, printed without brackets to hang it on. The unambiguous take
        // markers get the same treatment ("Kizuna No Kiseki Instrumental"):
        // they belong in versions, so the bracketed and unbracketed spellings
        // of one take meet instead of missing each other. Only those —
        // "Let Me Live" and "Take Cover" end in a version word that is the
        // title, and moving it would make the live take the studio one.
        // Never stripped down to nothing: a track really called "Song" keeps
        // its name.
        while (words.size > 1) {
            val last = words.last()
            if (last in TRAILING_NOISE) words = words.dropLast(1)
            else if (last in TRAILING_TAKES) {
                versions += last
                words = words.dropLast(1)
            } else break
        }

        val coreString = if (containsCJK) {
            text.replace(Regex("""[\s\p{Punct}・～〜ー-]+"""), "")
        } else {
            foldLatin(words.joinToString(""))
        }

        return TitleParts(
            words = words,
            core = coreString,
            versions = versions,
            context = context,
        )
    }

    /**
     * Files one dropped segment under [versions] or [context].
     *
     * A segment naming a take — `Remix`, `Live at Wembley`, `Slowed + Reverb` —
     * is identity and is kept. Everything else is packaging: the film, the
     * label, `Official Video`, the remaster note. The phrases in
     * [NEUTRAL_SEGMENTS] are the exceptions that read like takes and aren't:
     * `Album Version` and `Radio Edit` describe the ordinary release, and
     * treating them as versions would stop a module ever matching the plain
     * listing of the same track.
     */
    private fun classify(
        segment: String,
        versions: MutableSet<String>,
        context: MutableSet<String>,
    ) {
        val words = segment.split(WORD_SPLIT)
            .map { it.replace(NON_ALNUM, "") }
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        if (words.joinToString("") in NEUTRAL_SEGMENTS) return
        val marks = words.filter { it in VERSION_WORDS }
        if (marks.isNotEmpty()) {
            versions += marks
            return
        }
        // A single CJK syllable is a whole title: the length gate exists
        // for Latin glue words and must not drop it.
        context += words.filter { (it.length > 2 || containsCJKChar(it)) && it !in NOISE_WORDS }
    }

    /**
     * Whether a bracketed aside is the same title in another script rather
     * than packaging around it.
     *
     * True when one core is CJK-only, the other is Latin, and the other's
     * aside is that core in full (spaced CJK joins back to it). Same-script
     * asides never qualify.
     */
    internal fun isTranslationMatch(wanted: TitleParts, got: TitleParts): Boolean {
        val wantedCJK = containsCJKChar(wanted.core) && !hasFilingLatin(wanted.core)
        val gotCJK = containsCJKChar(got.core) && !hasFilingLatin(got.core)
        val wantedLatin = hasFilingLatin(wanted.core)
        val gotLatin = hasFilingLatin(got.core)
        // Checking both asides covers both orders: Latin in the CJK row's
        // brackets, and CJK in the Latin row's brackets. The aside must be
        // the whole title — one word of "(Racing Into The Night)" is not the
        // song "Night".
        if ((wantedCJK && gotLatin) || (gotCJK && wantedLatin)) {
            // Folded as the core is: "東京 (Tōkyō)" files the upload "Tōkyō".
            if (foldLatin(wanted.context.joinToString("")) == got.core) return true
            if (foldLatin(got.context.joinToString("")) == wanted.core) return true
        }
        return false
    }

    private fun containsCJKChar(text: String): Boolean = text.any {
        Character.UnicodeBlock.of(it) in CJK_BLOCKS
    }

    /** Whether [text] is nothing but (part of) [artist] — the "Artist - Title" upload shape. */
    private fun isArtistName(text: String, artist: String): Boolean {
        if (artist.isBlank()) return false
        // Credit joiners are not names: "G-Eazy & Halsey" normalises to
        // "g-eazy and halsey", and the bare "and" (likewise feat./ft./x)
        // is in nobody's credited set, so the whole artist head failed
        // this test and the tail was eaten as packaging (Him & I).
        val words =
            text.split(WORD_SPLIT).map { it.replace(NON_ALNUM, "") }
                .filter { it.isNotEmpty() && it !in CREDIT_JOINERS }
        if (words.isEmpty()) return false
        val credited = normalize(artist).split(WORD_SPLIT)
            .map { it.replace(NON_ALNUM, "") }
            .filter { it.isNotEmpty() }
            .toSet()
        return words.all { it in credited }
    }

    /**
     * NFKC + lowercase: full-width alphanumerics fold to ASCII (`Ｄａｉ` to
     * `dai`, `０-９` to `0-9`, ideographic spaces to spaces) and CJK brackets
     * fold to ASCII parens so the bracket pass handles `「title」` like
     * `(title)`. CJK letters themselves survive — stripping them is what kept
     * every non-Latin catalogue out of matching entirely.
     */
    internal fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace("&", " and ")
            .replace(CJK_OPEN, "(")
            .replace(CJK_CLOSE, ")")

    /**
     * Latin letters without their accents, for comparing only: "Şımarık" and
     * the "Simarik" an upload without a Turkish keyboard files it under are
     * one title, and "Müslüm Gürses" is "Muslum Gurses". Turkish dotless ı has
     * no decomposition, so it is mapped by hand.
     *
     * Latin only. Other scripts carry vowels as combining marks (Hindi's
     * matras), and dropping those would make different words equal. Queries
     * keep the accents; this is never sent anywhere.
     */
    internal fun foldLatin(text: String): String = buildString(text.length) {
        text.forEach { c ->
            when {
                c == 'ı' -> append('i')
                c.code < 0x80 || Character.UnicodeScript.of(c.code) != Character.UnicodeScript.LATIN -> append(c)
                else -> Normalizer.normalize(c.toString(), Normalizer.Form.NFD).forEach {
                    if (Character.getType(it) != Character.NON_SPACING_MARK.toInt()) append(it)
                }
            }
        }
    }

    /**
     * Latin that actually files the track. A head holding nothing but a take
     * marker ("絆ノ奇跡 -instrumental-") carries no filing — without this the
     * marker alone would keep the unmatchable script as the identity.
     */
    internal fun hasFilingLatin(text: String): Boolean =
        text.split(WORD_SPLIT)
            .map { it.replace(NON_ALNUM, "") }
            .filter { it.isNotEmpty() }
            .any {
                LATIN.containsMatchIn(it) && it !in VERSION_WORDS && it !in NOISE_WORDS &&
                    it !in TRAILING_NOISE && it !in JOINING_WORDS
            }

    /**
     * Both spellings when a dash joins the same word in two scripts
     * ("コイコガレ - koikogare", either order). Empty unless the two sides
     * transliterate to each other, so a film packaging ("Paniyon Sa -
     * Satyamev Jayate") never qualifies.
     */
    internal fun scriptMates(raw: String): List<String> {
        val text = normalize(raw)
        val dash = DASH.find(text) ?: return emptyList()
        val head = searchableTitle(text.substring(0, dash.range.first))
        val tail = searchableTitle(text.substring(dash.range.last + 1))
        if (head.isBlank() || tail.isBlank() || head == tail) return emptyList()
        return if (romajiOf(head) == tail || romajiOf(tail) == head) listOf(head, tail)
        else emptyList()
    }

    /**
     * Hepburn transliteration for kana; anything else (kanji, Latin, digits)
     * passes through untouched. Bridges コイコガレ/koikogare and
     * アブナイキオク/abunaikioku — but deliberately not kanji (no algorithmic
     * reading) nor English loans (ドア reads "doa", not "door").
     */
    fun romajiOf(text: String): String {
        val out = StringBuilder()
        var i = 0
        var geminate = false
        var lastVowel: Char? = null
        fun emit(roma: String) {
            var r = roma
            if (geminate) {
                geminate = false
                r = when {
                    r.startsWith("ch") -> "t$r"
                    r.startsWith("sh") -> "s$r"
                    r.startsWith("ts") -> "t$r"
                    else -> "${r[0]}$r"
                }
            }
            out.append(r)
            lastVowel = r.lastOrNull { it in "aeiou" }
        }
        while (i < text.length) {
            var c = text[i]
            if (c in 'ァ'..'ヶ') c = (c.code - 0x60).toChar()
            when (c) {
                'っ' -> { geminate = true; i++ }
                'ー' -> { lastVowel?.let(out::append); i++ }
                'ん' -> {
                    val peek = text.getOrNull(i + 1)?.let { nc ->
                        val fc = if (nc in 'ァ'..'ヶ') (nc.code - 0x60).toChar() else nc
                        KANA_ROMAJI[fc]?.firstOrNull()
                    }
                    // No "n'" before a vowel: catalogue romaji drops the
                    // apostrophe ("Renai" for レンアイ) and identity strips
                    // punctuation anyway, so writing it only ever misses.
                    emit(if (peek == 'b' || peek == 'm' || peek == 'p') "m" else "n")
                    i++
                }
                else -> {
                    val base = KANA_ROMAJI[c]
                    if (base == null) {
                        out.append(c); lastVowel = null; geminate = false; i++
                    } else {
                        val n1 = text.getOrNull(i + 1)?.let { nc ->
                            if (nc in 'ァ'..'ヶ') (nc.code - 0x60).toChar() else nc
                        }
                        val small = n1?.let { SMALL_Y[it] ?: SMALL_V[it] }
                        if (small != null) {
                            val cons = CONS_OVERRIDES.entries
                                .firstOrNull { base.startsWith(it.key) }?.value
                                ?: base.dropLast(1)
                            // sh/ch/j already carry the glide: しゃ is "sha",
                            // ジャ is "ja", not "shya"/"jya".
                            val glide = if (cons == "sh" || cons == "ch" || cons == "j") small.removePrefix("y") else small
                            emit(cons + glide)
                            i += 2
                        } else {
                            emit(base); i++
                        }
                    }
                }
            }
        }
        return out.toString()
    }

    // ── Artist ──────────────────────────────────────────────────────────────

    /**
     * Points for the credit agreeing, or null when it disagrees.
     *
     * The disagreement that matters is a cover: same title, different singer.
     * The agreement that has to survive is a *partial* credit, because which
     * of a duet's singers reaches the title is a formatting choice — YouTube's
     * "Atif Aslam" and a module's "Atif Aslam, Tulsi Kumar" are one recording
     * with two spellings of its credit, and refusing that pairing is what kept
     * the module out of the way of the very tracks it held.
     *
     * A side with no credit at all scores zero rather than failing: there is
     * nothing to disagree with, and the title has already had to match exactly.
     */
    private fun artistScore(wanted: String, got: String): Int? {
        val want = artistNames(wanted)
        val have = artistNames(got)
        if (want.isEmpty() || have.isEmpty()) return 0
        val shared = sharesArtist(wanted, got)
        if (!shared) return null
        return if (want == have) ARTIST_EXACT else ARTIST_SHARED
    }

    /**
     * The credited artists, each as its own list of words.
     *
     * Words rather than one run-together string, so that containment is
     * checked on whole names: "Queen" is inside "Queensrÿche" as text and is
     * not one of its artists, while "Atif Aslam" is genuinely one of
     * "Atif Aslam, Tulsi Kumar". Single letters go — an initialled
     * "A. R. Rahman" and a plain "AR Rahman" are the same person.
     */
    internal fun artistNames(value: String): Set<List<String>> = foldLatin(normalize(value))
        .split(ARTIST_SEPARATORS)
        .map { name ->
            name.split(WORD_SPLIT)
                .map { it.replace(NON_ALNUM, "") }
                .filter { it.length > 1 }
        }
        .filter { it.isNotEmpty() }
        .toSet()

    private fun sameArtist(a: List<String>, b: List<String>) = runOf(a, b) || runOf(b, a)

    /** Whether [outer] contains [inner] as a run of whole words. */
    private fun runOf(outer: List<String>, inner: List<String>): Boolean {
        if (inner.isEmpty() || inner.size > outer.size) return false
        return (0..outer.size - inner.size).any { at ->
            outer.subList(at, at + inner.size) == inner
        }
    }

    // ── Duration ────────────────────────────────────────────────────────────

    /**
     * Points for the runtimes agreeing, or null when they are too far apart to
     * be the same recording.
     *
     * The strongest signal available, and the one that catches what titles
     * cannot: the ten-minute loop, the album-side upload, the snippet. Only
     * consulted when both sides state a runtime — most module rows do, and a
     * queue row usually does.
     */
    private fun durationScore(wanted: Int?, got: Int?, allowVideoDrift: Boolean = false): Int? {
        if (wanted == null || got == null) return 0
        val drift = abs(wanted - got)
        return when {
            drift > DURATION_LIMIT_SEC && allowVideoDrift && drift <= VIDEO_DURATION_LIMIT_SEC -> 0
            drift > DURATION_LIMIT_SEC -> null
            drift <= DURATION_TIGHT_SEC -> DURATION_TIGHT
            else -> DURATION_LOOSE
        }
    }

    // ── Album ───────────────────────────────────────────────────

    /**
     * Exact release agreement is deliberately stronger than the difference
     * between a tight and a loose runtime. That lets the known album beat a
     * different release whose duration happens to be one second closer.
     * A disagreement is not a veto: compilations and reissues can contain the
     * same master, and title/artist/runtime still have to do their usual work.
     */
    private fun albumScore(wanted: String?, got: String?): Int {
        val want = albumKey(wanted) ?: return 0
        val have = albumKey(got) ?: return 0
        return if (want == have) ALBUM_EXACT else 0
    }

    /**
     * Clean and uncensored editions can be otherwise metadata-identical. When
     * both catalogues state the flag they must agree; an unknown source is not
     * rejected because it has made no contradictory claim.
     */
    private fun explicitScore(wanted: Boolean?, got: Boolean?): Int? = when {
        wanted == null || got == null -> 0
        wanted != got -> null
        else -> EXPLICIT_EXACT
    }

    /**
     * Take markers carried by the release rather than the row ("KALYANI
     * (Remix)" as the album of a plain-titled "KALYANI"). Read with the same
     * parser, so the same version vocabulary applies on both sides.
     */
    internal fun albumVersionMarkers(album: String?): Set<String> =
        if (album.isNullOrBlank()) emptySet() else parseTitle(album).versions

    /** Punctuation, spacing and a trailing edition label are catalogue formatting, not release identity. */
    private fun albumKey(value: String?): String? {
        var text = normalize(value.orEmpty()).trim()
        if (text.isEmpty()) return null
        repeat(BRACKET_PASSES) { text = BRACKETED.replace(text, " ") }
        val words = text.split(WORD_SPLIT)
            .map { it.replace(NON_ALNUM, "") }
            .filter { it.isNotEmpty() && it !in ALBUM_NOISE_WORDS }
        return words.joinToString("").takeIf { it.isNotEmpty() }
    }

    /** "3:45" or "1:02:03" as whole seconds; null for anything else. */
    fun secondsOf(text: String?): Int? {
        val parts = text?.trim()?.split(':')?.takeIf { it.size in 2..3 } ?: return null
        val numbers = parts.map { it.trim().toIntOrNull() ?: return null }
        return numbers.fold(0) { total, part -> total * 60 + part }.takeIf { it > 0 }
    }

    // ── Context ─────────────────────────────────────────────────────────────

    /** A nudge when both listings mention the same film or album in their asides. */
    private fun contextScore(wanted: TitleParts, got: TitleParts): Int =
        if (wanted.context.any { it in got.context }) CONTEXT_SHARED else 0

    // ── Weights ─────────────────────────────────────────────────────────────

    /** Everything that reaches scoring has already matched on title and version. */
    private const val BASE = 100
    private const val ARTIST_EXACT = 25
    private const val ARTIST_SHARED = 10

    /**
     * Carried by a match the runtime vouched for rather than the credit. A
     * penalty, not a pass: any candidate whose credit genuinely agrees beats
     * it by at least 25, so this only ever decides what plays when nothing
     * properly credited exists.
     */
    private const val CREDITS_DISAGREE = -30

    /**
     * How exactly two runtimes must agree before that is allowed to stand in
     * for a shared credit. To the second, near enough — this is the only
     * evidence there is in that case, so it has to be the strong kind.
     */
    private const val CREDIT_OVERRIDE_SEC = 2
    private const val DURATION_TIGHT = 40
    private const val DURATION_LOOSE = 15
    private const val ALBUM_EXACT = 35
    private const val EXPLICIT_EXACT = 20
    private const val CONTEXT_SHARED = 20

    /** Within this many seconds is the same master, allowing for trimmed silence. */
    private const val DURATION_TIGHT_SEC = 3

    /**
     * Past this, two tracks sharing a title are not sharing a recording.
     * Wide enough for a fade or an intro a service trims differently, narrow
     * enough to rule out an extended cut or a full-album upload.
     */
    const val DURATION_LIMIT_SEC = 30

    /**
     * Whether two runtimes differ by more than [DURATION_LIMIT_SEC], meaning
     * they cannot be the same recording. Used to detect when a cached or
     * live stream is a different edit from the requested catalogue track.
     */
    fun isSevereMismatch(expectedSec: Int?, actualSec: Int?): Boolean {
        if (expectedSec == null || actualSec == null) return false
        return abs(actualSec - expectedSec) > DURATION_LIMIT_SEC
    }

    /** Visual intros/outros can make the video substantially longer than its audio master. */
    private const val VIDEO_DURATION_LIMIT_SEC = 90

    private const val BRACKET_PASSES = 3
    private const val DASH_PASSES = 3

    private val CJK_BLOCKS = setOf(
        Character.UnicodeBlock.HIRAGANA,
        Character.UnicodeBlock.KATAKANA,
        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
        Character.UnicodeBlock.HANGUL_SYLLABLES,
    )

    private val BRACKETED = Regex("""[(\[]([^()\[\]]*)[)\]]""")
    private val DASH = Regex("""\s+[-–—|•·]+\s+|\s*:\s+""")
    private val FEATURING = Regex("""\b(feat|ft|featuring|with)\b.*""")
    /**
     * The Portuguese spelling of the same credit, see [parseTitle]. Only the
     * dotted form and an explicit `part esp.` count: an undotted `part` is
     * English often enough ("Part of Me") to empty a real title. A numeral or
     * roman numeral after the marker is still the title ("Part. 2", "Part II"),
     * and `parte` is a different word.
     */
    private val PT_BR_FEATURING = Regex(
        """\bpart\.\s+(?!(?:\d|[ivx]+\b))[^)\]]*[)\]]?|\bpart\s+(?:esp\.?|especial)\b[^)\]]*[)\]]?""",
        RegexOption.IGNORE_CASE,
    )
    /** `~` and the wave dash `〜` join words in Japanese titles ("真夜中のドア〜stay"). */
    private val WORD_SPLIT = Regex("""[\s.·~〜]+""")
    /**
     * What survives into identity: any language's letters and digits.
     * ASCII-only (`[^a-z0-9]`) is what emptied every CJK/Devanagari title to
     * `""` — and an empty core matches nothing and asks for nothing.
     */
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}]""")
    private val LATIN = Regex("[a-z0-9]")
    private const val LATIN_QUERY_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789 "
    private val KANA_ROMAJI: Map<Char, String> = run {
        fun row(consonant: String, kana: String, vowels: String = "aiueo"): Map<Char, String> =
            kana.toList().zip(vowels.toList()).associate { (k, v) -> k to "$consonant$v" }
        buildMap {
            putAll(row("", "あいうえお"))
            putAll(row("k", "かきくけこ")); putAll(row("g", "がぎぐげご"))
            putAll(row("s", "さしすせそ")); put('し', "shi")
            putAll(row("z", "ざじずぜぞ")); put('じ', "ji")
            putAll(row("t", "たちつてと")); put('ち', "chi"); put('つ', "tsu")
            putAll(row("d", "だぢづでど")); put('ぢ', "ji"); put('づ', "zu")
            putAll(row("n", "なにぬねの"))
            putAll(row("h", "はひふへほ")); put('ふ', "fu")
            putAll(row("b", "ばびぶべぼ")); putAll(row("p", "ぱぴぷぺぽ"))
            putAll(row("m", "まみむめも"))
            put('や', "ya"); put('ゆ', "yu"); put('よ', "yo")
            putAll(row("r", "らりるれろ"))
            put('わ', "wa"); put('を', "wo"); put('ん', "n")
            put('ゔ', "vu")
            put('ぁ', "a"); put('ぃ', "i"); put('ぅ', "u"); put('ぇ', "e"); put('ぉ', "o")
            put('ゃ', "ya"); put('ゅ', "yu"); put('ょ', "yo"); put('ゎ', "wa")
            put('ゕ', "ka"); put('ゖ', "ke")
        }
    }
    private val SMALL_Y = mapOf('ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo")
    private val SMALL_V = mapOf('ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o")
    private val CONS_OVERRIDES = mapOf(
        "shi" to "sh", "chi" to "ch", "tsu" to "ts", "fu" to "f", "ji" to "j", "zu" to "z",
    )
    private val CJK_OPEN = Regex("[「『【〈《〔［｛]")
    private val CJK_CLOSE = Regex("[」』】〉》〕］｝]")
    // Not the katakana middle dot `・`: it sits *inside* a transliterated
    // name (ジョン・レノン), and splitting there makes two Johns one artist.
    private val ARTIST_SEPARATORS =
        Regex("""\s*(?:[,&/;·|、，×]|\band\b|\bx\b|\bvs\.?\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bwith\b)\s*""")

    /**
     * What makes a listing a different recording rather than a different
     * listing of the same one. A title carrying one of these on one side only
     * is refused outright.
     */
    private val VERSION_WORDS = setOf(
        "remix", "remixes", "rmx", "refix", "flip", "bootleg", "mashup", "medley",
        "live", "concert", "unplugged", "acoustic", "instrumental", "karaoke",
        // A stem is not the song. "Vocals Only", "Acapella", "Backing Track"
        // and friends carry the right title and the right artist and are not
        // remotely the recording anybody asked for.
        "vocals", "vocal", "acapella", "acappella", "backing", "stems", "stem",
        "cover", "demo", "reprise", "remake", "rework", "extended", "edit",
        "version", "mix", "dub", "vip", "session", "sessions",
        "sped", "slowed", "reverb", "nightcore", "lofi", "orchestral", "symphonic",
        "part", "pt", "chapter",
        // Non-Latin spellings of the same takes. Without these a `カバー` or
        // `カラオケ` row carries no version marker and scores as the original.
        "カバー", "カラオケ", "リミックス", "ライブ", "アコースティック",
        "インスト", "バージョン", "歌ってみた", "踊ってみた", "弾いてみた",
        "翻唱", "现场", "混音",
        "커버", "라이브", "리믹스",
    )

    /**
     * The [VERSION_WORDS] that are a take even printed bare at the end of a
     * title ("Kizuna No Kiseki Instrumental"). The rest are real title words
     * often enough ("Let Me Live", "Take Cover", "The Final Chapter") that
     * reading them as a take would let the live or cover recording stand in
     * for the original.
     */
    private val TRAILING_TAKES = setOf(
        "instrumental", "karaoke", "acapella", "acappella", "remix", "rmx", "nightcore",
    )

    /**
     * Takes whose absence from the audio is the point: a row filed under an
     * album declaring one of these *is* that take even when its own title
     * says nothing ("Am I Dreaming" on "... (METROVERSE INSTRUMENTAL
     * EDITION)"). Applied from the album in both directions, unlike the
     * rescue above — which is what stops the 256s instrumental twin from
     * standing in for the 256s vocal no duration check can separate.
     */
    private val NOVOCAL_TAKES = setOf(
        "instrumental", "karaoke", "acapella", "acappella", "backing", "stems", "stem",
    )

    /**
     * Asides that read like a version and describe the ordinary release. The
     * exception list to [VERSION_WORDS] — without it, "Song (Album Version)"
     * and "Song" would be two different recordings.
     */
    private val NEUTRAL_SEGMENTS = setOf(
        "albumversion", "originalversion", "originalmix", "singleversion",
        "radioversion", "radioedit", "stereoversion", "monoversion",
        "studioversion", "fullversion", "standardversion", "explicitversion",
        "deluxeversion", "originaltrack",
    )

    /** Where YouTube Music prints a type instead of an artist: "… — Música". */
    private val YOUTUBE_TYPE_LABELS = setOf(
        "música", "musica", "vídeo", "video", "song", "album", "álbum", "artista", "artist",
    )

    /** Packaging words, worth nothing as a tie-break because everything has them. */
    private val NOISE_WORDS = setOf(
        "official", "video", "audio", "lyrics", "lyric", "lyrical", "visualizer",
        "song", "songs", "full", "music", "the", "and", "from", "feat", "ft",
        "featuring", "with", "new", "latest", "free", "download", "remaster",
        "remastered", "explicit", "clean", "bonus", "track", "deluxe", "original",
        "album", "single", "hd", "hq", "4k", "mp3",
    )

    private val ALBUM_NOISE_WORDS = setOf(
        "album", "deluxe", "edition", "expanded", "remaster", "remastered",
        "version", "explicit", "clean", "bonus", "anniversary",
    )

    /** Trailing labels an upload hangs on a title with no brackets to hold them. */
    private val TRAILING_NOISE = setOf(
        "song", "songs", "video", "audio", "lyrics", "lyric", "lyrical",
        "official", "full", "hd", "hq", "4k", "mp3", "ost", "soundtrack",
    )

    /** Dropped from the core so that "Jack and Jill" and "Jack & Jill" are one title. */
    private val JOINING_WORDS = setOf("and")

    /** Words that join credited names in an "Artist & Artist - Title" head. */
    private val CREDIT_JOINERS = setOf("and", "feat", "ft", "featuring", "with", "x", "vs")
}
