package com.nyx.nyxchat.data.attachments.crypto

import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException.Reason
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `nyx-blob-1` (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`"): streaming encryption, streaming verified decryption and
 * random access to single chunks of a stored object. See [NyxBlob] for the layout.
 *
 * Everything runs on `javax.crypto` (`AES/GCM/NoPadding` with a 128-bit tag and the header as
 * AAD, HKDF over `HmacSHA256`), which minSdk 26 provides. Android's AES-GCM buffers a whole call's
 * ciphertext until `doFinal`, which is why each call covers one 64 KiB chunk and nothing larger.
 *
 * The organisation gateway implements the same format in Rust; both are held to `blob_fixture.json`.
 *
 * Keys, digests and blob contents never reach a log, and no exception message carries them.
 */
@Singleton
class BlobCipher @Inject constructor() {

    private val random = SecureRandom()

    /** A fresh 32-byte `K` for one blob. A key is never reused for a second blob. */
    fun newKey(): ByteArray = ByteArray(NyxBlob.KEY_SIZE).also(random::nextBytes)

    /**
     * Encrypts [content] into [output] as one object and returns what the descriptor needs.
     *
     * Exactly [size] bytes are read from [content], which must then be at its end: the size is
     * enforced while streaming, because the descriptor states it. [paddedSize] defaults to
     * the size class of `size` ([BlobBuckets.pad]); organisation images to sources use 2 097 152 instead. The salt is
     * fresh for every call, so even a reused [key] would give a fresh `K_enc`.
     *
     * @throws ContentSizeMismatchException if [content] holds fewer or more than [size] bytes;
     * [output] then holds a partial object, which the caller deletes.
     * @throws IllegalArgumentException if [key] is not 32 bytes or the sizes are outside
     * `0 ≤ size ≤ paddedSize ≤ 104 857 600`.
     */
    fun encrypt(
        content: InputStream,
        output: OutputStream,
        key: ByteArray,
        size: Long,
        paddedSize: Long = BlobBuckets.pad(size),
    ): EncryptedBlob = encryptWithSalt(content, output, key, size, paddedSize, ByteArray(NyxBlob.SALT_SIZE).also(random::nextBytes))

    /** [encrypt] with a chosen [salt], for the shared vectors. */
    internal fun encryptWithSalt(
        content: InputStream,
        output: OutputStream,
        key: ByteArray,
        size: Long,
        paddedSize: Long,
        salt: ByteArray,
    ): EncryptedBlob {
        require(key.size == NyxBlob.KEY_SIZE) { "Key is not ${NyxBlob.KEY_SIZE} bytes" }
        require(salt.size == NyxBlob.SALT_SIZE) { "Salt is not ${NyxBlob.SALT_SIZE} bytes" }
        require(size >= 0 && size <= paddedSize && paddedSize <= NyxBlob.MAX_PADDED_SIZE) {
            "Sizes are outside 0 <= size <= paddedSize <= ${NyxBlob.MAX_PADDED_SIZE}"
        }

        val keys = BlobKeys.derive(key, salt)
        val header = NyxBlob.header(salt, keys.commitment)
        val digest = MessageDigest.getInstance(DIGEST_ALGORITHM)
        output.write(header)
        digest.update(header)

        val chunks = NyxBlob.chunkCount(paddedSize)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val plaintext = ByteArray(NyxBlob.CHUNK_SIZE)
        var contentLeft = size
        try {
            if (contentLeft == 0L) requireEnd(content)
            for (index in 0 until chunks) {
                val chunkSize = NyxBlob.chunkPlaintextSize(paddedSize, index)
                val contentInChunk = minOf(contentLeft, chunkSize.toLong()).toInt()
                if (!readFully(content, plaintext, contentInChunk)) throw ContentSizeMismatchException()
                // The rest of the chunk is padding: zero bytes.
                plaintext.fill(0, contentInChunk, chunkSize)
                if (contentInChunk > 0) {
                    contentLeft -= contentInChunk
                    if (contentLeft == 0L) requireEnd(content)
                }

                val sealed = keys.seal(cipher, index, isFinal = index == chunks - 1, header, plaintext, chunkSize)
                output.write(sealed)
                digest.update(sealed)
            }
        } finally {
            plaintext.fill(0)
        }
        return EncryptedBlob(size, paddedSize, NyxBlob.ciphertextSize(paddedSize), digest.digest())
    }

    /**
     * Reads the object from [input], checks it against the descriptor's [key], [size],
     * [paddedSize] and [digest], and writes its content (the first [size] bytes of the padded
     * plaintext) to [output].
     *
     * The checks run in the order of the attachments protocol:
     * 1. the object is exactly `ct_size` bytes; reading stops one byte past it at most;
     * 2. the header fields, then the commitment;
     * 3. every chunk opens under its index and its expected final flag;
     * 4. the SHA-256 of the whole object equals [digest];
     * 5. every padding byte is zero.
     *
     * Steps 2 and 3 gate what reaches [output]: content is written chunk by chunk, only after its
     * chunk opened, which is what lets playback stream. Steps 4 and 5 can only be decided at the
     * end, so when this throws, whatever [output] already received must be discarded: the item is
     * `AVAILABLE` only once this returns.
     *
     * @throws BlobFormatException naming the check that failed.
     */
    fun decrypt(
        input: InputStream,
        output: OutputStream,
        key: ByteArray,
        size: Long,
        paddedSize: Long,
        digest: ByteArray,
    ) {
        checkParameters(key, size, paddedSize)
        if (digest.size != NyxBlob.DIGEST_SIZE) throw BlobFormatException(Reason.INVALID_PARAMETERS)

        val objectDigest = MessageDigest.getInstance(DIGEST_ALGORITHM)
        val header = ByteArray(NyxBlob.HEADER_SIZE)
        if (!readFully(input, header, header.size)) throw BlobFormatException(Reason.TRUNCATED)
        objectDigest.update(header)
        val keys = BlobKeys.openHeader(header, key)

        val chunks = NyxBlob.chunkCount(paddedSize)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val sealed = ByteArray(NyxBlob.CIPHERTEXT_CHUNK_SIZE)
        var contentLeft = size
        var paddingIsZero = true
        for (index in 0 until chunks) {
            val chunkSize = NyxBlob.chunkPlaintextSize(paddedSize, index)
            val sealedSize = chunkSize + NyxBlob.TAG_SIZE
            if (!readFully(input, sealed, sealedSize)) throw BlobFormatException(Reason.TRUNCATED)
            objectDigest.update(sealed, 0, sealedSize)

            val plaintext = keys.open(cipher, index, isFinal = index == chunks - 1, header, sealed, sealedSize)
            val contentInChunk = minOf(contentLeft, chunkSize.toLong()).toInt()
            output.write(plaintext, 0, contentInChunk)
            paddingIsZero = paddingIsZero && plaintext.isZero(contentInChunk, chunkSize)
            contentLeft -= contentInChunk
            plaintext.fill(0)
        }

        if (input.read() != -1) throw BlobFormatException(Reason.TRAILING_DATA)
        if (!MessageDigest.isEqual(objectDigest.digest(), digest)) throw BlobFormatException(Reason.DIGEST_MISMATCH)
        if (!paddingIsZero) throw BlobFormatException(Reason.NON_ZERO_PADDING)
    }

    /**
     * Opens a stored object for random access: chunk `i` sits at `72 + i · 65 552`, so a
     * plaintext offset maps to its chunk without an index. This is what Media3's
     * data source seeks through.
     *
     * The header and the commitment are checked here; every chunk is authenticated as it is
     * read. The digest and the padding are not: they are whole-object checks, made by
     * [decrypt] when the download completes. [source] may be a file still being downloaded.
     *
     * @throws BlobFormatException for invalid descriptor values or a header that fails.
     * @throws EOFException if [source] does not hold the header yet.
     */
    fun openChunkReader(source: BlobRandomAccess, key: ByteArray, size: Long, paddedSize: Long): BlobChunkReader {
        checkParameters(key, size, paddedSize)
        val header = ByteArray(NyxBlob.HEADER_SIZE)
        source.readFully(0, header)
        val keys = BlobKeys.openHeader(header, key)
        return BlobChunkReader(source, keys, header, size, paddedSize)
    }

    private fun requireEnd(content: InputStream) {
        if (content.read() != -1) throw ContentSizeMismatchException()
    }

    internal companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val DIGEST_ALGORITHM = "SHA-256"

        /** The descriptor values the format can hold: a 32-byte key and `0 ≤ size ≤ paddedSize ≤ 100 MiB`. */
        fun checkParameters(key: ByteArray, size: Long, paddedSize: Long) {
            if (key.size != NyxBlob.KEY_SIZE || size < 0 || size > paddedSize || paddedSize > NyxBlob.MAX_PADDED_SIZE) {
                throw BlobFormatException(Reason.INVALID_PARAMETERS)
            }
        }

        /** Fills `buffer[0, length)` from [input]; false if the stream ends first. */
        fun readFully(input: InputStream, buffer: ByteArray, length: Int): Boolean {
            var filled = 0
            while (filled < length) {
                val read = input.read(buffer, filled, length - filled)
                if (read < 0) return false
                filled += read
            }
            return true
        }

        fun ByteArray.isZero(from: Int, to: Int): Boolean {
            var bits = 0
            for (index in from until to) bits = bits or this[index].toInt()
            return bits == 0
        }
    }
}

/**
 * What [BlobCipher.encrypt] produced: the values the descriptor carries (`size`, `padded_size`,
 * `digest`) and the object length the upload grant is asked for (`ct_size`).
 */
class EncryptedBlob(
    val size: Long,
    val paddedSize: Long,
    val ciphertextSize: Long,
    /** SHA-256 of the whole object. Stays out of [toString] and every log. */
    val digest: ByteArray,
) {
    override fun toString(): String = "EncryptedBlob(size=$size, paddedSize=$paddedSize, ciphertextSize=$ciphertextSize)"
}

/**
 * Random access to the chunks of one object, from [BlobCipher.openChunkReader].
 *
 * Every [readChunk] authenticates its chunk under the chunk's index and final flag. Safe to use
 * from several threads: each read uses its own `Cipher`.
 */
class BlobChunkReader internal constructor(
    private val source: BlobRandomAccess,
    private val keys: BlobKeys,
    private val header: ByteArray,
    /** The descriptor's `size`: content beyond it is padding and is never returned. */
    val size: Long,
    val paddedSize: Long,
) {

    val chunkCount: Int = NyxBlob.chunkCount(paddedSize)

    /** The chunk holding content byte [plaintextOffset]: `⌊offset / 65 536⌋`. */
    fun chunkIndexOf(plaintextOffset: Long): Int {
        require(plaintextOffset in 0 until size) { "Offset is outside the content" }
        return (plaintextOffset / NyxBlob.CHUNK_SIZE).toInt()
    }

    /**
     * The content bytes of chunk [index]: the chunk's plaintext cut at [size], so a chunk that
     * holds only padding gives an empty array.
     *
     * @throws IndexOutOfBoundsException if the object has no chunk [index].
     * @throws EOFException if the source does not hold that chunk yet.
     * @throws BlobFormatException with [BlobFormatException.Reason.CHUNK_AUTHENTICATION] if the
     * chunk does not open.
     */
    fun readChunk(index: Int): ByteArray {
        if (index !in 0 until chunkCount) throw IndexOutOfBoundsException("Chunk $index is outside the object")
        val chunkSize = NyxBlob.chunkPlaintextSize(paddedSize, index)
        val sealed = ByteArray(chunkSize + NyxBlob.TAG_SIZE)
        source.readFully(NyxBlob.chunkOffset(index), sealed)

        val plaintext = keys.open(Cipher.getInstance(BlobCipher.TRANSFORMATION), index, isFinal = index == chunkCount - 1, header, sealed, sealed.size)
        val contentInChunk = (size - index.toLong() * NyxBlob.CHUNK_SIZE).coerceIn(0, chunkSize.toLong()).toInt()
        return plaintext.copyOf(contentInChunk).also { plaintext.fill(0) }
    }
}

/**
 * Positional reads from a stored object: a file, or bytes in memory.
 */
fun interface BlobRandomAccess {

    /**
     * Fills [destination] completely with the bytes starting at [position].
     *
     * @throws EOFException if fewer bytes than that exist there (yet).
     */
    fun readFully(position: Long, destination: ByteArray)

    companion object {

        fun of(bytes: ByteArray): BlobRandomAccess = BlobRandomAccess { position, destination ->
            if (position < 0 || position > bytes.size - destination.size.toLong()) throw EOFException("Range is beyond the object")
            bytes.copyInto(destination, 0, position.toInt(), position.toInt() + destination.size)
        }

        /** Reads through [channel] with positional reads, leaving its position untouched. */
        fun of(channel: FileChannel): BlobRandomAccess = BlobRandomAccess { position, destination ->
            val buffer = ByteBuffer.wrap(destination)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, position + buffer.position()) < 0) throw EOFException("Range is beyond the object")
            }
        }
    }
}

/**
 * The per-object keys derived from `K` and the header salt:
 *
 * ```
 * PRK        = HKDF-Extract(salt = header.salt, IKM = K)
 * K_enc      = HKDF-Expand(PRK, info = "nyx-blob-1/enc",    L = 32)
 * commitment = HKDF-Expand(PRK, info = "nyx-blob-1/commit", L = 32)
 * ```
 *
 * The salt makes `K_enc` unique per encryption even if a sender reused `K`; the commitment, checked
 * against header bytes 40–71 before any chunk is opened, means one (object, `K`) pair opens to at
 * most one plaintext, which AES-GCM alone does not promise.
 */
internal class BlobKeys private constructor(
    private val encryptionKey: SecretKeySpec,
    val commitment: ByteArray,
) {

    fun seal(cipher: Cipher, index: Int, isFinal: Boolean, header: ByteArray, plaintext: ByteArray, length: Int): ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, GCMParameterSpec(NyxBlob.TAG_BITS, NyxBlob.nonce(index, isFinal)))
        cipher.updateAAD(header)
        return cipher.doFinal(plaintext, 0, length)
    }

    /**
     * Opens chunk [index] from `sealed[0, length)`.
     *
     * @throws BlobFormatException if the tag does not check out under this index and flag.
     */
    fun open(cipher: Cipher, index: Int, isFinal: Boolean, header: ByteArray, sealed: ByteArray, length: Int): ByteArray {
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey, GCMParameterSpec(NyxBlob.TAG_BITS, NyxBlob.nonce(index, isFinal)))
        cipher.updateAAD(header)
        return try {
            cipher.doFinal(sealed, 0, length)
        } catch (e: BadPaddingException) {
            // AEADBadTagException is a BadPaddingException; older providers throw the parent.
            throw BlobFormatException(BlobFormatException.Reason.CHUNK_AUTHENTICATION, index)
        }
    }

    companion object {
        /** the attachments protocol step 2: the fixed fields of [header], then its commitment under [key], before any chunk is opened. */
        fun openHeader(header: ByteArray, key: ByteArray): BlobKeys {
            NyxBlob.checkHeaderFields(header)
            val salt = header.copyOfRange(NyxBlob.SALT_OFFSET, NyxBlob.SALT_OFFSET + NyxBlob.SALT_SIZE)
            val keys = derive(key, salt)
            val stated = header.copyOfRange(NyxBlob.COMMITMENT_OFFSET, NyxBlob.COMMITMENT_OFFSET + NyxBlob.COMMITMENT_SIZE)
            if (!MessageDigest.isEqual(keys.commitment, stated)) throw BlobFormatException(BlobFormatException.Reason.COMMITMENT_MISMATCH)
            return keys
        }

        fun derive(key: ByteArray, salt: ByteArray): BlobKeys {
            val prk = Hkdf.extract(salt = salt, ikm = key)
            try {
                val encryptionKey = Hkdf.expand(prk, NyxBlob.INFO_ENCRYPTION, NyxBlob.KEY_SIZE)
                val commitment = Hkdf.expand(prk, NyxBlob.INFO_COMMITMENT, NyxBlob.COMMITMENT_SIZE)
                // SecretKeySpec keeps its own copy, so the derived bytes can be cleared here.
                return BlobKeys(SecretKeySpec(encryptionKey, "AES"), commitment).also { encryptionKey.fill(0) }
            } finally {
                prk.fill(0)
            }
        }
    }
}
