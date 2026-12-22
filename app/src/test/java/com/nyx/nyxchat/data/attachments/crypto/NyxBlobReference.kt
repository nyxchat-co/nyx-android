package com.nyx.nyxchat.data.attachments.crypto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A second, deliberately plain implementation of `nyx-blob-1` (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`") for the
 * tests: whole objects in memory, every step written out against `javax.crypto` directly.
 *
 * It shares no code with [BlobCipher], [Hkdf] or [BlobBuckets]. [BlobFixtureGenerator] writes
 * `blob_fixture.json` with it, so the vectors the production code is checked against were not
 * produced by the production code. The tamper tests use [encrypt]'s two overrides to build the
 * objects only a malicious holder of the key could build: chunks sealed under the wrong final
 * flag, and padding that is not zero.
 */
internal object NyxBlobReference {

    const val CHUNK = 65_536
    private const val TAG_BITS = 128

    /** byte `i` of every generated content is `i mod 251` (the fixture's `plaintext_generator`). */
    fun content(size: Int): ByteArray = ByteArray(size) { (it % 251).toByte() }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

    /** HKDF-Extract with the header salt as the HMAC key and `K` as the message (RFC 5869 §2.2). */
    fun prk(key: ByteArray, salt: ByteArray): ByteArray = hmacSha256(salt, key)

    /** HKDF-Expand for one 32-byte block: `T(1) = HMAC(PRK, info ‖ 0x01)`. */
    private fun expand32(prk: ByteArray, info: String): ByteArray = hmacSha256(prk, info.toByteArray(Charsets.US_ASCII) + byteArrayOf(0x01))

    fun encryptionKey(key: ByteArray, salt: ByteArray): ByteArray = expand32(prk(key, salt), "nyx-blob-1/enc")

    fun commitment(key: ByteArray, salt: ByteArray): ByteArray = expand32(prk(key, salt), "nyx-blob-1/commit")

    fun header(key: ByteArray, salt: ByteArray): ByteArray = byteArrayOf(0x4E, 0x59, 0x58, 0x42, 0x01, 0x10, 0x00, 0x00) + salt + commitment(key, salt)

    fun chunkCount(paddedSize: Int): Int = if (paddedSize == 0) 1 else (paddedSize + CHUNK - 1) / CHUNK

    fun ciphertextSize(paddedSize: Int): Int = 72 + paddedSize + 16 * chunkCount(paddedSize)

    /**
     * The whole object for [content] padded with zeros to [paddedSize].
     *
     * [finalFlags] replaces the honest flags (1 on the last chunk only), one entry per chunk.
     * [plaintextPatch] sets one byte of the padded plaintext before sealing, as (offset, value).
     */
    fun encrypt(
        key: ByteArray,
        salt: ByteArray,
        content: ByteArray,
        paddedSize: Int,
        finalFlags: List<Int>? = null,
        plaintextPatch: Pair<Int, Int>? = null,
    ): ByteArray {
        require(content.size <= paddedSize)
        val padded = content.copyOf(paddedSize)
        plaintextPatch?.let { (offset, value) -> padded[offset] = value.toByte() }
        val header = header(key, salt)
        val encryptionKey = SecretKeySpec(encryptionKey(key, salt), "AES")
        val chunks = chunkCount(paddedSize)
        require(finalFlags == null || finalFlags.size == chunks)

        val out = ByteArrayOutputStream()
        out.write(header)
        for (index in 0 until chunks) {
            val start = index * CHUNK
            val end = minOf(start + CHUNK, paddedSize)
            val flag = finalFlags?.get(index) ?: if (index == chunks - 1) 1 else 0
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, GCMParameterSpec(TAG_BITS, nonce(index, flag)))
            cipher.updateAAD(header)
            out.write(cipher.doFinal(padded, start, end - start))
        }
        return out.toByteArray()
    }

    /** `00 00 00 ‖ f ‖ u64_be(i)`. */
    fun nonce(index: Int, flag: Int): ByteArray {
        val nonce = ByteArray(12)
        nonce[3] = flag.toByte()
        ByteBuffer.wrap(nonce, 4, 8).putLong(index.toLong())
        return nonce
    }

    /**
     * Every size class of the attachments protocol, listed and not computed from a length: 65 536, then 1.25, 1.5, 1.75
     * and 2 times `2^E` for each octave from 2^16 while under the cap, and the 100 MiB cap itself.
     */
    fun bucketClasses(): List<Long> {
        val classes = mutableListOf(BlobBuckets.FLOOR)
        for (exponent in 16..26) {
            for (quarter in 5L..8L) classes += (quarter shl exponent) / 4
        }
        classes.removeAll { it > NyxBlob.MAX_PADDED_SIZE }
        classes += NyxBlob.MAX_PADDED_SIZE
        return classes.distinct().sorted()
    }

    /** The smallest class that holds [length], found by looking down the list. */
    fun bucketed(length: Long): Long = bucketClasses().first { it >= length }

    /**
     * Padmé by counting bits one at a time: the rule the fixture's `padme` section and the padded
     * sizes of its positive cases were written with. Senders use the size classes now ([bucketed]);
     * a receiver takes any `padded_size` of at least the length, so these cases still hold.
     */
    fun padme(length: Long): Long {
        if (length < 2) return length
        var e = 0
        while ((1L shl (e + 1)) <= length) e++
        var s = 0
        while ((1 shl s) <= e) s++
        val mask = (1L shl (e - s)) - 1
        return (length + mask) and mask.inv()
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun unhex(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** A deterministic 32-byte value per label, so the fixture can be regenerated byte for byte. */
    fun labelled(label: String): ByteArray = sha256(label.toByteArray(Charsets.US_ASCII))
}
