package com.music.bitchord.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages the "Always on Top" pinned window mode across DesktopApp.
 */
internal object DesktopAlwaysOnTop {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun toggle() {
        _enabled.value = !_enabled.value
    }

    fun set(value: Boolean) {
        _enabled.value = value
    }
}
