package com.music.bitchord

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Provider
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The Wear OS installer (libadb) pairs with the watch over TLS 1.3 on the bundled Conscrypt,
 * found by reflection, and derives the pairing key with exportKeyingMaterial. This runs that
 * same path on both ends of a loopback connection, so a Conscrypt upgrade that breaks it fails here.
 */
@RunWith(AndroidJUnit4::class)
class ConscryptAdbCompatTest {

    @Test
    fun exportKeyingMaterialMatchesOverTls13() {
        // As libadb's SslUtils does: the provider by class name, not the Conscrypt API.
        val provider = Class.forName("org.conscrypt.OpenSSLProvider").getDeclaredConstructor().newInstance() as Provider
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(
                X500Name("CN=adb"), BigInteger.ONE, Date(now - 60_000), Date(now + 3_600_000), X500Name("CN=adb"), keys.public,
            ).build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)),
        )
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("adb", keys.private, CharArray(0), arrayOf(cert))
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }.keyManagers
        // Pairing authenticates with the shared code, not the certificate, so libadb trusts any peer.
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val context = SSLContext.getInstance("TLSv1.3", provider).apply { init(keyManagers, trustAll, null) }

        val server = context.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val pool = Executors.newSingleThreadExecutor()
        try {
            val serverSide = pool.submit<ByteArray> {
                (server.accept() as SSLSocket).use { it.startHandshake(); Conscrypt.exportKeyingMaterial(it, LABEL, null, 64) }
            }
            val clientKey = (context.socketFactory.createSocket("127.0.0.1", server.localPort) as SSLSocket).use {
                it.startHandshake()
                assertEquals("TLSv1.3", it.session.protocol)
                Conscrypt.exportKeyingMaterial(it, LABEL, null, 64)
            }
            assertEquals(64, clientKey.size)
            assertArrayEquals(serverSide.get(), clientKey)
        } finally {
            server.close()
            pool.shutdownNow()
        }
    }

    private companion object {
        // libadb's pairing label.
        const val LABEL = "adb-label\u0000"
    }
}
