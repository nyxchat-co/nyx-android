package com.nyx.nyxchat.data.attachments.crypto

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * Writes `blob_fixture.json`, the `nyx-blob-1` vectors of `docs/protocols/attachments.md`, "Blob format `nyx-blob-1`".
 *
 * It runs only when the environment variable [OUTPUT_VARIABLE] names the file to write, so CI
 * (which never sets it) skips it and only ever checks the committed file. Regenerate from the
 * repository root with:
 *
 * ```
 * NYX_BLOB_FIXTURE_OUT="$PWD/app/src/test/resources/blob_fixture.json" \
 *   ./gradlew :app:testDebugUnitTest --tests '*BlobFixtureGenerator*' --rerun
 * ```
 *
 * (`--rerun` because the variable is not a task input, so a cached test result would otherwise
 * stand in for the run.) The output is deterministic: every key and salt is the SHA-256 of a
 * fixed label, and the content is `i mod 251`. A regenerated file is byte-identical unless this
 * generator changed. The file is the cross-implementation contract, so any change to it has to be
 * committed to the organisation gateway (`tests/fixtures/blob_fixture.json`) in the same step, and its new
 * SHA-256 written into [BlobFixtureTest] and `docs/protocols/attachments.md`.
 *
 * Every value is computed by [NyxBlobReference], never by the production [BlobCipher].
 */
class BlobFixtureGenerator {

