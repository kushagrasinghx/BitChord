package com.music.bitchord.data.model

/**
 * A catalogue playlist page (Spotify, ListenBrainz) lists catalogue tracks
 * first and finds their YouTube Music counterparts afterwards. Until then a
 * row carries one of these prefixes on its video id; one with no counterpart
 * carries the matching `*_MISSING_PREFIX`. Neither can be played, and the
 * rows say so rather than failing on tap.
 */
const val SPOTIFY_PENDING_PREFIX = "sp:"
const val SPOTIFY_MISSING_PREFIX = "sp-miss:"

/**
 * ListenBrainz playlist browse ids. A page (a browse id) and a not-yet-matched
 * track (a video id) use deliberately different words so neither can be
 * mistaken for the other.
 */
const val LISTENBRAINZ_PAGE_PREFIX = "lb:playlist:"
const val LISTENBRAINZ_PENDING_PREFIX = "lb-pending:"
const val LISTENBRAINZ_MISSING_PREFIX = "lb-missing:"

/** A catalogue row from a synced list (Last.fm) with no YouTube Music match. */
const val EXTERNAL_MISSING_PREFIX = "ext-missing:"

/** Still looking for the YouTube Music version of this catalogue track. */
val Song.isMatchPending: Boolean
    get() = videoId.startsWith(SPOTIFY_PENDING_PREFIX) ||
        videoId.startsWith(LISTENBRAINZ_PENDING_PREFIX)

/** Looked, and there is no YouTube Music version to play. */
val Song.isMatchMissing: Boolean
    get() = videoId.startsWith(SPOTIFY_MISSING_PREFIX) ||
        videoId.startsWith(LISTENBRAINZ_MISSING_PREFIX) ||
        videoId.startsWith(EXTERNAL_MISSING_PREFIX)

/**
 * A row of an external catalogue playlist that has no playable video id yet.
 * Covers every catalogue, despite the historical Spotiy-only name: playback
 * and the queue skip these rows by this predicate.
 */
val Song.isUnresolvedSpotify: Boolean
    get() = isMatchPending || isMatchMissing
