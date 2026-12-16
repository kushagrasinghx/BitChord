package com.music.bitchord.auth

import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/*
 * Since mid-November 2026 Spotify's accounts pages refuse the email step
 * ("Oops! Something went wrong", a 400 from /login/code/send) for a browser
 * that looks like an embedded WebView. Stripping `; wv` from the user agent
 * is no longer enough, because two other signals still give the WebView away:
 *
 *  - Client hints (Sec-CH-UA…), which a WebView fills with an "Android WebView"
 *    brand whatever the user agent string says.
 *  - X-Requested-With, which a WebView sets to the app's package name. Newer
 *    WebViews ignore the allowlist that should switch it off, so same-origin
 *    script requests get the value a browser's own XHR libraries send instead.
 *
 * Other apps hit the same wall at the same time (ninjin0802/spotfy#74,
 * xlollx/Trackhop#78); a phone Chrome identity plus the header was what got
 * the login through.
 */

private val CHROME_VERSION = Regex("""Chrome/(\d+)((?:\.\d+)*)""")

/** Major and full Chrome version from a user agent, or null without one. */
internal fun chromeVersionOf(userAgent: String?): Pair<String, String>? {
    val match = CHROME_VERSION.find(userAgent ?: return null) ?: return null
    val major = match.groupValues[1]
    val full = major + match.groupValues[2].ifEmpty { ".0.0.0" }
    return major to full
}

/** Origins the X-Requested-With script runs on: the sign-in pages only. */
internal val SPOTIFY_SIGN_IN_ORIGINS = setOf(
    "https://accounts.spotify.com",
    "https://challenge.spotify.com",
)

/**
 * Sets `X-Requested-With: XMLHttpRequest` on the page's same-origin fetch and
 * XHR calls, unless the page set it already. Only same-origin, so no request
 * gains a header that would turn it into a CORS preflight.
 */
internal const val PLAIN_REQUESTED_WITH_SCRIPT = """
(function () {
  if (window.__bitchordXrw) return;
  window.__bitchordXrw = true;
  var H = 'X-Requested-With', V = 'XMLHttpRequest';
  function sameOrigin(u) {
    try { return new URL(u, location.href).origin === location.origin; } catch (e) { return false; }
  }
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      try {
        var isRequest = typeof Request !== 'undefined' && input instanceof Request;
        var url = isRequest ? input.url : String(input);
        if (sameOrigin(url)) {
          var headers = new Headers((init && init.headers) || (isRequest ? input.headers : undefined));
          if (!headers.has(H)) {
            headers.set(H, V);
            init = Object.assign({}, init || {}, { headers: headers });
          }
        }
      } catch (e) {}
      return origFetch.call(this, input, init);
    };
  }
  var proto = XMLHttpRequest.prototype;
  var open = proto.open, setHeader = proto.setRequestHeader, send = proto.send;
  proto.open = function (method, url) {
    this.__bcSame = sameOrigin(url);
    this.__bcHasXrw = false;
    return open.apply(this, arguments);
  };
  proto.setRequestHeader = function (name, value) {
    if (String(name).toLowerCase() === 'x-requested-with') this.__bcHasXrw = true;
    return setHeader.apply(this, arguments);
  };
  proto.send = function () {
    try {
      if (this.__bcSame && !this.__bcHasXrw) setHeader.call(this, H, V);
    } catch (e) {}
    return send.apply(this, arguments);
  };
})();
"""

/**
 * Makes the login WebView present as the phone's own Chrome on every signal
 * Spotify checks. Call before the first load. Each part is skipped on a
 * WebView too old to support it, which leaves that signal as it was before.
 */
internal fun applySpotifySignInIdentity(webView: WebView, settings: WebSettings) {
    val version = chromeVersionOf(settings.userAgentString)

    if (version != null && WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
        val (major, full) = version
        fun brand(name: String, maj: String, fullVersion: String) =
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(name)
                .setMajorVersion(maj)
                .setFullVersion(fullVersion)
                .build()
        val brands = listOf(
            brand("Google Chrome", major, full),
            brand("Chromium", major, full),
            brand("Not_A Brand", "24", "24.0.0.0"),
        )
        runCatching {
            WebSettingsCompat.setUserAgentMetadata(
                settings,
                UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(full)
                    .setPlatform("Android")
                    .setPlatformVersion(Build.VERSION.RELEASE ?: "")
                    .setModel(Build.MODEL ?: "")
                    .setMobile(true)
                    .build(),
            )
        }
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
        runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet()) }
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                PLAIN_REQUESTED_WITH_SCRIPT,
                SPOTIFY_SIGN_IN_ORIGINS,
            )
        }
    }
}