    @Test
    fun `writes the fixture when NYX_BLOB_FIXTURE_OUT names the output file`() {
        val output = System.getenv(OUTPUT_VARIABLE)
        assumeTrue("$OUTPUT_VARIABLE is not set; the committed fixture stays as it is", !output.isNullOrBlank())

        File(output!!).writeBytes(generate().toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val OUTPUT_VARIABLE = "NYX_BLOB_FIXTURE_OUT"

        private val PADME_LENGTHS = listOf(
            0L, 1L, 2L, 3L, 4L, 5L, 7L, 8L, 9L, 15L, 16L, 17L, 100L, 1_000L, 1_023L, 1_024L, 1_025L,
            4_095L, 4_096L, 4_097L, 65_535L, 65_536L, 65_537L, 100_000L, 200_000L, 482_113L,
            1_048_575L, 1_048_576L, 1_048_577L, 2_097_152L, 10_000_000L, 104_857_599L, 104_857_600L,
        )

        /** (name, size, padded_size) of every positive case. */
        private val POSITIVE_CASES = listOf(
            Triple("size_0", 0, 0),
            Triple("size_1", 1, 1),
            Triple("size_1000", 1_000, 1_024),
            Triple("size_65535", 65_535, 65_536),
            Triple("size_65536", 65_536, 65_536),
            Triple("size_65537", 65_537, 67_584),
            Triple("size_200000", 200_000, 200_704),
            Triple("organisation_image", 1_500_000, 2_097_152),
        )

        /** Objects up to this length are written out whole as `object_hex`. */
        private const val WHOLE_OBJECT_LIMIT = 2_048

        /** Content up to this length is written out as `plaintext_hex` as well. */
        private const val PLAINTEXT_HEX_LIMIT = 1_000

        private const val FULL_CHUNK = 65_552

        fun generate(): String {
            val positives = POSITIVE_CASES.map { (name, size, paddedSize) -> positive(name, size, paddedSize) }
            val byName = positives.associateBy { it.first.name }

            val root = JsonObject().apply {
                addProperty("format", "nyx-blob-1")
                addProperty("spec", "nyx-android attachments.md §4.5")
                addProperty("generator", "nyx-android app/src/test/java/com/nyx/nyxchat/data/attachments/crypto/BlobFixtureGenerator.kt")
                addProperty("plaintext_generator", "byte i of the content is i mod 251")
                add("notes", notes())
                add("errors", errors())
                add("mutations", mutations())
                add(
                    "padme",
                    JsonArray().apply {
                        PADME_LENGTHS.forEach { length ->
                            add(
                                JsonObject().apply {
                                    addProperty("length", length)
                                    addProperty("padded_size", NyxBlobReference.padme(length))
                                },
                            )
                        }
                    },
                )
                add("positive", JsonArray().apply { positives.forEach { add(it.second) } })
                add("negative", JsonArray().apply { negatives(byName).forEach { add(it) } })
            }
            return GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
        }

        private fun positive(name: String, size: Int, paddedSize: Int): Pair<BlobFixture.Positive, JsonObject> {
            check(NyxBlobReference.padme(size.toLong()) == paddedSize.toLong() || name == "organisation_image")
            val key = NyxBlobReference.labelled("nyx-blob-1 fixture key $name")
            val salt = NyxBlobReference.labelled("nyx-blob-1 fixture salt $name")
            val content = NyxBlobReference.content(size)
            val objectBytes = NyxBlobReference.encrypt(key, salt, content, paddedSize)
            check(objectBytes.size == NyxBlobReference.ciphertextSize(paddedSize))
            val digest = NyxBlobReference.sha256(objectBytes)
            val header = objectBytes.copyOf(72)

            val case = BlobFixture.Positive(
                name = name,
                key = key,
                salt = salt,
                size = size,
                paddedSize = paddedSize,
                chunkCount = NyxBlobReference.chunkCount(paddedSize),
                ciphertextSize = objectBytes.size,
                plaintext = content.takeIf { size <= PLAINTEXT_HEX_LIMIT },
                encryptionKey = NyxBlobReference.encryptionKey(key, salt),
                commitment = NyxBlobReference.commitment(key, salt),
                header = header,
                digest = digest,
                digestB64Url = b64Url(digest),
                keyB64Url = b64Url(key),
                objectBytes = objectBytes.takeIf { it.size <= WHOLE_OBJECT_LIMIT },
            )
            val json = JsonObject().apply {
                addProperty("name", name)
                addProperty("key_hex", hex(key))
                addProperty("key_b64url", case.keyB64Url)
                addProperty("salt_hex", hex(salt))
                addProperty("size", size)
                addProperty("padded_size", paddedSize)
                addProperty("chunk_count", case.chunkCount)
                addProperty("ct_size", case.ciphertextSize)
                case.plaintext?.let { addProperty("plaintext_hex", hex(it)) }
                addProperty("prk_hex", hex(NyxBlobReference.prk(key, salt)))
                addProperty("k_enc_hex", hex(case.encryptionKey))
                addProperty("commitment_hex", hex(case.commitment))
                addProperty("header_hex", hex(header))
                addProperty("digest_hex", hex(digest))
                addProperty("digest_b64url", case.digestB64Url)
                case.objectBytes?.let { addProperty("object_hex", hex(it)) }
            }
            return case to json
        }

        /**
         * The negative cases. Most of them hand the receiver a descriptor that matches the
         * mutated object (its digest, and where needed its sizes), so exactly one check of
         * §4.5.6 can fail and the case names that check.
         */
        private fun negatives(positives: Map<String, Pair<BlobFixture.Positive, JsonObject>>): List<JsonObject> {
            fun base(name: String) = positives.getValue(name).first

            val size1 = base("size_1")
            val size1000 = base("size_1000")
            val size65537 = base("size_65537")
            val size200000 = base("size_200000")
            val size0 = base("size_0")

            return listOf(
                negative("last_chunk_truncated", size65537, listOf(truncate(size65537.ciphertextSize - 1)), "truncated", matchDigest = false),
                negative(
                    "last_chunk_truncated_descriptor_matches",
                    size65537,
                    listOf(truncate(size65537.ciphertextSize - 1)),
                    "chunk_authentication",
                    expectedChunk = 1,
                    paddedSize = size65537.paddedSize - 1L,
                ),
                negative(
                    "final_chunk_dropped",
                    size200000,
                    listOf(truncate(72 + 3 * FULL_CHUNK)),
                    "chunk_authentication",
                    expectedChunk = 2,
                    size = 196_608L,
                    paddedSize = 196_608L,
                ),
                negative("chunks_swapped", size200000, listOf(op("swap_chunks", "first" to 0, "second" to 1)), "chunk_authentication", expectedChunk = 0),
                negative("chunk_duplicated", size200000, listOf(op("copy_chunk", "from" to 0, "to" to 1)), "chunk_authentication", expectedChunk = 1),
                negative("tag_bit_flipped", size65537, listOf(flipBit(72 + FULL_CHUNK - 1, 7)), "chunk_authentication", expectedChunk = 0),
                negative("ciphertext_bit_flipped", size1000, listOf(flipBit(72 + 500, 0)), "chunk_authentication", expectedChunk = 0),
                negative("final_flag_on_non_final_chunk", size65537, listOf(reseal(finalFlags = listOf(1, 1))), "chunk_authentication", expectedChunk = 0),
                negative("final_flag_missing", size65537, listOf(reseal(finalFlags = listOf(0, 0))), "chunk_authentication", expectedChunk = 1),
                negative("non_zero_padding", size1000, listOf(reseal(patchOffset = 1_023, patchValue = 1)), "non_zero_padding"),
                negative("commitment_mismatch", size1, listOf(flipBit(40, 0)), "commitment_mismatch"),
                negative("salt_altered", size1, listOf(flipBit(8, 0)), "commitment_mismatch"),
                negative(
                    "wrong_key",
                    size1,
                    emptyList(),
                    "commitment_mismatch",
                    key = NyxBlobReference.labelled("nyx-blob-1 fixture key wrong_key"),
                ),
                negative("size_above_padded_size", size1000, emptyList(), "invalid_parameters", size = 1_025L),
                negative("padded_size_above_maximum", size1, emptyList(), "invalid_parameters", paddedSize = 104_857_601L),
                negative("version_02", size1, listOf(setByte(4, 0x02)), "unsupported_version"),
                negative("chunk_size_exponent_11", size1, listOf(setByte(5, 0x11)), "unsupported_chunk_size"),
                negative("bad_magic", size1, listOf(setByte(0, 0x4F)), "bad_magic"),
                negative("reserved_not_zero", size1, listOf(setByte(7, 0x01)), "reserved_not_zero"),
                negative("trailing_byte", size1000, listOf(op("append", "hex" to "00")), "trailing_data", matchDigest = false),
                negative("digest_mismatch", size1000, emptyList(), "digest_mismatch", digest = size1000.digest.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }),
                negative("empty_object", size0, listOf(truncate(0)), "truncated", matchDigest = false),
                negative("header_only", size0, listOf(truncate(72)), "truncated", matchDigest = false),
            )
        }

        private fun negative(
            name: String,
            base: BlobFixture.Positive,
            ops: List<JsonObject>,
            expectedError: String,
            expectedChunk: Int? = null,
            key: ByteArray = base.key,
            size: Long = base.size.toLong(),
            paddedSize: Long = base.paddedSize.toLong(),
            matchDigest: Boolean = true,
            digest: ByteArray? = null,
        ): JsonObject {
            val baseObject = NyxBlobReference.encrypt(base.key, base.salt, base.content(), base.paddedSize)
            var mutated = baseObject
            ops.forEach { mutated = BlobFixture.apply(it, mutated, base) }
            val objectSha256 = NyxBlobReference.sha256(mutated)
            val descriptorDigest = digest ?: if (matchDigest) objectSha256 else base.digest

            return JsonObject().apply {
                addProperty("name", name)
                addProperty("base", base.name)
                addProperty("key_hex", hex(key))
                addProperty("size", size)
                addProperty("padded_size", paddedSize)
                addProperty("digest_hex", hex(descriptorDigest))
                add("ops", JsonArray().apply { ops.forEach { add(it) } })
                addProperty("object_sha256_hex", hex(objectSha256))
                addProperty("expected_error", expectedError)
                expectedChunk?.let { addProperty("expected_chunk", it) }
            }
        }

        private fun notes(): JsonArray = JsonArray().apply {
            add("Each positive case lists K (key_hex, key_b64url as in the descriptor), the header salt, the content (plaintext_hex up to 1 000 bytes, otherwise plaintext_generator), padded_size, the derived PRK, K_enc and commitment, the 72-byte header, the digest and, for objects up to 2 048 bytes, the whole object.")
            add("Encrypting the content with the case's key and salt must give exactly that object: the same header and the same digest, which is the SHA-256 of the whole object.")
            add("Each negative case starts from the object of its base positive case and applies ops in order (see mutations). object_sha256_hex is the SHA-256 of the resulting object, to confirm the ops were reproduced. Decrypting it with key_hex against the descriptor values size, padded_size and digest_hex must fail with expected_error (see errors), and expected_chunk names the chunk index where a chunk fails.")
        }

        private fun errors(): JsonObject = JsonObject().apply {
            addProperty("invalid_parameters", "Descriptor values the format cannot hold: size > padded_size, padded_size > 104857600, a key or digest that is not 32 bytes. Checked before any byte is read.")
            addProperty("truncated", "§4.5.6 step 1: the object is shorter than ct_size = 72 + padded_size + 16 * max(1, ceil(padded_size / 65536)).")
            addProperty("trailing_data", "§4.5.6 step 1: the object is longer than ct_size.")
            addProperty("bad_magic", "§4.5.6 step 2: bytes 0-3 are not NYXB.")
            addProperty("unsupported_version", "§4.5.6 step 2: byte 4 is not 0x01.")
            addProperty("unsupported_chunk_size", "§4.5.6 step 2: byte 5 is not 0x10.")
            addProperty("reserved_not_zero", "§4.5.6 step 2: bytes 6-7 are not zero.")
            addProperty("commitment_mismatch", "§4.5.6 step 2: header bytes 40-71 differ from HKDF-Expand(PRK, \"nyx-blob-1/commit\", 32).")
            addProperty("chunk_authentication", "§4.5.6 step 3: chunk expected_chunk does not open under its index and its expected final flag (01 for the last chunk only).")
            addProperty("digest_mismatch", "§4.5.6 step 4: SHA-256 of the whole object differs from the descriptor's digest.")
            addProperty("non_zero_padding", "§4.5.6 step 5: a byte between size and padded_size is not zero.")
        }

        private fun mutations(): JsonObject = JsonObject().apply {
            addProperty("truncate", "Keep the first `length` bytes.")
            addProperty("append", "Append the bytes of `hex`.")
            addProperty("flip_bit", "XOR byte `offset` with 1 << `bit`.")
            addProperty("set_byte", "Set byte `offset` to `value`.")
            addProperty("swap_chunks", "Swap ciphertext chunks `first` and `second`; both are full 65 552-byte chunks starting at 72 + index * 65 552.")
            addProperty("copy_chunk", "Overwrite full ciphertext chunk `to` with a copy of full chunk `from`.")
            addProperty("reseal", "Rebuild the object from the base case's key, salt, content and padded_size, as a sender holding the key could: `final_flags` (when present) gives the final-flag byte of every chunk's nonce in order, and `plaintext_patch` (when present) sets byte `offset` of the padded plaintext to `value` before sealing.")
        }

        private fun op(name: String, vararg members: Pair<String, Any>): JsonObject = JsonObject().apply {
            addProperty("op", name)
            members.forEach { (key, value) ->
                when (value) {
                    is Int -> addProperty(key, value)
                    is String -> addProperty(key, value)
                    else -> error("Unsupported op member $key")
                }
            }
        }

        private fun truncate(length: Int) = op("truncate", "length" to length)

        private fun flipBit(offset: Int, bit: Int) = op("flip_bit", "offset" to offset, "bit" to bit)

        private fun setByte(offset: Int, value: Int) = op("set_byte", "offset" to offset, "value" to value)

        private fun reseal(finalFlags: List<Int>? = null, patchOffset: Int? = null, patchValue: Int? = null): JsonObject = JsonObject().apply {
            addProperty("op", "reseal")
            finalFlags?.let { flags -> add("final_flags", JsonArray().apply { flags.forEach { add(it) } }) }
            if (patchOffset != null && patchValue != null) {
                add(
                    "plaintext_patch",
                    JsonObject().apply {
                        addProperty("offset", patchOffset)
                        addProperty("value", patchValue)
                    },
                )
            }
        }

        private fun hex(bytes: ByteArray) = NyxBlobReference.hex(bytes)

        private fun b64Url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
