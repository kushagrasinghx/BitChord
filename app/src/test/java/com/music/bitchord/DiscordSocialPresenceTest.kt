package com.music.bitchord

import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.discord.socialsdk.DiscordPresenceRoute
import com.music.bitchord.data.discord.socialsdk.SocialActivity
import com.music.bitchord.data.discord.socialsdk.SocialActivityType
import com.music.bitchord.data.discord.socialsdk.SocialPresenceInput
import com.music.bitchord.data.discord.socialsdk.SocialPresenceText
import com.music.bitchord.data.discord.socialsdk.SocialStatusDisplay
import com.music.bitchord.data.discord.socialsdk.planSocialPresence
import com.music.bitchord.data.discord.socialsdk.samePresence
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordSocialPresenceTest {

    private val song = Song(
        videoId = "dQw4w9WgXcQ",
        title = "Never Gonna Give You Up",
        artist = "Rick Astley",
        thumbnailUrl = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj",
        albumName = "Whenever You Need Somebody",
    )

    private val now = 1_800_000_000_000L

    private fun input(
        song: Song? = this.song,
        isPlaying: Boolean = true,
        positionMs: Long = 60_000L,
        durationMs: Long = 213_000L,
        speed: Float = 1.0f,
        useDetails: Boolean = false,
        activityType: String = "listening",
        activityName: String = "",
        button1Text: String = "",
        button1Visible: Boolean = true,
        button2Text: String = "",
        button2Visible: Boolean = true,
        audioQuality: String? = null,
    ) = SocialPresenceInput(
        song = song,
        isPlaying = isPlaying,
        positionMs = positionMs,
        durationMs = durationMs,
        playbackSpeed = speed,
        nowMs = now,
        appName = "BitChord",
        useDetails = useDetails,
        activityType = activityType,
        activityName = activityName,
        button1Text = button1Text,
        button1Visible = button1Visible,
        button2Text = button2Text,
        button2Visible = button2Visible,
        audioQuality = audioQuality,
    )

    private fun plan(i: SocialPresenceInput): SocialActivity =
        requireNotNull(planSocialPresence(i)) { "expected a presence for $i" }

    // ── Route: one presence at a time ───────────────────────────────────

    @Test
    fun `social sdk wins when it is linked and switched on`() {
        assertEquals(
            DiscordPresenceRoute.SOCIAL_SDK,
            DiscordPresenceRoute.choose(sdkLinked = true, sdkEnabled = true, accountToken = "t", accountEnabled = true),
        )
    }

    @Test
    fun `account path runs when the social sdk switch is off`() {
        assertEquals(
            DiscordPresenceRoute.ACCOUNT,
            DiscordPresenceRoute.choose(sdkLinked = true, sdkEnabled = false, accountToken = "t", accountEnabled = true),
        )
    }

    @Test
    fun `a build without the sdk never routes to it even with the switch on`() {
        assertEquals(
            DiscordPresenceRoute.ACCOUNT,
            DiscordPresenceRoute.choose(sdkLinked = false, sdkEnabled = true, accountToken = "t", accountEnabled = true),
        )
        assertEquals(
            DiscordPresenceRoute.NONE,
            DiscordPresenceRoute.choose(sdkLinked = false, sdkEnabled = true, accountToken = "", accountEnabled = true),
        )
    }

    @Test
    fun `no route without a blank-free token or with the account switch off`() {
        assertEquals(
            DiscordPresenceRoute.NONE,
            DiscordPresenceRoute.choose(sdkLinked = true, sdkEnabled = false, accountToken = "  ", accountEnabled = true),
        )
        assertEquals(
            DiscordPresenceRoute.NONE,
            DiscordPresenceRoute.choose(sdkLinked = true, sdkEnabled = false, accountToken = "t", accountEnabled = false),
        )
    }

    // ── When to clear ──────────────────────────────────────────────────

    @Test
    fun `paused playback clears the presence`() {
        assertNull(planSocialPresence(input(isPlaying = false)))
    }

    @Test
    fun `no track clears the presence`() {
        assertNull(planSocialPresence(input(song = null)))
    }

    // ── What to show ───────────────────────────────────────────────────

    @Test
    fun `default card shows title, artist, artwork and both default buttons`() {
        val a = plan(input())
        assertEquals(SocialActivityType.LISTENING, a.type)
        assertEquals("BitChord", a.name)
        assertEquals("Never Gonna Give You Up", a.details)
        assertEquals("Rick Astley", a.state)
        assertEquals(DiscordRPC.watchUrl(song), a.detailsUrl)
        assertEquals(song.artworkAt(DiscordRPC.ART_PX), a.largeImageUrl)
        assertNull(a.largeText)
        assertEquals(SocialStatusDisplay.STATE, a.statusDisplay)
        assertEquals(
            listOf(
                DiscordRPC.DEFAULT_BUTTON_1 to DiscordRPC.watchUrl(song),
                DiscordRPC.DEFAULT_BUTTON_2 to DiscordRPC.PROJECT_URL,
            ),
            a.buttons,
        )
    }

    @Test
    fun `timestamps are milliseconds and bracket the track at normal speed`() {
        val a = plan(input(positionMs = 60_000L, durationMs = 213_000L))
        assertEquals(now - 60_000L, a.startMs)
        assertEquals(now - 60_000L + 213_000L, a.endMs)
    }

    @Test
    fun `playback speed is divided out of both timestamps and tagged in the title`() {
        val a = plan(input(positionMs = 60_000L, durationMs = 210_000L, speed = 1.5f))
        assertEquals(now - 40_000L, a.startMs)
        assertEquals(now - 40_000L + 140_000L, a.endMs)
        assertEquals("Never Gonna Give You Up [1.50x]", a.details)
    }

    @Test
    fun `unknown duration counts up instead of counting down`() {
        val a = plan(input(positionMs = 5_000L, durationMs = 0L))
        assertEquals(now - 5_000L, a.startMs)
        assertNull(a.endMs)
    }

    @Test
    fun `negative position is treated as the start of the track`() {
        val a = plan(input(positionMs = -300L))
        assertEquals(now, a.startMs)
    }

    @Test
    fun `lead with song maps to the details status display`() {
        assertEquals(SocialStatusDisplay.DETAILS, plan(input(useDetails = true)).statusDisplay)
    }

    @Test
    fun `activity type setting maps to the sdk type, defaulting to listening`() {
        assertEquals(SocialActivityType.PLAYING, plan(input(activityType = "playing")).type)
        assertEquals(SocialActivityType.WATCHING, plan(input(activityType = "watching")).type)
        assertEquals(SocialActivityType.COMPETING, plan(input(activityType = "competing")).type)
        assertEquals(SocialActivityType.LISTENING, plan(input(activityType = "nonsense")).type)
    }

    @Test
    fun `custom activity name replaces the app name`() {
        assertEquals("My Radio", plan(input(activityName = "My Radio")).name)
    }

    @Test
    fun `audio quality line rides on the large image text`() {
        val line = "Lossless · FLAC · 1411 kbps"
        assertEquals(line, plan(input(audioQuality = line)).largeText)
    }

    @Test
    fun `button templates resolve and hidden buttons are dropped`() {
        val a = plan(
            input(button1Text = "Hear {song_name}", button2Visible = false),
        )
        assertEquals(listOf("Hear Never Gonna Give You Up" to DiscordRPC.watchUrl(song)), a.buttons)
    }

    @Test
    fun `button labels are cut to discord's 32 character limit`() {
        val a = plan(input(button1Text = "x".repeat(40), button2Visible = false))
        val label = a.buttons.single().first
        assertEquals(32, label.codePointCount(0, label.length))
    }

    @Test
    fun `a button whose label resolves to nothing is dropped`() {
        val noAlbum = song.copy(albumName = null)
        val a = plan(input(song = noAlbum, button1Text = "{album_name}", button2Visible = false))
        assertTrue(a.buttons.isEmpty())
    }

    @Test
    fun `artwork that is not an http url is left off`() {
        val local = song.copy(thumbnailUrl = "content://media/external/audio/albumart/7")
        assertNull(plan(input(song = local)).largeImageUrl)
    }

    @Test
    fun `blank artist leaves the state line out`() {
        assertNull(plan(input(song = song.copy(artist = "   "))).state)
    }

    // ── Text limits: details and state must be 2..128 characters ───────

    @Test
    fun `long titles are cut to 128 code points ending in an ellipsis`() {
        val fitted = SocialPresenceText.fit("a".repeat(300))!!
        assertEquals(128, fitted.codePointCount(0, fitted.length))
        assertEquals(0x2026, fitted.codePointBefore(fitted.length))
    }

    @Test
    fun `cutting never splits a surrogate pair`() {
        val emoji = String(Character.toChars(0x1F3B5))
        val fitted = SocialPresenceText.fit(emoji.repeat(200))!!
        assertEquals(128, fitted.codePointCount(0, fitted.length))
        fitted.codePoints().limit(127).forEach { assertEquals(0x1F3B5, it) }
    }

    @Test
    fun `a one character title is padded up to discord's two character minimum`() {
        val fitted = SocialPresenceText.fit("X")!!
        assertEquals(2, fitted.codePointCount(0, fitted.length))
        assertTrue(fitted.startsWith("X"))
    }

    @Test
    fun `blank text is absent rather than padded`() {
        assertNull(SocialPresenceText.fit("  "))
        assertNull(SocialPresenceText.fit(null))
    }

    @Test
    fun `text inside the limits passes through trimmed`() {
        assertEquals("Song", SocialPresenceText.fit("  Song "))
    }

    // ── Not re-sending what Discord already shows ──────────────────────

    @Test
    fun `the same track a moment later is the same presence`() {
        val first = plan(input(positionMs = 60_000L))
        val later = plan(input(positionMs = 60_000L)).copy(
            startMs = first.startMs + 400,
            endMs = first.endMs!! + 400,
        )
        assertTrue(samePresence(first, later))
    }

    @Test
    fun `a seek is a different presence`() {
        val first = plan(input(positionMs = 60_000L))
        val seeked = plan(input(positionMs = 120_000L))
        assertFalse(samePresence(first, seeked))
    }

    @Test
    fun `a changed field is a different presence`() {
        val first = plan(input())
        assertFalse(samePresence(first, plan(input(useDetails = true))))
        assertFalse(samePresence(first, plan(input(audioQuality = "Lossless"))))
        assertFalse(samePresence(null, first))
    }
}
