package com.music.bitchord

import com.music.bitchord.data.hybridTls
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
