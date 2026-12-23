package com.music.bitchord.data

import okhttp3.Dns
import okhttp3.Interceptor
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether YouTube is reached over IPv4 only, network by network.
 *
 * googlevideo ties a stream URL to the address of the `player` request that
 * minted it. That request (youtubei.googleapis.com, music.youtube.com) and the
 * media fetch (`*.googlevideo.com`) are different hosts on different
 * connections, and OkHttp's fast fallback races IPv6 against IPv4 for each
 * connection on its own. So on a dual-stack network one of them can leave over
 * IPv6 and the other over IPv4, and the URL answers 403. Every client then
 * fails the same way, and the track sits buffering while the resolver walks
 * through all of them.
 *
 * Pinning both to IPv4 takes the race away. That is not done everywhere,
 * because IPv4 is the shared, carrier-NATed address on many mobile networks
 * and the one Google is most suspicious of. Instead a refused link earns one
 * more ask of the same client with YouTube pinned to IPv4 on this network
 * ([beginTrial]). If that link plays, the network is remembered as one that
 * needs it, across launches. If it is refused too, IPv4 was not the problem,
 * and the network is left alone for [TRIAL_COOLDOWN_MS].
 *
 * Only YouTube's hosts are affected ([isYouTubeHost]); everything else the
 * shared client fetches resolves as it always did.
 */
object YouTubeAddressFamily {

    /** Where the networks that need IPv4 are kept between launches. */
    interface Store {
        fun read(): String?
        fun write(value: String)
    }

    /**
     * The network currently in use, as an opaque key. Asked on every YouTube
     * DNS lookup, so it must be cheap: the platform keeps it current rather
     * than working it out here. Without one, every network is the same one.
     */
    @Volatile
    var networkKey: () -> String = { UNKNOWN_NETWORK }

    /**
     * The key for a network not known yet: before the platform first says, or
     * between two networks. Pinned like any other while it lasts, but never
     * kept, since the next launch's unknown network is not this one.
     */
    const val UNKNOWN_NETWORK = "unknown"

    @Volatile
    private var store: Store? = null

    /** Networks YouTube is pinned to IPv4 on, oldest first; a trial in progress is among them. */
    private val ipv4Networks = LinkedHashSet<String>()

    /** Networks a trial is running on, which [ipv4Networks] holds without having persisted. */
    private val trials = HashSet<String>()

    /** When IPv4 last failed to help on a network. */
    private val noHelpAt = ConcurrentHashMap<String, Long>()

    fun install(store: Store) {
        this.store = store
        val saved = runCatching { store.read() }.getOrNull().orEmpty()
            .lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        synchronized(this) { ipv4Networks.addAll(saved) }
    }

    /** Whether YouTube goes over IPv4 only on the network in use. */
    fun ipv4Only(): Boolean {
        val key = networkKey()
        return synchronized(this) { key in ipv4Networks }
    }

    fun isYouTubeHost(host: String): Boolean {
        val h = host.lowercase()
        return YOUTUBE_DOMAINS.any { h == it || h.endsWith(".$it") }
    }

    /**
     * The system resolver, with YouTube's answers cut to their IPv4 addresses
     * while [ipv4Only]. A host with no IPv4 address keeps all of its own: a
     * fetch over the wrong family can still succeed, one with no address
     * cannot.
     */
    val dns = Dns { host -> addressesFor(host, Dns.SYSTEM.lookup(host)) }

    internal fun addressesFor(host: String, all: List<InetAddress>): List<InetAddress> {
        if (!isYouTubeHost(host) || !ipv4Only()) return all
        return all.filter { it is Inet4Address }.ifEmpty { all }
    }

    /**
     * Unpins a network whose IPv4 cannot connect at all. The key that
     * remembered it may match a network that only looks the same, or the
     * network may have lost its IPv4 route. A refused link costs one retry;
     * a pinned family with no route costs every track.
     */
    val connectGuard = Interceptor { chain ->
        try {
            chain.proceed(chain.request())
        } catch (e: ConnectException) {
            onConnectFailed(chain.request().url.host)
            throw e
        } catch (e: NoRouteToHostException) {
            onConnectFailed(chain.request().url.host)
            throw e
        }
    }

    /**
     * A googlevideo link was refused. If IPv4 has not been tried on this
     * network, or not recently, pins YouTube to it and drops the idle
     * connections opened the other way.
     *
     * @return the network the trial runs on, to hand to [endTrial] once the
     *   link minted next has been tried; null when no trial is worth running,
     *   and the refusal is the client's.
     */
    fun beginTrial(): String? {
        val key = networkKey()
        val now = MonotonicClock.nowMs()
        noHelpAt[key]?.let { if (now - it < TRIAL_COOLDOWN_MS) return null }
        synchronized(this) {
            if (key in ipv4Networks) return null
            ipv4Networks += key
            trials += key
        }
        Http.evictConnections()
        TrackLog.w(TAG, "link refused; asking again with YouTube on IPv4 only for this network (${short(key)})")
        return key
    }

    /** How the link minted during [beginTrial]'s trial on [key] fared. */
    fun endTrial(key: String, played: Boolean) {
        if (played) {
            val saved = synchronized(this) {
                if (!trials.remove(key)) return
                confirmed()
            }
            persist(saved)
            TrackLog.w(TAG, "IPv4 fixed the refusal; YouTube stays on IPv4 for this network (${short(key)})")
        } else {
            synchronized(this) {
                if (!trials.remove(key)) return
                ipv4Networks -= key
            }
            noHelpAt[key] = MonotonicClock.nowMs()
            Http.evictConnections()
            TrackLog.w(TAG, "refused over IPv4 too; not the address family on this network (${short(key)})")
        }
    }

    private fun onConnectFailed(host: String) {
        if (!isYouTubeHost(host)) return
        val key = networkKey()
        val saved = synchronized(this) {
            if (key !in ipv4Networks) return
            ipv4Networks -= key
            trials -= key
            confirmed()
        }
        persist(saved)
        noHelpAt[key] = MonotonicClock.nowMs()
        TrackLog.w(TAG, "IPv4 could not connect to $host; YouTube back on either family here (${short(key)})")
    }

    /** The pinned networks a trial has finished on; under the lock. */
    private fun confirmed(): String = (ipv4Networks - trials - UNKNOWN_NETWORK).joinToString("\n")

    private fun persist(joined: String) {
        // Oldest first, so the cap forgets the networks least recently found.
        val kept = joined.lines().filter(String::isNotEmpty).takeLast(MAX_REMEMBERED)
        runCatching { store?.write(kept.joinToString("\n")) }
    }

    /** Enough of a key to tell networks apart in a log, and nothing of what it was made from. */
    private fun short(key: String) = key.hashCode().toUInt().toString(16)

    /** For tests: every network forgotten. */
    internal fun reset() {
        synchronized(this) {
            ipv4Networks.clear()
            trials.clear()
        }
        noHelpAt.clear()
        networkKey = { UNKNOWN_NETWORK }
        store = null
    }

    private const val TAG = "YouTubeIPv4"
    private const val TRIAL_COOLDOWN_MS = 30 * 60 * 1000L
    private const val MAX_REMEMBERED = 16

    /** The player request's hosts and the media's: the two that must leave by the same family. */
    private val YOUTUBE_DOMAINS = listOf(
        "googlevideo.com",
        "youtube.com",
        "youtubei.googleapis.com",
        "youtube-nocookie.com",
    )
}
