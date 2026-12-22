# Lyrics in the car

## Overview

BitChord publishes the line currently being sung as the media session's
subtitle, which is what the lock screen and the notification show under the
title. While a car is connected that line was suppressed and the artist shown
instead. This contribution makes it the listener's choice: a **Lyrics** button
in Android Auto's action row turns the line on for the car, and the choice is
remembered between drives.

The default does not change. A phone that has never seen this button behaves
exactly as it does today.

This contribution is limited to the car's lyric line. It does not change lyric
lookup, the lyrics view, Automix, playback or audio processing. "Lyrics in the
car" is unrelated to BitChord's **Karaoke** feature, which separates stems to
turn the vocals down.

## Why it is off by default, and why the button is in the car

Every lyric line is a fresh now-playing update, a couple of seconds apart.
Android Auto redraws Now Playing *and* its queue on each one, so while the line
is streaming a driver who had scrolled the queue is pulled back to the top.
Android's own media guidelines also ask apps to keep changing text off a car
screen.

That is a real cost, and it is the reason the line was suppressed in the first
place. It is not, however, a cost only the app can weigh: someone parked at a
charger, or a passenger holding the phone, may well want the words. So the
trade is made explicit and handed over, rather than decided once for everyone:

- it is **off** until asked for, so nothing regresses for anyone who does not
  want it;
- the switch lives **in the car**, next to Shuffle and Radio, because that is
  where the screen it affects is;
- it is **remembered**, so it is set once rather than every drive.

## User flow

1. Connect the phone to Android Auto, or use an Android Automotive head unit.
2. Open Now Playing and the action row (Favorite, Shuffle, Radio, …).
3. Press **Show lyrics**. The subtitle under the title becomes `♪ <line>` and
   follows the song.
4. Press it again — now labelled **Hide lyrics** — to go back to the artist.

The button is a speech bubble with a note in it, the mark Material and the
music apps use for lyrics. It carries its state in its icon, not its opacity:
Android Auto dims only *disabled* buttons, so "on" adds a dot beneath the
bubble, the same convention `ic_auto_shuffle_on` already uses for Shuffle.

The button is offered only while **Synced lyrics** is on. With the lookup off
there are no words to show and the button would do nothing.

## Romanized lyrics

Lyrics in a script the listener does not read are not singable, so the car's
line can be romanized. **Settings → Romanize car lyrics** turns it on, and the
line is then a Latin reading of the words rather than the original script.

This reuses the romanization the full lyrics view already offers —
`LyricsTranslation.romanize`, and its cache — rather than adding a second
implementation:

- lyrics already in Latin script return `AlreadyRomanized` from a local check,
  with no request at all, so most songs cost nothing;
- a romanized set is cached in memory and on disk by track, so the second play
  needs no network;
- romanization is requested **only while a car is connected and showing
  lyrics**, so a phone on its own never reaches the network for it;
- anything short of a romanized set — no network, an unsupported script, a
  partial answer — leaves the original words on screen;
- a refusal is recorded per song, so one failure is not retried on every tick.

The switch is in Settings rather than being a second button in the car: it is
set once, and it can reach the network, neither of which belongs on a screen
someone is reading while driving.

## Which field the line goes in

Two things had to change here for the line to be visible at all, and the first
was not about cars.

**The display title has to be stated.** `MediaMetadataCompat.getDescription()`,
which a head unit and the lock screen both read, uses `DISPLAY_TITLE`,
`DISPLAY_SUBTITLE` and `DISPLAY_DESCRIPTION` only when `DISPLAY_TITLE` is set.
With it unset it falls back to `TITLE`, `ARTIST` and `ALBUM` and never looks at
the subtitle. BitChord wrote the line to the subtitle and left the display
title alone, so the line reached the session and no surface read it — on the
lock screen as much as in a car. Stating the title as the display title puts
the trio in use and the line with it.

**Android Auto draws the artist**, so in a car the line is written there too.
Without it, pressing Lyrics changes a field that screen is not reading.

Both were measured on the session itself rather than inferred: with the first
fix in place the platform metadata carries `♪ So please don't let me go` where
it used to carry the artist.

Writing both needs no test for whether there is a line to show: with Lyrics
off, or on a track whose words were never found, [`sessionSubtitle`] has
already made the caption the artist, so writing it back changes nothing. Out of
a car the artist is left alone entirely.

## Scope of the line

The media session has one subtitle, which every surface reads. So turning the
line on for the car also returns it to the lock screen and notification while
the car is connected — which is what they showed before a car was connected,
and what they show again once it is gone.

Romanization is deliberately narrower: it applies only while a car is
connected. Off the car, the lock screen keeps showing the words exactly as the
sources gave them, unchanged by this contribution.

## Failure behaviour

- No lyrics found, or an instrumental gap: the artist is shown, as before.
- Position before the first line: the artist, until the first line is due.
- Romanization unavailable: the original words stay up.
- Track changes mid-request: the answer is discarded rather than shown against
  the next song.
- **Synced lyrics** switched off: the button disappears and the line reverts.

## Files

- `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt` —
  `sessionSubtitle` (the rule), the `ACTION_TOGGLE_CAR_LYRICS` session command,
  the car button, and the per-song romanization request.
- `app/src/main/java/com/music/bitchord/data/settings/AppSettings.kt` —
  `carLyrics` and `carLyricsRomanized`, both persisted.
- `app/src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt` — the
  romanization switch.
- `app/src/main/res/drawable/ic_auto_lyrics_{on,off}.xml` — the car icon.
- `app/src/main/res/values*/strings.xml` — the button labels and the setting,
  localized for every language BitChord offers.
- `app/src/test/java/com/music/bitchord/playback/CarLyricSubtitleTest.kt` —
  unit tests for `sessionSubtitle`.

## Manual verification checklist

- Connect Android Auto and confirm the artist is shown, as before.
- Press **Show lyrics** and confirm the line appears and follows the song. A
  head unit that goes on showing the artist means the caption is reaching the
  subtitle but not the artist; see "Which field the line goes in".
- Scroll the queue with lyrics on and confirm the cost described above is the
  only one: the list returns to the top as each line lands.
- Disconnect and reconnect, and confirm the choice survived.
- Press **Hide lyrics** and confirm the artist returns immediately.
- Turn **Synced lyrics** off and confirm the button disappears.
- With a song whose lyrics are in another script, turn **Romanize car lyrics**
  on and confirm the car line becomes Latin letters.
- Confirm an English song is unaffected by that switch and makes no request.
- Play through an instrumental break and confirm the artist is shown for it.
- Start a Listen Together party and confirm the button is still offered.
- Confirm the lock screen off the car is unchanged, romanization included.
