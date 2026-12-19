package com.music.bitchord

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.data.Http
import com.music.bitchord.data.appTls
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.CertificateException
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * The app's HTTPS offers the hybrid post-quantum key exchange (spec/SPEC-pq-tls-client.md, AC1).
 *
 * Any Cloudflare host echoes the group it agreed as `kex=`. Needs a device and the
 * network, so it runs with connectedDevDebugAndroidTest, not in CI.
 */
@RunWith(AndroidJUnit4::class)
class PqTlsHandshakeTest {

    private fun kex(client: OkHttpClient): String? =
        client.newCall(Request.Builder().url(TRACE_URL).build()).execute().use { response ->
            response.body.string().lineSequence().firstOrNull { it.startsWith("kex=") }?.removePrefix("kex=")
        }

    @Test
    fun sharedClientNegotiatesHybridMlKem() = assertEquals(PQ_GROUP, kex(Http.client))

    @Test
    fun transportClientNegotiatesHybridMlKem() = assertEquals(PQ_GROUP, kex(Http.transportClient))

    /** Listen Together, Last.fm, JioSaavn and the module fetcher build their own OkHttp. */
    @Test
    fun clientBuiltOutsideHttpNegotiatesHybridMlKem() = assertEquals(PQ_GROUP, kex(OkHttpClient.Builder().appTls().build()))

    /** Conscrypt's sockets must still carry ALPN, or every stream drops to HTTP/1.1. */
    @Test
    fun sharedClientKeepsHttp2() = Http.client.newCall(Request.Builder().url(TRACE_URL).build()).execute().use {
        assertEquals(Protocol.HTTP_2, it.protocol)
    }

    @Test
    fun artworkClientNegotiatesHybridMlKem() = assertEquals(
        PQ_GROUP,
        kex((InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BitChordApplication).coilHttpClient),
    )

    /**
     * AC2 + AC3 in one handshake. The server is this device's platform TLS, which offers classical
     * groups only on older Android. TLS 1.3 checks the certificate after the key exchange, so a
     * failure on trust (not on groups) proves the classical fallback works and that a self-signed
     * certificate is still refused.
     */
    @Test
    fun untrustedClassicalServerFailsOnTrustNotKeyExchange() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(
                X500Name("CN=localhost"), BigInteger.ONE, Date(now - 60_000), Date(now + 3_600_000),
                X500Name("CN=localhost"), keys.public,
            ).build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)),
        )
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("server", keys.private, CharArray(0), arrayOf(cert))
        }
        val serverContext = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }.keyManagers, null, null)
        }
        val server = serverContext.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val accept = thread { runCatching { server.accept().use { (it as SSLSocket).startHandshake() } } }
        try {
            val error = runCatching {
                Http.client.newCall(Request.Builder().url("https://localhost:${server.localPort}/").build()).execute().close()
            }.exceptionOrNull()
            assertTrue("expected a TLS failure, got $error", error is SSLHandshakeException)
            assertTrue(
                "handshake must fail on the certificate, not the key exchange: $error",
                generateSequence(error) { it.cause }.any { it is CertificateException },
            )
        } finally {
            server.close()
            accept.join(5_000)
        }
    }

    private companion object {
        const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
        const val PQ_GROUP = "X25519MLKEM768"
    }
}
