package com.nyx.nyxchat.data.attachments.crypto

import java.io.ByteArrayOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HKDF with HMAC-SHA256 (RFC 5869), over the platform's `Mac`, so `nyx-blob-1` needs no new
 * dependency. `HkdfTest` pins it to the RFC's own test cases.
 */
internal object Hkdf {

    private const val ALGORITHM = "HmacSHA256"
    private const val HASH_LENGTH = 32
    private const val MAX_BLOCKS = 255

    /**
     * `PRK = HMAC-SHA256(key = salt, message = ikm)`. An empty [salt] stands for 32 zero bytes,
     * as the RFC says (and as HMAC would treat it; `SecretKeySpec` refuses an empty key).
     */
    fun extract(salt: ByteArray, ikm: ByteArray): ByteArray = hmac(if (salt.isEmpty()) ByteArray(HASH_LENGTH) else salt, ikm)

    /**
     * `T(1) ‖ T(2) ‖ …` cut to [length] bytes, where `T(i) = HMAC(prk, T(i−1) ‖ info ‖ i)`.
     */
    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..MAX_BLOCKS * HASH_LENGTH) { "HKDF-SHA256 produces 1 to ${MAX_BLOCKS * HASH_LENGTH} bytes" }
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(prk, ALGORITHM)) }
        val output = ByteArrayOutputStream(length + HASH_LENGTH)
        var previous = ByteArray(0)
        var counter = 1
        while (output.size() < length) {
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous.fill(0)
            previous = mac.doFinal()
            output.write(previous)
            counter++
        }
        previous.fill(0)
        val block = output.toByteArray()
        return block.copyOf(length).also { block.fill(0) }
    }

    private fun hmac(key: ByteArray, message: ByteArray): ByteArray = Mac.getInstance(ALGORITHM).run {
        init(SecretKeySpec(key, ALGORITHM))
        doFinal(message)
    }
}
