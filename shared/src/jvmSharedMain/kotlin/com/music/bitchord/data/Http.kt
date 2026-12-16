package com.music.bitchord.data

import com.music.bitchord.data.proxy.ProxyRouter
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * One shared OkHttp transport for the whole app, with a WebDAV-authenticated
 * wrapper for the configured WebDAV server. Both clients share the dispatcher,
 * connection pool and DNS. Callers talking to third-party source endpoints use
 * [transportClient], so a hostname match cannot attach the WebDAV credential.
 *
 * Sharing matters: googlevideo binds a stream URL to the connection context of
 * the `player` request that minted it. If Innertube and ExoPlayer used
 * separate HTTP stacks they could resolve to different addresses and the
 * media fetch would come back 403. Sharing the transport keeps DNS and
 * connection pooling identical for both. It does not keep the address family
 * identical: the player request and the media fetch go to different hosts,
 * and fast fallback picks IPv4 or IPv6 for each connection on its own. That
 * part is [YouTubeAddressFamily]'s, through the resolver and guard installed
 * below.
 *
 * That sharing has a cost the defaults don't budget for. Every request the
 * app makes — [Innertube]'s player/browse calls, NewPipe's own signature and
 * `next`-endpoint fetches, [ChunkedDataSource][com.music.bitchord.playback.ChunkedDataSource]
 * and [AudioCache][com.music.bitchord.playback.AudioCache]'s multi-megabyte
 * chunk downloads, and every [StreamResolver] probe — funnels through this
 * transport, and OkHttp's stock [Dispatcher] allows only 5 requests in
 * flight to a single host at a time. A track streaming while its successor
 * pre-caches is two or three of those requests already; a resolve running
 * alongside them queues behind whichever is occupying the rest — invisibly,
 * since a request stuck in OkHttp's queue and a slow server both just look
 * like a request that took several extra seconds. Sized well past anything
 * this app actually drives concurrently, so the queue is never the reason a
 * request was slow.
 */
object Http {

    // ---- Temporary data-usage instrumentation --------------------------
    //
    // Added to answer, with real numbers instead of code-reading, which of
    // this app's network callers actually account for the reported data
    // usage (issue #48): every request funnels through this one client, so
    // a network interceptor here sees every byte the app receives,
    // regardless of which subsystem asked for it. Categorised by host —
    // googlevideo.com is YouTube's own audio bytes (and StreamResolver's
    // probes, distinguishable by their small actual read against a 2MB
    // Range ask), a canvas provider's CDN is motion artwork, youtube.com /
    // youtubei is API/extraction traffic. Grep logcat for "BCDataUsage"
    // during a play session; each line is one response with its actual
    // transferred bytes and the running total for its host.
    //
    // Left in place rather than deleted — the investigation this served is
    // not the last one this app will need — but off by default: flip to
    // true only while actively measuring. Wrapping every response body in a
    // counting source and writing a log line per request is not free, and
    // paying that on every install for a question already answered is the
    // wrong trade.
    private const val USAGE_LOGGING_ENABLED = false
    private const val USAGE_TAG = "BCDataUsage"
    private val usageTotals = ConcurrentHashMap<String, AtomicLong>()

