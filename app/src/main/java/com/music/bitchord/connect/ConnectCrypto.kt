package com.music.bitchord.connect

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The cryptography of BitChord Connect, byte for byte what the desktop app's
 * `desktop/src/connect/crypto.ts` (TeamBitChord/BitChord-PC) does: change one and the other
 * together, and keep `ConnectCryptoTest`'s vector passing on both.
 *
 * - **Pairing** is an ephemeral P-256 ECDH. Both screens show a six-digit
 *   code taken from the shared secret and everything both sides said, so a
 *   device in the middle shows different codes and the listener says no.
 * - **The pairing key** comes out of the same secret and is kept by both.
 * - **Each connection** derives two AES-256-GCM keys from the pairing key and
 *   both hellos' nonces, one per direction, so a recorded session can't be
 *   replayed into a new one. A frame is an 8-byte counter and the sealed JSON;
 *   the counter is the nonce's tail and only ever goes up.
 */
object ConnectCrypto {

    private const val PAIR_CONTEXT = "bitchord-connect/v1 pair"
    private const val KEY_INFO = "bitchord-connect/v1 key"
    private const val SESSION_INFO = "bitchord-connect/v1 session"
    const val NONCE_BYTES = 16
    private const val TAG_BITS = 128

    private val random = SecureRandom()

    fun nonce(): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    fun randomId(): String = ByteArray(12).also(random::nextBytes).toHex()

    // ---- P-256 ----------------------------------------------------------------

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** X9.62 uncompressed: 0x04, then X and Y, 32 bytes each. */
    fun encodePublic(key: ECPublicKey): ByteArray {
        val out = ByteArray(65)
        out[0] = 4
        key.w.affineX.toFixed(32).copyInto(out, 1)
        key.w.affineY.toFixed(32).copyInto(out, 33)
        return out
    }

    fun decodePublic(raw: ByteArray, like: ECPublicKey): ECPublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "not an uncompressed P-256 point" }
        val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, like.params)) as ECPublicKey
    }

    /** The shared X coordinate, 32 bytes — what Node's `ECDH.computeSecret` answers. */
    fun agree(own: KeyPair, peer: ECPublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(peer, true)
            generateSecret()
        }.let { if (it.size == 32) it else BigInteger(1, it).toFixed(32) }

    // ---- Pairing ----------------------------------------------------------------

    /** What both sides hash: who they are, what they said, in the dialler's order. */
    fun transcript(
        clientId: String,
        serverId: String,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        clientPub: ByteArray,
        serverPub: ByteArray,
    ): ByteArray = MessageDigest.getInstance("SHA-256").run {
        update(PAIR_CONTEXT.toByteArray())
        update(0)
        update(clientId.toByteArray())
        update(0)
        update(serverId.toByteArray())
        update(0)
        update(clientNonce)
        update(serverNonce)
        update(clientPub)
        update(serverPub)
        digest()
    }

    /** The six digits both screens show. */
    fun pairingCode(shared: ByteArray, transcript: ByteArray): String {
        val mac = hmac(shared, transcript)
        val n = ByteBuffer.wrap(mac, 0, 4).int and 0x7fffffff
        return (n % 1_000_000).toString().padStart(6, '0')
    }

    fun pairingKey(shared: ByteArray, transcript: ByteArray): ByteArray =
        hkdf(shared, transcript, KEY_INFO.toByteArray(), 32)

    // ---- Sessions -------------------------------------------------------------------

    /** The dialler's sending key and the listener's, in that order. */
    fun sessionKeys(pairingKey: ByteArray, clientNonce: ByteArray, serverNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val okm = hkdf(pairingKey, clientNonce + serverNonce, SESSION_INFO.toByteArray(), 64)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64)
    }

    /** One direction of a session: seals with an ever-rising counter, opens only ones above the last. */
    class Channel(sendKey: ByteArray, receiveKey: ByteArray) {
        private val sendKey = SecretKeySpec(sendKey, "AES")
        private val receiveKey = SecretKeySpec(receiveKey, "AES")
        private var sent = 0L
        private var received = 0L

        @Synchronized
        fun seal(plain: ByteArray): ByteArray {
            val counter = ++sent
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(TAG_BITS, iv(counter)))
            val sealed = cipher.doFinal(plain)
            return ByteBuffer.allocate(8 + sealed.size).putLong(counter).put(sealed).array()
        }

        /** Null for anything forged, damaged or replayed. */
        @Synchronized
        fun open(frame: ByteArray): ByteArray? {
            if (frame.size < 8 + TAG_BITS / 8) return null
            val counter = ByteBuffer.wrap(frame, 0, 8).long
            if (counter <= received) return null
            val plain = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, receiveKey, GCMParameterSpec(TAG_BITS, iv(counter)))
                cipher.doFinal(frame, 8, frame.size - 8)
            }.getOrNull() ?: return null
            received = counter
            return plain
        }

        private fun iv(counter: Long) = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()
    }

    // ---- Primitives -------------------------------------------------------------------

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    /** RFC 5869, as Node's `hkdfSync('sha256', …)`. An empty salt is 32 zero bytes. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var block = 1
        while (written < length) {
            previous = hmac(prk, previous + info + byteArrayOf(block.toByte()))
            val n = minOf(previous.size, length - written)
            previous.copyInto(out, written, 0, n)
            written += n
            block++
        }
        return out
    }

    private fun BigInteger.toFixed(size: Int): ByteArray {
        val raw = toByteArray()
        return when {
            raw.size == size -> raw
            raw.size > size -> raw.copyOfRange(raw.size - size, raw.size)
            else -> ByteArray(size - raw.size) + raw
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
