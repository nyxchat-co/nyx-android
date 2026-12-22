package com.nyx.nyxchat.data.transfer

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The key agreement of a device-to-device transfer (session mode).
 *
 * **Transcript** = the UTF-8 bytes of the QR text exactly as scanned, then the 32 bytes of `pk_new`
 * (the new phone's ephemeral X25519 public key). Nothing else, no separators: the QR text has a
 * fixed alphabet and `pk_new` a fixed length.
 *
 * - `proof = HMAC-SHA256(psk, transcript)`: the new phone shows it saw the QR.
 * - `K = HKDF-SHA256(ikm = X25519(own private, peer public), salt = sid, info = "nyx-transfer-v1" || SHA-256(transcript))`, 32 bytes.
 * - `SAS = HKDF-SHA256(K, salt = empty, info = "sas", 4 bytes) as an unsigned int mod 10^6`, six digits.
 * - `confirmTag = HKDF-SHA256(K, salt = empty, info = "nyx-transfer-v1 confirm", 32 bytes)`: the old
 *   phone sends it once its user confirmed the SAS; the new phone checks it, so a different K on
 *   the two sides (a man in the middle) ends the transfer on the new phone as well.
 *
 * X25519 and HKDF are Tink's subtle classes (Tink 1.23.0: `X25519.generatePrivateKey`,
 * `publicFromPrivate`, `computeSharedSecret`, `Hkdf.computeHkdf("HmacSha256", ...)`).
 * Low-order and non-canonical peer keys all produce an all-zero shared secret; [deriveSessionKey]
 * refuses that result itself (checked in constant time) and does not rely on Tink for it.
 *
 * Keys derived from K (K itself never leaves this layer, and is zeroed once these exist):
 * - `archiveKey = HKDF(K, info = "nyx-transfer-v1 archive", 32)`: handed to the archive layer as
 *   `TransferChannel.sessionKey`.
 * - `ackKey = HKDF(K, info = "nyx-transfer-v1 ack-key", 32)` and
 *   `ackTag = HMAC(ackKey, "nyx-transfer-v1 imported")`: the new phone sends it once the import
 *   has been committed; the old phone retires only on a verified one.
 * Every secret compare is constant time. Callers zero the keys they hold.
 */
object PairingCrypto {
    const val KEY_SIZE = 32
    private const val HMAC = "HmacSha256"
    private val INFO = "nyx-transfer-v1".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    class KeyPair(val privateKey: ByteArray, val publicKey: ByteArray) {
        fun zero() {
            privateKey.fill(0)
        }

        override fun toString() = "KeyPair"
    }

    fun generateKeyPair(): KeyPair {
        val priv = X25519.generatePrivateKey()
        return KeyPair(priv, X25519.publicFromPrivate(priv))
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun transcript(qrBytes: ByteArray, pkNew: ByteArray): ByteArray = qrBytes + pkNew

    fun proof(psk: ByteArray, transcript: ByteArray): ByteArray = hmac(psk, transcript)

    fun verifyProof(psk: ByteArray, transcript: ByteArray, proof: ByteArray): Boolean {
        val expected = hmac(psk, transcript)
        try {
            return constantTimeEquals(expected, proof)
        } finally {
            expected.fill(0)
        }
    }

    /** The 32 byte session key K. Throws [java.security.GeneralSecurityException] on a bad peer key. */
    fun deriveSessionKey(ownPrivate: ByteArray, peerPublic: ByteArray, sid: ByteArray, transcript: ByteArray): ByteArray {
        val shared = X25519.computeSharedSecret(ownPrivate, peerPublic)
        try {
            if (MessageDigest.isEqual(shared, ByteArray(shared.size))) throw java.security.InvalidKeyException("low-order point")
            val info = INFO + MessageDigest.getInstance("SHA-256").digest(transcript)
            return Hkdf.computeHkdf(HMAC, shared, sid, info, KEY_SIZE)
        } finally {
            shared.fill(0)
        }
    }

    fun sas(key: ByteArray): String {
        val b = Hkdf.computeHkdf(HMAC, key, ByteArray(0), "sas".toByteArray(Charsets.US_ASCII), 4)
        val n = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
        b.fill(0)
        return (n % 1_000_000L).toString().padStart(6, '0')
    }

    fun confirmTag(key: ByteArray): ByteArray = Hkdf.computeHkdf(HMAC, key, ByteArray(0), "nyx-transfer-v1 confirm".toByteArray(Charsets.US_ASCII), 32)

    fun archiveKey(key: ByteArray): ByteArray = Hkdf.computeHkdf(HMAC, key, ByteArray(0), "nyx-transfer-v1 archive".toByteArray(Charsets.US_ASCII), 32)

    fun ackKey(key: ByteArray): ByteArray = Hkdf.computeHkdf(HMAC, key, ByteArray(0), "nyx-transfer-v1 ack-key".toByteArray(Charsets.US_ASCII), 32)

    fun ackTag(ackKey: ByteArray): ByteArray = hmac(ackKey, "nyx-transfer-v1 imported".toByteArray(Charsets.US_ASCII))

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
