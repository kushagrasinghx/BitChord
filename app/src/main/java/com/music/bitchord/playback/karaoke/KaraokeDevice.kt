package com.music.bitchord.playback.karaoke

import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keep the native 64-bit requirement only. The user decides whether the
 * separation speed is acceptable. Ignore old cached benchmark results.
 */
object KaraokeDevice {
    val mayRun: Boolean = Process.is64Bit()
    val unsupported: StateFlow<Boolean> = MutableStateFlow(!mayRun).asStateFlow()
}
