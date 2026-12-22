package com.nyx.nyxchat.data.attachments.crypto

import java.security.MessageDigest

/**
 * The layout of a `nyx-blob-1` object (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`"): the constants and the length
 * arithmetic every reader and writer of the format shares.
 *
 * ```
 * object = header (72 bytes) ‖ c_0 ‖ c_1 ‖ … ‖ c_(n−1)
 * header = "NYXB" ‖ 0x01 ‖ 0x10 ‖ 00 00 ‖ salt (32) ‖ commitment (32)
 * c_i    = AES-256-GCM(K_enc, 00 00 00 ‖ f_i ‖ u64_be(i), aad = header, chunk_i) = ct ‖ tag (16)
 * ```
 *
 * The padded plaintext is cut into 64 KiB chunks, `n = max(1, ⌈padded_size / 65 536⌉)`, so an
 * empty plaintext is one empty final chunk and an exact multiple of 64 KiB has no extra chunk.
 * `f_i` is `01` for the last chunk only, which is what makes truncation, extension and
 * reordering fail authentication. The same constants are pinned by `blob_fixture.json`, which
 * The organisation gateway's Rust implementation checks against too.
 */
object NyxBlob {

    /** The descriptor's `alg` for this format; header byte 4 ([VERSION]) agrees with it. */
    const val ALG = "nyx-blob-1"

    const val VERSION: Byte = 0x01

    /** Header byte 5: the chunk size as a power of two. Readers refuse any other value. */
    const val CHUNK_SIZE_EXPONENT: Byte = 0x10

    const val CHUNK_SIZE = 65_536

    const val TAG_SIZE = 16

    /** A full chunk on the wire: 64 KiB of ciphertext and its tag. */
    const val CIPHERTEXT_CHUNK_SIZE = CHUNK_SIZE + TAG_SIZE

    const val HEADER_SIZE = 72

    /** The descriptor's `key`, `K`. */
    const val KEY_SIZE = 32

    const val SALT_SIZE = 32

    const val COMMITMENT_SIZE = 32

    /** The descriptor's `digest`: SHA-256 of the whole object. */
    const val DIGEST_SIZE = 32

    /** The largest `padded_size` a descriptor may carry, 100 MiB. */
    const val MAX_PADDED_SIZE = 104_857_600L

    internal const val NONCE_SIZE = 12
    internal const val TAG_BITS = TAG_SIZE * 8

    internal const val SALT_OFFSET = 8
    internal const val COMMITMENT_OFFSET = SALT_OFFSET + SALT_SIZE

    internal const val FLAG_OFFSET = 3
    internal const val INDEX_OFFSET = 4

    /** ASCII `NYXB`. */
    internal val MAGIC = byteArrayOf(0x4E, 0x59, 0x58, 0x42)

    /** HKDF info strings: ASCII, no terminator. */
    internal val INFO_ENCRYPTION = "nyx-blob-1/enc".toByteArray(Charsets.US_ASCII)
    internal val INFO_COMMITMENT = "nyx-blob-1/commit".toByteArray(Charsets.US_ASCII)

    /**
     * `n = max(1, ⌈paddedSize / 65 536⌉)`, the number of chunks of an object whose padded
     * plaintext is [paddedSize] bytes. At 100 MiB that is 1 600.
     */
    fun chunkCount(paddedSize: Long): Int {
        requirePaddedSize(paddedSize)
        return maxOf(1L, (paddedSize + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()
    }

    /**
     * `ct_size = 72 + paddedSize + 16 · n`: the exact length of the object, which is what the
     * mediator is asked to grant and what a download must arrive at.
     */
    fun ciphertextSize(paddedSize: Long): Long = HEADER_SIZE + paddedSize + TAG_SIZE.toLong() * chunkCount(paddedSize)

    /** Where ciphertext chunk [index] starts: `72 + index · 65 552`. No index is needed to seek. */
    fun chunkOffset(index: Int): Long {
        require(index >= 0) { "Chunk index is negative" }
        return HEADER_SIZE + index.toLong() * CIPHERTEXT_CHUNK_SIZE
    }

    /** The length of the plaintext of chunk [index] of a [paddedSize]-byte padded plaintext. */
    internal fun chunkPlaintextSize(paddedSize: Long, index: Int): Int = minOf(CHUNK_SIZE.toLong(), paddedSize - index.toLong() * CHUNK_SIZE).toInt()

    /** `00 00 00 ‖ f ‖ u64_be(index)`, with `f = 01` only for the last chunk. */
    internal fun nonce(index: Int, isFinal: Boolean): ByteArray {
        val nonce = ByteArray(NONCE_SIZE)
        nonce[FLAG_OFFSET] = if (isFinal) 1 else 0
        var value = index.toLong()
        for (position in NONCE_SIZE - 1 downTo INDEX_OFFSET) {
            nonce[position] = value.toByte()
            value = value ushr Byte.SIZE_BITS
        }
        return nonce
    }

    /** The 72-byte header for [salt] and [commitment]. */
    internal fun header(salt: ByteArray, commitment: ByteArray): ByteArray {
        val header = ByteArray(HEADER_SIZE)
        MAGIC.copyInto(header, 0)
        header[MAGIC.size] = VERSION
        header[MAGIC.size + 1] = CHUNK_SIZE_EXPONENT
        // bytes 6 and 7 stay zero (reserved)
        salt.copyInto(header, SALT_OFFSET)
        commitment.copyInto(header, COMMITMENT_OFFSET)
        return header
    }

    /**
     * Checks the fixed fields of [header], in order:
     * magic, version, chunk-size exponent, reserved bytes.
     *
     * @throws BlobFormatException naming the first field that is wrong.
     */
    internal fun checkHeaderFields(header: ByteArray) {
        if (!MessageDigest.isEqual(header.copyOfRange(0, MAGIC.size), MAGIC)) throw BlobFormatException(BlobFormatException.Reason.BAD_MAGIC)
        if (header[MAGIC.size] != VERSION) throw BlobFormatException(BlobFormatException.Reason.UNSUPPORTED_VERSION)
        if (header[MAGIC.size + 1] != CHUNK_SIZE_EXPONENT) throw BlobFormatException(BlobFormatException.Reason.UNSUPPORTED_CHUNK_SIZE)
        if (header[MAGIC.size + 2] != 0.toByte() || header[MAGIC.size + 3] != 0.toByte()) {
            throw BlobFormatException(BlobFormatException.Reason.RESERVED_NOT_ZERO)
        }
    }

    private fun requirePaddedSize(paddedSize: Long) {
        require(paddedSize in 0..MAX_PADDED_SIZE) { "Padded size is outside 0..$MAX_PADDED_SIZE" }
    }
}
