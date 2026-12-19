package com.music.bitchord.playback.podcast

import kotlinx.serialization.Serializable

/**
 * How far into a podcast episode the listener got, kept on the device so the
 * episode can pick up where it was left. Positions in ms; [durationMs] is 0
 * while unknown. The web player ports these rules line for line, and both run
 * the cases in `shared/src/jvmTest/resources/podcast-progress.json`.
 *
 * [title], [show] and [artworkUrl] are a snapshot of the episode as last
 * heard, so Continue listening can draw it with no fetch; null on entries
 * saved before the snapshot existed.
 */
@Serializable
data class EpisodeProgress(
    val positionMs: Long,
    val durationMs: Long,
    val played: Boolean,
    val updatedAt: Long,
    val title: String? = null,
    val show: String? = null,
    val artworkUrl: String? = null,
)

/** Below this an episode counts as not started, and a played one as not yet replayed. */
const val RESUME_MIN_MS = 15_000L

/** Resume a little before the stop, so the listener catches the sentence again. */
const val REWIND_MS = 5_000L

/** Credits and outros: this close to the end counts as finished. */
const val END_SLACK_MS = 30_000L
const val END_FRACTION = 0.98

/** The most episodes a store keeps; the least recently touched go first. */
const val MAX_EPISODES = 500

/** Where to start [p]: 0 if new, played or barely begun, else [REWIND_MS] before where it stopped. */
fun resumeAtMs(p: EpisodeProgress?): Long =
    if (p == null || p.played || p.positionMs < RESUME_MIN_MS) 0L
    else (p.positionMs - REWIND_MS).coerceAtLeast(0L)

/**
 * This progress moved to [positionMs]. Near the end it becomes played; a played
 * episode being heard again becomes unplayed once it passes [RESUME_MIN_MS],
 * and an unplayed one keeps its point until the listener is [RESUME_MIN_MS] in.
 * A [durationMs] of 0 or less is unknown, and keeps the last known one.
 */
fun EpisodeProgress?.advance(positionMs: Long, durationMs: Long, now: Long): EpisodeProgress {
    val duration = if (durationMs > 0) durationMs else this?.durationMs ?: 0L
    val position = if (duration > 0) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
    val nearEnd = duration > 0 &&
        (duration - position <= END_SLACK_MS || position >= duration * END_FRACTION)
    val replaying = this?.played == true && position < RESUME_MIN_MS
    // The first save after a track change lands at ~0 s, before (or instead of)
    // the resume seek; it must not cost the listener their place.
    if (this != null && !played && !nearEnd && position < RESUME_MIN_MS) {
        return copy(durationMs = duration, updatedAt = now)
    }
    return EpisodeProgress(
        position, duration, played = nearEnd || replaying, updatedAt = now,
        title = this?.title, show = this?.show, artworkUrl = this?.artworkUrl,
    )
}

/** What an episode's row shows: nothing, a bar, or the played tick. */
sealed interface EpisodeMark {
    data object None : EpisodeMark

    /** Started: a bar [fraction] full, with [leftMs] still to hear. */
    data class Started(val fraction: Float, val leftMs: Long) : EpisodeMark

    data object Played : EpisodeMark
}

/** The mark for [p]. A bar only where a tap resumes ([resumeAtMs]), so the two never disagree. */
fun episodeMark(p: EpisodeProgress?): EpisodeMark = when {
    p == null -> EpisodeMark.None
    p.played -> EpisodeMark.Played
    resumeAtMs(p) > 0 && p.durationMs > 0 ->
        EpisodeMark.Started((p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f), p.durationMs - p.positionMs)
    else -> EpisodeMark.None
}

/** "Mark as played": played, keeping the position and duration already known. */
fun EpisodeProgress?.markedPlayed(now: Long): EpisodeProgress =
    this?.copy(played = true, updatedAt = now) ?: EpisodeProgress(0L, 0L, played = true, updatedAt = now)

/** The most episodes Continue listening shows. */
const val CONTINUE_LIMIT = 20

/**
 * Continue listening: episodes a tap resumes ([EpisodeMark.Started]) that the
 * shelf can draw without a fetch (a snapshot), most recently heard first.
 */
fun continueListening(all: Map<String, EpisodeProgress>, limit: Int = CONTINUE_LIMIT): List<Pair<String, EpisodeProgress>> =
    all.entries
        .filter { (_, p) -> episodeMark(p) is EpisodeMark.Started && p.title != null }
        .sortedByDescending { it.value.updatedAt }
        .take(limit)
        .map { it.key to it.value }
