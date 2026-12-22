package com.nyx.nyxchat.data.attachments.crypto

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * The `nyx-blob-1` vectors shared with the organisation gateway (`app/src/test/resources/blob_fixture.json`,
 * `docs/protocols/attachments.md`, "Blob format `nyx-blob-1`").
 *
 * The gateway commits the same file byte for byte as `tests/fixtures/blob_fixture.json` and checks
 * its Rust implementation against it, so a drift between the two implementations fails one of the
 * two test suites. [BlobFixtureGenerator] writes the file; [BlobFixtureTest] checks [BlobCipher]
 * against it. Parsed with Gson rather than `org.json` so these tests run on a plain JVM.
 */
internal object BlobFixture {

    const val RESOURCE = "blob_fixture.json"

    /** The file exactly as committed. */
    val bytes: ByteArray by lazy {
        val stream = BlobFixture::class.java.classLoader
            ?.getResourceAsStream(RESOURCE)
            ?: error("$RESOURCE is missing from the test resources")
        stream.use { it.readBytes() }
    }

    private val root: JsonObject by lazy { JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject }

    class Positive(
        val name: String,
        val key: ByteArray,
        val salt: ByteArray,
        val size: Int,
        val paddedSize: Int,
        val chunkCount: Int,
        val ciphertextSize: Int,
        val plaintext: ByteArray?,
        val encryptionKey: ByteArray,
        val commitment: ByteArray,
        val header: ByteArray,
        val digest: ByteArray,
        val digestB64Url: String,
        val keyB64Url: String,
        val objectBytes: ByteArray?,
    ) {
        /** The content this case encrypts, from the fixture's generator. */
        fun content(): ByteArray = NyxBlobReference.content(size)

        override fun toString(): String = name
    }

    class Negative(
        val name: String,
        val base: String,
        val key: ByteArray,
        val size: Long,
        val paddedSize: Long,
        val digest: ByteArray,
        val ops: List<JsonObject>,
        val objectSha256: ByteArray,
        val expectedError: String,
        val expectedChunk: Int?,
    ) {
        override fun toString(): String = name
    }

    val format: String get() = root.get("format").asString

    val positive: List<Positive> by lazy {
        root.getAsJsonArray("positive").map { element ->
            val case = element.asJsonObject
            Positive(
                name = case.get("name").asString,
                key = case.hex("key_hex"),
                salt = case.hex("salt_hex"),
                size = case.get("size").asInt,
                paddedSize = case.get("padded_size").asInt,
                chunkCount = case.get("chunk_count").asInt,
                ciphertextSize = case.get("ct_size").asInt,
                plaintext = case.optionalHex("plaintext_hex"),
                encryptionKey = case.hex("k_enc_hex"),
                commitment = case.hex("commitment_hex"),
                header = case.hex("header_hex"),
                digest = case.hex("digest_hex"),
                digestB64Url = case.get("digest_b64url").asString,
                keyB64Url = case.get("key_b64url").asString,
                objectBytes = case.optionalHex("object_hex"),
            )
        }
    }

    val negative: List<Negative> by lazy {
        root.getAsJsonArray("negative").map { element ->
            val case = element.asJsonObject
            Negative(
                name = case.get("name").asString,
                base = case.get("base").asString,
                key = case.hex("key_hex"),
                size = case.get("size").asLong,
                paddedSize = case.get("padded_size").asLong,
                digest = case.hex("digest_hex"),
                ops = case.getAsJsonArray("ops").map { it.asJsonObject },
                objectSha256 = case.hex("object_sha256_hex"),
                expectedError = case.get("expected_error").asString,
                expectedChunk = case.get("expected_chunk")?.takeUnless { it.isJsonNull }?.asInt,
            )
        }
    }

    fun positive(name: String): Positive = positive.single { it.name == name }

    /**
     * The object of [negative]: its base case's object with every op applied in order.
     *
     * [baseObject] is the honest object of the base case, which [BlobFixtureTest] has already
     * checked against the fixture. The ops are the fixture's `mutations` vocabulary.
     */
    fun build(negative: Negative, baseObject: ByteArray): ByteArray {
        val base = positive(negative.base)
        var bytes = baseObject.copyOf()
        for (op in negative.ops) {
            bytes = apply(op, bytes, base)
        }
        return bytes
    }

    fun apply(op: JsonObject, input: ByteArray, base: Positive): ByteArray = when (val name = op.get("op").asString) {
        "truncate" -> input.copyOf(op.get("length").asInt)
        "append" -> input + NyxBlobReference.unhex(op.get("hex").asString)
        "flip_bit" -> input.copyOf().also {
            val offset = op.get("offset").asInt
            it[offset] = (it[offset].toInt() xor (1 shl op.get("bit").asInt)).toByte()
        }
        "set_byte" -> input.copyOf().also { it[op.get("offset").asInt] = op.get("value").asInt.toByte() }
        "swap_chunks" -> {
            val first = chunkRange(op.get("first").asInt)
            val second = chunkRange(op.get("second").asInt)
            input.copyOf().also {
                input.copyInto(it, first.first, second.first, second.last + 1)
                input.copyInto(it, second.first, first.first, first.last + 1)
            }
        }
        "copy_chunk" -> {
            val from = chunkRange(op.get("from").asInt)
            val to = chunkRange(op.get("to").asInt)
            input.copyOf().also { input.copyInto(it, to.first, from.first, from.last + 1) }
        }
        "reseal" -> NyxBlobReference.encrypt(
            key = base.key,
            salt = base.salt,
            content = base.content(),
            paddedSize = base.paddedSize,
            finalFlags = op.getAsJsonArray("final_flags")?.map { it.asInt },
            plaintextPatch = op.getAsJsonObject("plaintext_patch")?.let { it.get("offset").asInt to it.get("value").asInt },
        )
        else -> error("Unknown fixture op $name")
    }

    /** The byte range of a full ciphertext chunk; the ops that move chunks only move full ones. */
    private fun chunkRange(index: Int): IntRange {
        val start = 72 + index * (NyxBlobReference.CHUNK + 16)
        return start until start + NyxBlobReference.CHUNK + 16
    }

    private fun JsonObject.hex(name: String): ByteArray = NyxBlobReference.unhex(get(name).asString)

    private fun JsonObject.optionalHex(name: String): ByteArray? = get(name)?.takeUnless { it.isJsonNull }?.let { NyxBlobReference.unhex(it.asString) }
}