    /** Closing an idle TLS socket can perform network I/O, so never do it on the caller's thread. */
    private val connectionEvictor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "BitChord-connection-evictor").apply { isDaemon = true }
    }

    private class CountingSource(source: Source, private val onClose: (Long) -> Unit) :
        ForwardingSource(source) {
        private var bytes = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = super.read(sink, byteCount)
            if (read > 0) bytes += read
            return read
        }
        override fun close() {
            super.close()
            onClose(bytes)
        }
    }

    private class CountedBody(
        private val delegate: ResponseBody,
        private val counted: BufferedSource,
    ) : ResponseBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun source() = counted
    }

    private val usageInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        val body = response.body
        if (body == null) {
            response
        } else {
            val host = request.url.host
            val range = request.header("Range")
            val counting = CountingSource(body.source()) { bytes ->
                val total = usageTotals.computeIfAbsent(host) { AtomicLong() }.addAndGet(bytes)
                DebugLog.d(
                    USAGE_TAG,
                    "$host ${request.method} ${request.url.encodedPath} " +
                        "range=$range status=${response.code} bytes=$bytes total[$host]=$total",
                )
            }.buffer()
            response.newBuilder().body(CountedBody(body, counting)).build()
        }
    }
    // ---- End temporary instrumentation ----------------------------------

    /**
     * Adds the WebDAV Basic credential to requests aimed at the configured
     * server, so both PROPFIND listings and ExoPlayer's media fetches (which
     * share this client via OkHttpDataSource) authenticate the same way.
     *
     * Read off [com.music.bitchord.data.webdav.WebDavAuth] rather than prefs
     * so the network layer never touches storage: AppSettings publishes here.
     */
    private val webDavInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        if (request.header("Authorization") == null &&
            com.music.bitchord.data.webdav.WebDavAuth.shouldAuthorize(request.url.host)
        ) {
            val header = com.music.bitchord.data.webdav.WebDavAuth.authHeader
            if (!header.isNullOrBlank()) {
                return@Interceptor chain.proceed(
                    request.newBuilder().header("Authorization", header).build(),
                )
            }
        }
        chain.proceed(request)
    }

    /**
     * The dispatcher's thread pool, which nothing outside this object can shut down.
     *
     * Ktor's OkHttp engine, on [io.ktor.client.HttpClient.close], shuts down the
     * dispatcher executor of the client it built from `preconfigured`. That client
     * comes from `newBuilder()`, so it shares this app-wide dispatcher. Closing any
     * one of those Ktor clients (Discord's, for one, on every RPC stop or account
     * lookup) left every later async call in the app failing with "executor
     * rejected" until the process died. Shutdown is a no-op here, so the pool lives
     * as long as the process does. Its threads still die after a minute idle.
     */
    private class ProcessLifetimeExecutor(
        private val delegate: ExecutorService,
    ) : AbstractExecutorService() {
        override fun execute(command: Runnable) = delegate.execute(command)
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = false
    }

    private val dispatcherExecutor: ExecutorService = ProcessLifetimeExecutor(
        // OkHttp's own default pool: unbounded, no queue, idle threads reaped.
        ThreadPoolExecutor(0, Int.MAX_VALUE, 60, TimeUnit.SECONDS, SynchronousQueue()) { task ->
            Thread(task, "OkHttp Dispatcher").apply { isDaemon = false }
        },
    )

    /**
     * TLS stack for every client here, set by the app before the first request.
     * Android passes one that offers the post-quantum X25519MLKEM768 key exchange,
     * with the platform trust manager, so trust is unchanged. Null keeps the platform stack.
     */
    @Volatile
    var tls: Pair<SSLSocketFactory, X509TrustManager>? = null

    // Lazy, so the app can set [tls] before the first client is built.
    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .dispatcher(Dispatcher(dispatcherExecutor).apply { maxRequestsPerHost = 16 })
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            // YouTube on IPv4 only, on networks where the families split its link
            // from its media; everything else resolves as the system does.
            .dns(YouTubeAddressFamily.dns)
            .addInterceptor(YouTubeAddressFamily.connectGuard)
            // The selector is asked once per connection, so a proxy change takes
            // effect for new connections without rebuilding every client that was
            // derived from this one.
            .proxySelector(ProxyRouter.selector)
            .proxyAuthenticator(ProxyRouter.proxyAuthenticator)
            .addInterceptor(ProxyRouter.failClosedInterceptor)
            .appTls()
            .apply { if (USAGE_LOGGING_ENABLED) addNetworkInterceptor(usageInterceptor) }
            .build()
    }

    /**
     * Shared transport without ambient WebDAV credentials.
     *
     * Untrusted and third-party endpoints must use this client. A hostname that
     * happens to match the configured WebDAV server must not receive its Basic
     * credential just because another subsystem is making the request.
     */
    val transportClient: OkHttpClient get() = baseClient

    /**
     * The shared client plus the WebDAV credential for requests aimed at the
     * configured server. WebDAV listings, its media fetches and WebDAV cover
     * loads use this client; addon and module endpoints use [transportClient].
     */
    val client: OkHttpClient by lazy {
        baseClient.newBuilder()
            .addInterceptor(webDavInterceptor)
            .build()
    }

    /**
     * Drops pooled connections after a proxy change.
     *
     * A kept-alive socket was opened through the old route; reusing it would
     * quietly send the next request around the proxy the user just selected.
     */
    fun evictConnections() {
        connectionEvictor.execute { client.connectionPool.evictAll() }
    }
}

/**
 * Gives a client built outside [Http] the same TLS as [Http.client]. Use it on every
 * `OkHttpClient.Builder()`, and in Ktor's `engine { config { appTls() } }`.
 */
fun OkHttpClient.Builder.appTls(): OkHttpClient.Builder = apply {
    Http.tls?.let { (factory, trust) -> sslSocketFactory(factory, trust) }
}
