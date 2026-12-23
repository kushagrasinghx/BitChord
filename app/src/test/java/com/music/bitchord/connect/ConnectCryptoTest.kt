package com.music.bitchord.connect

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPrivateKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The phone's half of BitChord Connect's crypto against the vector the
 * desktop's crypto.ts produces (desktop/src/connect/crypto.test.ts in TeamBitChord/BitChord-PC holds
 * the same numbers). A difference here is a phone and a PC that can never
 * pair, so both tests change together or not at all.
 */
class ConnectCryptoTest {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val clientPriv = hex("11".repeat(32))
    private val clientPub = hex(
        "040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed" +
            "194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794",
    )
    private val serverPub = hex(
        "04d65a93977caa3d1b081852ff57a79e465f1660577304baead505dd3a48589cf3" +
            "50185e895372df6221ea3a137557e473fddb6755f05bd507c3c533fce9c91285",
    )
    private val clientNonce = hex("000102030405060708090a0b0c0d0e0f")
    private val serverNonce = hex("101112131415161718191a1b1c1d1e1f")

    @Test
    fun matchesTheDesktopVector() {
        val template = ConnectCrypto.generateKeyPair().public as ECPublicKey
        val clientPublic = ConnectCrypto.decodePublic(clientPub, template)
        assertArrayEquals(clientPub, ConnectCrypto.encodePublic(clientPublic))
        val clientPrivate = KeyFactory.getInstance("EC")
            .generatePrivate(ECPrivateKeySpec(BigInteger(1, clientPriv), template.params))
        val shared = ConnectCrypto.agree(KeyPair(clientPublic, clientPrivate), ConnectCrypto.decodePublic(serverPub, template))
        assertArrayEquals(hex("ccfc261f58193c98ca4ad4a53bbac6f0ee29bc4d48438090446908622ca79af6"), shared)

        val transcript = ConnectCrypto.transcript("pc-1", "phone-1", clientNonce, serverNonce, clientPub, serverPub)
        assertArrayEquals(hex("917f3df64a233368e3e6fd15c9a0299a88097a7e5f5c85373af37c212eb2cecd"), transcript)
        assertEquals("015679", ConnectCrypto.pairingCode(shared, transcript))

        val key = ConnectCrypto.pairingKey(shared, transcript)
        assertArrayEquals(hex("4395c41fe2edb50476682d294cc441beb83c3721cb756b86afe3a516db84d6bb"), key)

        val (c2s, s2c) = ConnectCrypto.sessionKeys(key, clientNonce, serverNonce)
        assertArrayEquals(hex("5a1cc364da8fec0cff7e5e1e14bab99412c950ea5b07f52ebad3144feed8c4cd"), c2s)
        assertArrayEquals(hex("5e0773202f352971f0ee9669dadf26d312e69dcb487e563f048af3bf45471565"), s2c)

        // The desktop's first sealed frame, opened by the phone's side of the channel.
        val frame = hex("0000000000000001127adc3851297a36a8a24bdb9988b8f379cba30a0503bff86b86cd81b0")
        val phone = ConnectCrypto.Channel(sendKey = s2c, receiveKey = c2s)
        assertEquals("{\"t\":\"ready\"}", phone.open(frame)?.decodeToString())
        // And never twice.
        assertNull(phone.open(frame))

        val desktop = ConnectCrypto.Channel(sendKey = c2s, receiveKey = s2c)
        assertArrayEquals(frame, desktop.seal("{\"t\":\"ready\"}".toByteArray()))
    }

    @Test
    fun forgedFramesAreRefused() {
        val key = ByteArray(32) { 7 }
        val (c2s, s2c) = ConnectCrypto.sessionKeys(key, clientNonce, serverNonce)
        val sealed = ConnectCrypto.Channel(c2s, s2c).seal("hello".toByteArray())
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertNull(ConnectCrypto.Channel(s2c, c2s).open(sealed))
    }

    @Test
    fun durationsRoundTrip() {
        assertEquals(225_000L, parseDurationMs("3:45"))
        assertEquals(3_723_000L, parseDurationMs("1:02:03"))
        assertEquals("3:45", formatDuration(225_000L))
        assertEquals("1:02:03", formatDuration(3_723_000L))
    }
}
