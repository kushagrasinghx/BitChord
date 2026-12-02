package com.music.bitchord.data.model

/**
 * A catalog page lists its source's tracks first and finds each one's
 * playable counterpart afterwards. Until then a row carries this prefix on
 * its video id; such a row cannot be played.
 */
const val CATALOG_PENDING_PREFIX = "cat:"

/** Still looking for the playable version of this catalog track. */
val Song.isCatalogMatchPending: Boolean get() = videoId.startsWith(CATALOG_PENDING_PREFIX)

/** Anything a queue must skip because it cannot play yet. */
val Song.isUnresolved: Boolean get() = isUnresolvedSpotify || isCatalogMatchPending
