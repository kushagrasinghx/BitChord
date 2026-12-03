package com.music.bitchord.data

import java.security.Provider
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The TV build doesn't bundle Conscrypt, so it keeps the platform TLS stack.
 * shortcut: no post-quantum key exchange on TV; add conscrypt-android to tv and drop this file once the APK size is agreed.
 */
@Suppress("UNUSED_PARAMETER")
internal fun hybridTls(provider: () -> Provider? = { null }): Pair<SSLSocketFactory, X509TrustManager>? = null
