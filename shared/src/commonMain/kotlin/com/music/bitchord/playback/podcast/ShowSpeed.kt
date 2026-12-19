package com.music.bitchord.playback.podcast

/**
 * The speeds a tap on the episode speed button steps through, from 1×. The web
 * player ports these rules line for line; both run
 * `shared/src/jvmTest/resources/podcast-speed.json`.
 */
val SPEED_STEPS = listOf(1.0f, 1.2f, 1.5f, 1.75f, 2.0f, 0.8f)

/** The most shows whose speed is kept; the least recently set go first. */
const val MAX_SHOWS = 200

/** The step after [current]; a speed off the list (an old setting) goes back to 1×. */
fun nextSpeed(current: Float): Float {
    val i = SPEED_STEPS.indexOf(current)
    return if (i < 0) 1.0f else SPEED_STEPS[(i + 1) % SPEED_STEPS.size]
}

/**
 * A show's key: its name, trimmed and lower-cased. No row carries a stable show
 * id, so the name stands in; null for a blank one.
 */
fun showKey(name: String?): String? = name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

/**
 * What an item plays at: an episode its show's [saved] speed, else 1×; music
 * [musicSpeed]. A party plays everyone at [musicSpeed]: a per-device speed
 * would drift from the host.
 */
fun speedFor(isPodcast: Boolean, saved: Float?, musicSpeed: Float, inParty: Boolean): Float =
    if (!isPodcast || inParty) musicSpeed else saved ?: 1.0f
