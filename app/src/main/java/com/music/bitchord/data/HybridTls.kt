package com.music.bitchord.data

import android.util.Log
import org.conscrypt.Conscrypt
import java.security.KeyStore
import java.security.Provider
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS that offers the hybrid post-quantum key exchange X25519MLKEM768. The bundled
 * Conscrypt (2.7+) puts it first by default, while the platform's own TLS does not
 * (checked on API 26 and 36). That protects traffic recorded today from being
 * decrypted later by a quantum computer. Servers without it fall back to X25519.
 *
 * Only the handshake comes from Conscrypt. Certificates are still checked by the
 * platform trust manager (system CAs, Network Security Config), and Conscrypt is
 * not installed as a process-wide provider, so other libraries keep the platform stack.
 *
 * Returns null, and the app keeps the platform stack, if Conscrypt can't load.
 */
internal fun hybridTls(provider: () -> Provider = Conscrypt::newProvider): Pair<SSLSocketFactory, X509TrustManager>? =
    runCatching {
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
        val context = SSLContext.getInstance("TLS", provider()).apply { init(null, arrayOf(trust), null) }
        context.socketFactory to trust
    }.onFailure { Log.w("BitChord", "Hybrid TLS unavailable, using the platform stack", it) }.getOrNull()
