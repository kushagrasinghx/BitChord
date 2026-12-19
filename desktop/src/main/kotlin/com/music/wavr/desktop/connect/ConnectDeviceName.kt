/*
 * Ported from Spotishit (github.com/obeliskbots/spotishit, AGPL-3.0) with the
 * author's permission. JVM version for wavr desktop.
 */
package com.music.wavr.desktop.connect

import java.net.InetAddress
import java.util.Locale

/**
 * The name this computer shows in other Spotify apps' device lists: the host
 * name when the OS exposes one, else "wavr on <os>", so two machines on one
 * account can be told apart.
 */
object ConnectDeviceName {

    private const val FALLBACK = "wavr"
    private const val MAX_LENGTH = 64

    fun of(): String {
        val host = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()
        return clean(host)
            ?: clean(System.getProperty("os.name")?.let { "wavr on $it" })
            ?: FALLBACK
    }

    internal fun clean(value: String?): String? =
        value?.replace(Regex("[\\p{Cntrl}\"\\\\]"), " ")?.trim()
            ?.take(MAX_LENGTH)
            ?.takeIf { it.isNotEmpty() }
            ?.replaceFirstChar { it.titlecase(Locale.ROOT) }
}
