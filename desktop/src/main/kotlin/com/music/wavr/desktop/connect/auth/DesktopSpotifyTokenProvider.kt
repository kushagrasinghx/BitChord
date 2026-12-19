/*
 * Ported from Spotishit's SpotifyTokenProvider (github.com/obeliskbots/spotishit,
 * AGPL-3.0) with the author's permission. JVM version: the bearer comes from
 * wavr's own desktop mint instead of an Android WebView.
 */
package com.music.wavr.desktop.connect.auth

import com.music.wavr.desktop.DesktopSpotifyAuth

/**
 * One bearer and when it dies, as the coordinator sees it.
 *
 * [toString] deliberately omits the token itself: this ends up in log lines.
 */
data class SpotifyToken(
    val accessToken: String,
    val clientToken: String? = null,
    val expiresAtEpochMs: Long = 0L,
) {
    override fun toString(): String = "SpotifyToken(expiresAtEpochMs=$expiresAtEpochMs)"
}

/** How the coordinator asks for the listener's Spotify web bearer. */
interface SpotifyTokenProvider {
    fun currentToken(): SpotifyToken?
    fun refreshToken(rejectedAccessToken: String?): SpotifyToken?
    fun markRejected(accessToken: String)
    fun clearRejection()
}

/**
 * Desktop's provider, over [DesktopSpotifyAuth].
 *
 * The desktop mints the same web-player bearer the phone does, but with a
 * direct HTTPS call against `open.spotify.com/api/token` using the listener's
 * `sp_dc` cookie - no WebView, no TOTP page load. It caches the bearer for its
 * own lifetime, so a refresh here is really "ask again, and refuse the one that
 * was rejected"; if the mint is still serving that same bearer, returning null
 * is the honest answer and the coordinator retries later.
 */
class DesktopSpotifyTokenProvider : SpotifyTokenProvider {

    @Volatile
    private var rejectedBearer: String? = null

    @Synchronized
    override fun currentToken(): SpotifyToken? {
        val minted = DesktopSpotifyAuth.accessToken() ?: return null
        if (minted == rejectedBearer) return null
        return SpotifyToken(accessToken = minted)
    }

    @Synchronized
    override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? {
        if (!rejectedAccessToken.isNullOrBlank()) rejectedBearer = rejectedAccessToken
        val minted = DesktopSpotifyAuth.accessToken() ?: return null
        if (minted == rejectedBearer) return null
        rejectedBearer = null
        return SpotifyToken(accessToken = minted)
    }

    @Synchronized
    override fun markRejected(accessToken: String) {
        if (accessToken.isNotEmpty()) rejectedBearer = accessToken
    }

    @Synchronized
    override fun clearRejection() {
        rejectedBearer = null
    }
}
