package com.music.bitchord.data.sources

import android.security.NetworkSecurityPolicy
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.sources.module.ModuleSandboxPolicy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Whether BitChord will send plain HTTP to [url]'s host, for the addresses a
 * person types in themselves: addons, WebDAV, a Resonance server.
 *
 * The manifest allows cleartext, because Android's network-security config
 * can name hosts but not address ranges, and an addon on a home server at
 * 192.168.x.x is the case that matters. So the line is drawn here instead:
 *
 *  - dev builds: any host, as before;
 *  - prod builds: only this phone (localhost, 127.0.0.1) and private-network
 *    addresses (192.168/16, 10/8, 172.16/12, 100.64/10 as Tailscale uses, IPv6
 *    unique-local), and `.local` names. Never link-local, and never a public
 *    host, where plain HTTP would put the traffic, and any addon token with
 *    it, on the open internet.
 *
 * The platform's own answer is still asked too, so a stricter policy set later
 * in the manifest is honoured.
 */
internal fun cleartextPermitted(url: String): Boolean {
    val host = url.trim().toHttpUrlOrNull()?.host ?: return true
    val platform = runCatching { NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host) }
        .getOrDefault(true)
    if (!platform) return false
    return BuildConfig.FLAVOR == "dev" || isLocalNetworkHost(host)
}

/**
 * This phone, an address on the local network, or a `.local` (mDNS) name such
 * as `nas.local`, which only ever resolves on the local network. Never a
 * public host, and never link-local.
 */
internal fun isLocalNetworkHost(host: String): Boolean {
    val h = host.lowercase().trimEnd('.')
    if (h.endsWith(".local") && ModuleSandboxPolicy.ipLiteral(h) == null) return true
    return ModuleSandboxPolicy.isLocalOrPrivateHost(h) && !ModuleSandboxPolicy.isLinkLocal(h)
}
