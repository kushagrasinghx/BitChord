package com.music.bitchord.data.discord

import android.content.Context
import android.os.Build
import android.util.Base64
import android.webkit.WebSettings
import com.music.bitchord.auth.browserUserAgent
import org.json.JSONObject
import java.util.Locale

/**
 * Who this app says it is to Discord: its web client, running in Chrome on
 * Android, which is where the token came from.
 *
 * [DiscordLoginScreen][com.music.bitchord.auth.DiscordLoginScreen] signs in
 * on discord.com, so the token belongs to a web session. Presenting that token
 * as Discord's Android app instead had Discord revoke it on the spot, measured
 * on-device: the profile lookup succeeded, the gateway IDENTIFY three seconds
 * later was closed with 4004, and the same token then got a 401 from REST.
 * The web extension identifies as the browser its token came from and keeps
 * its session, so this does the same, with the user agent of the WebView that
 * did the signing in (as [browserUserAgent] rewrites it).
 *
 * The `X-Super-Properties` header matters as well as the gateway's own
 * properties: the external-assets endpoint that proxies artwork (see
 * [fetchExternalAsset][com.my.kizzy.rpc.fetchExternalAsset]) answers 401 to a
 * request with no client fingerprint.
 */
object SuperProperties {
    /** Discord's web client build, kept in step with the web extension's. */
    private const val CLIENT_BUILD_NUMBER = 352675

    const val OS = "Android"
    const val BROWSER = "Android Chrome"

    private lateinit var appContext: Context

    /** Call once from Application.onCreate; cheap, the WebView is only asked on first use. */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * The login WebView's user agent. Asks the WebView provider, which can take
     * a moment the first time, so read it off the main thread.
     */
    val userAgent: String by lazy {
        browserUserAgent(runCatching { WebSettings.getDefaultUserAgent(appContext) }.getOrNull())
    }

    val superProperties: JSONObject by lazy {
        JSONObject().apply {
            put("os", OS)
            put("browser", BROWSER)
            put("device", "")
            put("system_locale", Locale.getDefault().toLanguageTag())
            put("browser_user_agent", userAgent)
            put("browser_version", Regex("""Chrome/([\d.]+)""").find(userAgent)?.groupValues?.get(1).orEmpty())
            put("os_version", Build.VERSION.RELEASE)
            put("referrer", "")
            put("referring_domain", "")
            put("release_channel", "stable")
            put("client_build_number", CLIENT_BUILD_NUMBER)
            put("client_event_source", JSONObject.NULL)
        }
    }

    val superPropertiesBase64: String by lazy {
        Base64.encodeToString(superProperties.toString().toByteArray(), Base64.NO_WRAP)
    }
}
