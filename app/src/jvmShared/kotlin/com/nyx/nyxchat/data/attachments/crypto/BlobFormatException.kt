package com.nyx.nyxchat.data.attachments.crypto

import java.io.IOException

/**
 * An object that is not a valid `nyx-blob-1` object for the descriptor it arrived under
 * (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`"). The item becomes `CORRUPT` and its file is deleted.
 *
 * [reason] names the check that failed, with the stable [Reason.code] the shared vectors use
 * (`blob_fixture.json`, `errors`). The message carries the code only: nothing from the object, the
 * key or the descriptor.
 */
class BlobFormatException(
    val reason: Reason,
    /** The chunk that failed, for [Reason.CHUNK_AUTHENTICATION]. */
    val chunkIndex: Int? = null,
) : Exception(if (chunkIndex == null) reason.code else "${reason.code} at chunk $chunkIndex") {

    /** The checks of the attachments protocol, in the order a reader applies them. */
    enum class Reason(val code: String) {
        /**
         * Descriptor values the format cannot hold: `size > padded_size`, `padded_size` above
         * 100 MiB, or a key or digest that is not 32 bytes. Checked before any byte is read.
         */
        INVALID_PARAMETERS("invalid_parameters"),

        /** Step 1: the object is shorter than `ct_size`. */
        TRUNCATED("truncated"),

        /** Step 1: the object is longer than `ct_size`. */
        TRAILING_DATA("trailing_data"),

        /** Step 2: bytes 0–3 are not `NYXB`. */
        BAD_MAGIC("bad_magic"),

        /** Step 2: byte 4 is not `0x01`. */
        UNSUPPORTED_VERSION("unsupported_version"),

        /** Step 2: byte 5 is not `0x10`. */
        UNSUPPORTED_CHUNK_SIZE("unsupported_chunk_size"),

        /** Step 2: bytes 6–7 are not zero. */
        RESERVED_NOT_ZERO("reserved_not_zero"),

        /** Step 2: the commitment recomputed from the key and the header salt differs. */
        COMMITMENT_MISMATCH("commitment_mismatch"),

        /**
         * Step 3: a chunk does not open under its index and its expected final flag. This is
         * what a flipped bit, a reordered or duplicated chunk, and a misplaced final flag look like.
         */
        CHUNK_AUTHENTICATION("chunk_authentication"),

        /** Step 4: the SHA-256 of the whole object differs from the descriptor's digest. */
        DIGEST_MISMATCH("digest_mismatch"),

        /** Step 5: a byte between `size` and `padded_size` is not zero. */
        NON_ZERO_PADDING("non_zero_padding"),
    }
}

/**
 * The content handed to the encryptor was shorter or longer than the size it was declared as.
 * The size is part of the descriptor, so the object written so far is unusable.
 */
class ContentSizeMismatchException : IOException("Content length differs from the declared size")
