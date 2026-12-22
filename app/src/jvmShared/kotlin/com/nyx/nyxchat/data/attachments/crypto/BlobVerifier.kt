package com.nyx.nyxchat.data.attachments.crypto

import com.nyx.nyxchat.data.attachments.crypto.BlobCipher.Companion.isZero
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException.Reason
import java.security.MessageDigest
import javax.crypto.Cipher

/**
 * The receiver checks of `docs/protocols/attachments.md`, "Blob format `nyx-blob-1`" for one `nyx-blob-1` object, made as its bytes
 * land, in pieces of any size: a download, and a download resumed by first feeding the verifier
 * what an earlier attempt stored.
 *
 * The checks run in the order [BlobCipher.decrypt] runs them, with the same [BlobFormatException]
 * for each:
 * 1. the object is exactly `ct_size` bytes: [update] refuses the piece that would pass it before it
 *    takes a byte of it, and [finish] refuses an object that ended short;
 * 2. the header fields, then the commitment, as soon as the header has landed;
 * 3. every chunk opens under its index and its expected final flag, as soon as its last byte has
 *    landed, which rejects truncation, extension and reordering before the rest arrives;
 * 4. at [finish], the SHA-256 of the whole object equals the descriptor's digest;
 * 5. at [finish], every padding byte is zero.
 *
 * The plaintext of each chunk is checked and cleared at once; nothing of it leaves. Once a check
 * failed, every later call fails too. Not safe for use from several threads at once.
 *
 * @param key the descriptor's `key`
 * @param size the descriptor's `size`
 * @param paddedSize the descriptor's `padded_size`
 * @param digest the descriptor's `digest`
 * @throws BlobFormatException with [Reason.INVALID_PARAMETERS] for values the format cannot hold
 */
class BlobVerifier(
    private val key: ByteArray,
    private val size: Long,
    private val paddedSize: Long,
    private val digest: ByteArray,
) {
    init {
        BlobCipher.checkParameters(key, size, paddedSize)
        if (digest.size != NyxBlob.DIGEST_SIZE) throw BlobFormatException(Reason.INVALID_PARAMETERS)
    }

    /** `ct_size`: the exact length of the object. */
    val ciphertextSize: Long = NyxBlob.ciphertextSize(paddedSize)

    /** How many bytes of the object were taken. */
    var received: Long = 0
        private set

    private val chunkCount = NyxBlob.chunkCount(paddedSize)
    private val objectDigest = MessageDigest.getInstance(BlobCipher.DIGEST_ALGORITHM)
    private val cipher = Cipher.getInstance(BlobCipher.TRANSFORMATION)

    private val header = ByteArray(NyxBlob.HEADER_SIZE)
    private var headerFilled = 0
    private var keys: BlobKeys? = null

    /** The chunk being filled: its index, and how many of its sealed bytes have landed. */
    private val sealed = ByteArray(NyxBlob.CIPHERTEXT_CHUNK_SIZE)
    private var chunkIndex = 0
    private var chunkFilled = 0

    private var contentLeft = size
    private var paddingIsZero = true
    private var failure: BlobFormatException? = null

    /**
     * Takes `bytes[offset, offset + length)`, the next bytes of the object.
     *
     * @throws BlobFormatException when the bytes would pass `ct_size` (none of them is taken then),
     * or the header or a chunk they complete fails its check.
     */
    fun update(bytes: ByteArray, offset: Int, length: Int) {
        failure?.let { throw it }
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "Range is outside the array" }
        if (length > ciphertextSize - received) fail(BlobFormatException(Reason.TRAILING_DATA))
        try {
            objectDigest.update(bytes, offset, length)
            received += length
            var position = offset
            var left = length
            while (left > 0) {
                val taken = if (keys == null) takeHeader(bytes, position, left) else takeChunk(bytes, position, left)
                position += taken
                left -= taken
            }
        } catch (e: BlobFormatException) {
            fail(e)
        }
    }

    /**
     * The checks that can only be made once the whole object has landed.
     *
     * @throws BlobFormatException when the object ended short, its digest differs, or a padding
     * byte is not zero.
     */
    fun finish() {
        failure?.let { throw it }
        if (received < ciphertextSize) fail(BlobFormatException(Reason.TRUNCATED))
        if (!MessageDigest.isEqual(objectDigest.digest(), digest)) fail(BlobFormatException(Reason.DIGEST_MISMATCH))
        if (!paddingIsZero) fail(BlobFormatException(Reason.NON_ZERO_PADDING))
    }

    private fun takeHeader(bytes: ByteArray, position: Int, left: Int): Int {
        val taken = minOf(left, header.size - headerFilled)
        bytes.copyInto(header, headerFilled, position, position + taken)
        headerFilled += taken
        if (headerFilled == header.size) keys = BlobKeys.openHeader(header, key)
        return taken
    }

    private fun takeChunk(bytes: ByteArray, position: Int, left: Int): Int {
        val chunkSize = NyxBlob.chunkPlaintextSize(paddedSize, chunkIndex)
        val sealedSize = chunkSize + NyxBlob.TAG_SIZE
        val taken = minOf(left, sealedSize - chunkFilled)
        bytes.copyInto(sealed, chunkFilled, position, position + taken)
        chunkFilled += taken
        if (chunkFilled == sealedSize) {
            val plaintext = keys!!.open(cipher, chunkIndex, isFinal = chunkIndex == chunkCount - 1, header, sealed, sealedSize)
            val contentInChunk = minOf(contentLeft, chunkSize.toLong()).toInt()
            paddingIsZero = paddingIsZero && plaintext.isZero(contentInChunk, chunkSize)
            contentLeft -= contentInChunk
            plaintext.fill(0)
            chunkIndex++
            chunkFilled = 0
        }
        return taken
    }

    private fun fail(e: BlobFormatException): Nothing {
        failure = e
        throw e
    }

    override fun toString(): String = "BlobVerifier(received=$received, ciphertextSize=$ciphertextSize)"
}
