package com.music.bitchord.data.discord.socialsdk

import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import kotlin.math.abs

/**
 * Which of the two ways of reaching Discord publishes the presence.
 *
 * There are two, and only one may run at a time: both publish under the same
 * application, so with both up a profile would show the track twice.
 *
 * - [SOCIAL_SDK]: Discord's own Social SDK, talking to the Discord app
 *   installed on this phone. No login and no token; it needs the SDK compiled
 *   into the build (see `DiscordSocialSdk.linked`) and the Discord app signed in.
 * - [ACCOUNT]: the older gateway client, signed in with the account's token.
 *
 * The Social SDK wins when the user has switched it on, because turning it on
 * is a choice to stop using the token for this.
 */
enum class DiscordPresenceRoute {
    NONE,
    ACCOUNT,
    SOCIAL_SDK,
    ;

    companion object {
        fun choose(
            sdkLinked: Boolean,
            sdkEnabled: Boolean,
            accountToken: String,
            accountEnabled: Boolean,
        ): DiscordPresenceRoute = when {
            sdkLinked && sdkEnabled -> SOCIAL_SDK
            accountEnabled && accountToken.isNotBlank() -> ACCOUNT
            else -> NONE
        }
    }
}

/** `discordpp::ActivityTypes`, by name. The native side maps each one explicitly. */
enum class SocialActivityType { PLAYING, LISTENING, WATCHING, COMPETING }

/** `discordpp::StatusDisplayTypes`: which card line Discord lifts onto the profile. */
enum class SocialStatusDisplay { STATE, DETAILS }

/**
 * Everything one `UpdateRichPresence` call sends, already within Discord's
 * limits. Timestamps are milliseconds since the epoch, which is what
 * `discordpp::ActivityTimestamps` stores.
 */
data class SocialActivity(
    val type: SocialActivityType,
    val name: String,
    val details: String?,
    val detailsUrl: String?,
    val state: String?,
    val largeImageUrl: String?,
    val largeText: String?,
    val startMs: Long,
    /** Null when the track's length is unknown: Discord then counts up from [startMs]. */
    val endMs: Long?,
    val statusDisplay: SocialStatusDisplay,
    /** At most two (label, url) pairs. */
    val buttons: List<Pair<String, String>>,
)

/** What the player and the presence settings say at the moment of a push. */
data class SocialPresenceInput(
    val song: Song?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val playbackSpeed: Float,
    val nowMs: Long,
    val appName: String,
    val useDetails: Boolean,
    val activityType: String,
    val activityName: String,
    val button1Text: String,
    val button1Visible: Boolean,
    val button2Text: String,
    val button2Visible: Boolean,
    val audioQuality: String?,
)

/**
 * The presence to show for [input], or null when it should be cleared.
 *
 * Cleared while paused or with nothing loaded, for the same reason the account
 * path clears: Discord runs the countdown on its own clock, so a card left up
 * over a paused track keeps advancing through a song that has stopped.
 */
fun planSocialPresence(input: SocialPresenceInput): SocialActivity? {
    val song = input.song ?: return null
    if (!input.isPlaying) return null

    // A rate of zero or below never reaches a playing player, but dividing by
    // one would put the timestamps at infinity, so it is read as 1x.
    val speed = input.playbackSpeed.takeIf { it > 0f } ?: 1f
    val position = input.positionMs.coerceAtLeast(0L)
    val start = input.nowMs - (position / speed).toLong()
    val end = input.durationMs.takeIf { it > 0L }?.let { start + (it / speed).toLong() }

    val watchUrl = DiscordRPC.watchUrl(song)
    val buttons = buildList {
        if (input.button1Visible) {
            add(input.button1Text.ifEmpty { DiscordRPC.DEFAULT_BUTTON_1 } to watchUrl)
        }
        if (input.button2Visible) {
            add(input.button2Text.ifEmpty { DiscordRPC.DEFAULT_BUTTON_2 } to DiscordRPC.PROJECT_URL)
        }
    }.mapNotNull { (template, url) ->
        SocialPresenceText.fitLabel(DiscordRPC.resolveVariables(template, song))?.let { it to url }
    }

    return SocialActivity(
        type = when (input.activityType) {
            "playing" -> SocialActivityType.PLAYING
            "watching" -> SocialActivityType.WATCHING
            "competing" -> SocialActivityType.COMPETING
            else -> SocialActivityType.LISTENING
        },
        name = input.activityName.ifEmpty { input.appName },
        details = SocialPresenceText.fit(DiscordRPC.titleWithRate(song, input.playbackSpeed)),
        detailsUrl = watchUrl,
        state = SocialPresenceText.fit(song.artist),
        // The same artwork rules as the account path: a size Discord's card
        // draws sharply, the rendition every YouTube video has, and nothing
        // Discord can't fetch (a local file or content:// URI).
        largeImageUrl = song.artworkAt(DiscordRPC.ART_PX)
            ?.let { youTubeThumbnailFallback(it) ?: it }
            ?.takeIf { it.startsWith("http") },
        largeText = SocialPresenceText.fit(input.audioQuality),
        startMs = start,
        endMs = end,
        statusDisplay = if (input.useDetails) SocialStatusDisplay.DETAILS else SocialStatusDisplay.STATE,
        buttons = buttons,
    )
}

/**
 * Whether [next] would show what [current] already shows.
 *
 * Every field equal, and the timestamps within [toleranceMs]: two pushes for
 * the same moment of the same track land a few hundred milliseconds apart, and
 * Discord rate-limits presence updates, so those are not worth a second call. A
 * seek moves them by far more and is sent.
 */
fun samePresence(current: SocialActivity?, next: SocialActivity, toleranceMs: Long = 2_000L): Boolean {
    if (current == null) return false
    val endsMatch = when {
        current.endMs == null && next.endMs == null -> true
        current.endMs != null && next.endMs != null -> abs(current.endMs - next.endMs) <= toleranceMs
        else -> false
    }
    return endsMatch &&
        abs(current.startMs - next.startMs) <= toleranceMs &&
        current.copy(startMs = 0L, endMs = null) == next.copy(startMs = 0L, endMs = null)
}

/**
 * Discord's length rules for presence text, applied before the SDK sees it.
 *
 * `Activity::SetDetails` and `SetState` take 2 to 128 characters; a button
 * label takes 1 to 32. Counted in code points, so a cut never leaves half an
 * emoji behind.
 */
object SocialPresenceText {
    private const val MIN = 2
    private const val MAX = 128
    private const val LABEL_MAX = 32

    private val ELLIPSIS = String(Character.toChars(0x2026))

    /** Zero-width space: pads a one-character title to the minimum without showing. */
    private val PAD = String(Character.toChars(0x200B))

    /** Fits [text] to 2..128 code points; null when there is nothing to show. */
    fun fit(text: String?): String? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val count = trimmed.codePointCount(0, trimmed.length)
        return when {
            count < MIN -> trimmed + PAD
            count > MAX -> cut(trimmed, MAX)
            else -> trimmed
        }
    }

    /** Fits a button label to 1..32 code points; null when it is empty. */
    fun fitLabel(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.codePointCount(0, trimmed.length) > LABEL_MAX) cut(trimmed, LABEL_MAX) else trimmed
    }

    private fun cut(text: String, max: Int): String =
        text.substring(0, text.offsetByCodePoints(0, max - 1)) + ELLIPSIS
}
