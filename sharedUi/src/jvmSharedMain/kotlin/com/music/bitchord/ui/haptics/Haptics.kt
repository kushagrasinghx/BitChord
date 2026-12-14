package com.music.bitchord.ui.haptics

import androidx.compose.runtime.Composable

/**
 * What a touch *meant*, not what it should feel like — the shape of the buzz is
 * this file's business, so a screen never has to know what the motor under it
 * can do.
 *
 * Everything here is deliberately brief. The longest pattern is a three-beat
 * one under 65ms; a haptic that outlasts the finger stops reading as a response
 * to the tap and starts reading as the phone ringing.
 */
enum class Haptic {
    /**
     * The lightest single beat, for something that repeats while a finger is
     * still down — a drag crossing a tab boundary, say. Anything firmer becomes
     * a rattle once it fires ten times in a row.
     */
    Tick,

    /** A plain button press with no state behind it: More, Download, Menu. */
    Tap,

    /** A discrete choice landing: a tab, a filter pill, the end of a scrub. */
    Select,

    /** Switching something on — a light lead-in *rising* into a firm beat. */
    ToggleOn,

    /** Switching it back off — the same pair mirrored, so it falls away. */
    ToggleOff,

    /** Forward through the queue: an accelerating triplet. */
    SkipNext,

    /** Backward: [SkipNext] reversed, which is what makes the pair legible. */
    SkipPrevious,

    /** Playback starting — swells into the beat that lands. */
    Resume,

    /** Playback stopping — lands first, then releases. */
    Pause,

    /** Something growing to fill the screen, e.g. the mini player opening. */
    Expand,

    /**
     * Something heavy landing on the screen: a full-strength beat with a low
     * one under it, like a thud. For a story's big reveal, not for controls.
     */
    Slam,

    /**
     * The track changed from outside the app's own controls: a headset button,
     * the notification or the watch. Softer than [SkipNext], which is the
     * listener pressing a button on the screen they are holding.
     */
    TrackChange,
}

/**
 * The app-level haptic switch, kept in step with BitChord's own setting.
 *
 * The system touch-feedback switch is checked separately by the Android
 * implementation. Both have to be on for anything to buzz: the app switch is
 * the one a listener can find without leaving the player.
 */
object HapticsSettings {
    @Volatile var enabled: Boolean = true
}

/**
 * A handle on the device's motor, obtained with [rememberHaptics].
 *
 * The phone's is the vibrator; a desktop has nothing to buzz, and its handle
 * does nothing.
 */
expect class Haptics {
    fun play(haptic: Haptic)

    /**
     * Plays a haptic for a playback state change, unless a button press just
     * gave one for the same action. The player reports a pause a few
     * milliseconds after the control that caused it already buzzed, and two
     * buzzes read as a fault rather than emphasis.
     */
    fun playPlayback(haptic: Haptic)
}

/** `val haptics = rememberHaptics()`, then `haptics.play(Haptic.Select)`. */
@Composable
expect fun rememberHaptics(): Haptics
