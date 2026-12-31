package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.directory.Ed25519Verifier
import com.nyx.nyxchat.data.directory.JsonCanonicalizer
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64

internal const val TEST_KEY_ID = "nyx-upd-test"
internal const val TEST_SYSTEM = "macos-arm64"

/** Test manifests signed by a key of this run, and the anchors that trust it. */
internal class SignedUpdates {
    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    /** The raw 32 bytes at the end of the X.509 form. */
    val publicKey: String = Base64.getUrlEncoder().withoutPadding().encodeToString(keys.public.encoded.takeLast(32).toByteArray())

    val anchors = UpdateTrustAnchors(mapOf(TEST_KEY_ID to publicKey, "nyx-dir-test" to publicKey))

    val verifier = UpdateManifestVerifier(anchors, Ed25519Verifier())

    fun manifest(
        content: ByteArray,
        name: String = "Nyx-2.0.0-macos-arm64.zip",
        keyId: String = TEST_KEY_ID,
        change: JSONObject.() -> Unit = {},
    ): ByteArray {
        val document = JSONObject()
            .put("type", "nyx-desktop-update/1")
            .put("build", 101)
            .put("version", "2.0.0")
            .put("generated_at", "2027-01-01T00:00:00Z")
            .put("expires_at", "2027-06-30T00:00:00Z")
            .put("files", JSONObject().put(TEST_SYSTEM, JSONObject().put("name", name).put("size", content.size).put("sha256", sha256Of(content))))
        document.change()
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(keys.private)
        signer.update(JsonCanonicalizer.canonicalize(document))
        val signature = JSONObject().put("alg", "Ed25519").put("key_id", keyId).put("value", Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()))
        return document.put("sig", signature).toString().toByteArray()
    }
}

internal fun sha256Of(content: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
