package com.nyx.nyxchat.data.directory

import org.json.JSONObject

/**
 * The cross-implementation test vector shared with the mediator
 * (`app/src/test/resources/directory_fixture.json`).
 *
 * Both the Rust signer and this client verify against the same file, which is what makes "our
 * canonical form matches theirs" a fact rather than a hope. If a change here needs the fixture
 * regenerated, the Rust side has to be regenerated too.
 */
object DirectoryFixture {

    const val ONE_DAY_MS = 24L * 60L * 60L * 1000L

    private val root: JSONObject by lazy {
        val stream = DirectoryFixture::class.java.classLoader
            ?.getResourceAsStream("directory_fixture.json")
            ?: error("directory_fixture.json is missing from the test resources")
        JSONObject(stream.bufferedReader().use { it.readText() })
    }

    /** base64url public key of the development signing key. */
    val publicKeyB64Url: String get() = root.getString("public_key_b64url")

    /** `sig.key_id` the fixture was signed under; also the one trust anchor this build ships. */
    val keyId: String get() = root.getString("key_id")

    /** The fixture's `expires_at` as epoch millis. */
    val expiresAt: Long get() = parseDirectoryTimestamp(directorySigned().getString("expires_at"))!!

    /** A clock inside the fixture's validity window. */
    val validClock: DirectoryClock get() = DirectoryClock { expiresAt - ONE_DAY_MS }

    /** The full signed directory document, `sig` included. */
    fun directorySigned(): JSONObject = JSONObject(root.getJSONObject("directory_signed").toString())

    /** The exact JCS bytes that were signed for the full document. */
    val directoryCanonical: String get() = root.getString("directory_canonical_utf8")

    val directorySignature: String get() = root.getString("directory_sig_b64url")

    val directoryCanonicalSha256: String get() = root.getString("directory_canonical_sha256")

    /** The signed single-entry document served by `GET /orgs/{id}`. */
    fun entrySigned(): JSONObject = JSONObject(root.getJSONObject("entry_signed").toString())

    val entryCanonical: String get() = root.getString("entry_canonical_utf8")

    val entrySignature: String get() = root.getString("entry_sig_b64url")

    /** The full signed document as it would arrive over the wire. */
    fun directoryBody(): String = directorySigned().toString()

    /** The single-entry document as it would arrive over the wire. */
    fun entryBody(): String = entrySigned().toString()
}
