package com.music.bitchord.ui.player

/** What Karaoke is doing, as the lyrics view's button shows it. */
enum class KaraokeStatus {
    Off,

    /** The model or the next segment of the backing track is being prepared. */
    Preparing,
    Ready,

    /** On, and the vocal is turned down to the slider. */
    Singing,

    /** On, but this output carries the track untouched (bit-perfect, or a mono stream), so there is nothing to cut. */
    NotOnThisOutput,

    /** The vocal model couldn't run, or this track couldn't be read for it. */
    Failed,
}
