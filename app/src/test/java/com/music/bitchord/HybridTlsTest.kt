package com.music.bitchord

import com.music.bitchord.data.Http
import com.music.bitchord.data.appTls
import com.music.bitchord.data.hybridTls
import okhttp3.OkHttpClient
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import javax.net.ssl.SSLContext

/** Conscrypt itself only loads on a device; PqTlsHandshakeTest covers the real handshake. */
class HybridTlsTest {

    @Test
    fun providerThatFailsToLoadFallsBackToPlatformStack() {
        assertNull(hybridTls { throw UnsatisfiedLinkError("no conscrypt_jni for this ABI") })
    }

    @Test
    fun workingProviderGivesASocketFactoryAndTrustManager() {
        val provider = SSLContext.getDefault().provider
        assertNotNull(hybridTls { provider })
    }

    @Test
    fun appTlsAppliesTheConfiguredStackAndNothingWhenUnset() {
        val tls = hybridTls { SSLContext.getDefault().provider }!!
        val before = Http.tls
        try {
            Http.tls = tls
            val client = OkHttpClient.Builder().appTls().build()
            assertSame(tls.first, client.sslSocketFactory)
            assertSame(tls.second, client.x509TrustManager)

            Http.tls = null
            assertNotSame(tls.first, OkHttpClient.Builder().appTls().build().sslSocketFactory)
        } finally {
            Http.tls = before
        }
    }
}
