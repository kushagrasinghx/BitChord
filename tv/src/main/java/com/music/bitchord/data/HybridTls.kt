package com.music.bitchord.data

import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The TV build doesn't bundle Conscrypt, so it keeps the platform TLS stack.
 * shortcut: no post-quantum key exchange on TV; add conscrypt-android to tv and drop this file once the APK size is agreed.
 */
internal fun hybridTls(): Pair<SSLSocketFactory, X509TrustManager>? = null
