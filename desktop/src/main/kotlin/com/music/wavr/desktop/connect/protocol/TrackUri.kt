/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.wavr.desktop.connect.protocol

/**
 * Validation and normalization helpers for `spotify:track:<id>` URIs and 22-character Base62 IDs.
 */
object TrackUri {
    const val TRACK_PREFIX: String = "spotify:track:"
    private const val ID_LENGTH = 22

    fun extractTrackId(uri: String?): String? {
        if (uri == null || !uri.startsWith(TRACK_PREFIX)) return null
        val id = uri.substring(TRACK_PREFIX.length)
        return if (isValidTrackId(id)) id else null
    }

    fun isValidTrackId(id: String?): Boolean {
        if (id == null || id.length != ID_LENGTH) return false
        for (ch in id) {
            val valid = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9'
            if (!valid) return false
        }
        return true
    }

    fun toTrackUri(trackId: String?): String? =
        if (isValidTrackId(trackId)) "$TRACK_PREFIX$trackId" else null
}
