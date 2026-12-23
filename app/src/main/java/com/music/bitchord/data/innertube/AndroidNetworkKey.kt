package com.music.bitchord.data.innertube

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.music.bitchord.data.YouTubeAddressFamily
import java.security.MessageDigest

/**
 * The phone's answer to [YouTubeAddressFamily.networkKey]: which network
 * YouTube is being reached over, stable enough that a network found to need
 * IPv4 is recognised the next time it is joined.
 *
 * A mobile network is its carrier: the serving operator's MCC and MNC, readable
 * without any permission. Any other network is its default gateways, DNS
 * servers and search domains, all from [LinkProperties]. A Wi-Fi name would
 * read better, but it needs location access. The key is hashed, so what is
 * kept on disk says nothing of the network it came from.
 *
 * Kept current by a default-network callback rather than worked out when
 * asked, since it is asked on every YouTube DNS lookup.
 */
internal object AndroidNetworkKey {

    @Volatile
    private var current = UNKNOWN

    fun install(context: Context) {
        val app = context.applicationContext
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return
        val telephony = app.getSystemService(TelephonyManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var caps: NetworkCapabilities? = null
            private var link: LinkProperties? = null

            override fun onAvailable(network: Network) = synchronized(this) {
                caps = null
                link = null
                current = UNKNOWN
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                synchronized(this) {
                    caps = capabilities
                    publish()
                }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                synchronized(this) {
                    link = linkProperties
                    publish()
                }

            override fun onLost(network: Network) = synchronized(this) {
                caps = null
                link = null
                current = UNKNOWN
            }

            private fun publish() {
                val c = caps ?: return
                val l = link ?: return
                current = runCatching { keyFor(c, l, telephony) }.getOrDefault(UNKNOWN)
            }
        }
        if (runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess) {
            YouTubeAddressFamily.networkKey = { current }
        }
    }

    private fun keyFor(caps: NetworkCapabilities, link: LinkProperties, telephony: TelephonyManager?): String {
        val identity = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn|" + linkIdentity(link)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                "cell|" + (carrier(telephony) ?: linkIdentity(link))
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi|" + linkIdentity(link)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth|" + linkIdentity(link)
            else -> "other|" + linkIdentity(link)
        }
        return sha256(identity).take(16)
    }

    /** The data SIM's serving network, as MCC+MNC; null when the phone won't say. */
    private fun carrier(telephony: TelephonyManager?): String? {
        telephony ?: return null
        val dataSim = SubscriptionManager.getDefaultDataSubscriptionId()
        val forData = if (dataSim != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            runCatching { telephony.createForSubscriptionId(dataSim) }.getOrNull()
        } else {
            null
        }
        return (forData ?: telephony).networkOperator?.takeIf { it.isNotBlank() }
    }

    private fun linkIdentity(link: LinkProperties): String {
        val gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway?.hostAddress }.sorted()
        val dns = link.dnsServers.mapNotNull { it.hostAddress }.sorted()
        return "gw=${gateways.joinToString(",")};dns=${dns.joinToString(",")};domains=${link.domains.orEmpty()}"
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private const val UNKNOWN = YouTubeAddressFamily.UNKNOWN_NETWORK
}
