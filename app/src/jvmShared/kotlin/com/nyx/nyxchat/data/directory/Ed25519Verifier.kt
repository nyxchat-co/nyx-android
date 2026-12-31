package com.nyx.nyxchat.data.directory

import com.google.crypto.tink.subtle.Ed25519Verify
import java.security.GeneralSecurityException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verifies a directory signature against the trust anchors compiled into this build.
 *
 * `java.security`'s "Ed25519" algorithm only exists from API 33 and this app ships to API 26, so
 * verification goes through Tink's pure-Java [Ed25519Verify] instead. It needs no provider
 * registration and no Android framework class, which also lets the tests run on a plain JVM.
 *
 * Every path here answers a boolean rather than throwing: a bad signature is an expected outcome
 * on a hostile network, not an exceptional one, and the caller's job is the same either way —
 * drop the document.
 */
@Singleton
class Ed25519Verifier @Inject constructor() {

    /**
     * Whether [signatureB64Url] is a valid Ed25519 signature over [message] under the public key
     * this build associates with [keyId].
     *
     * Returns false for an unknown [keyId], a signature that is not 64 bytes of base64url, or a
     * signature that simply does not check out. The three are deliberately indistinguishable to
     * the caller: all of them mean the document is rejected whole (`docs/protocols/whistles.md`, "Signed directory").
     */
    fun verify(keyId: String, message: ByteArray, signatureB64Url: String): Boolean {
        val publicKey = DirectoryTrustAnchors.publicKeyFor(keyId) ?: return false
        return verifyWith(publicKey, message, signatureB64Url)
    }

    /** [verify] under [publicKey], for a signed document whose anchors are not the directory's. */
    fun verifyWith(publicKey: ByteArray, message: ByteArray, signatureB64Url: String): Boolean {
        val signature = decodeBase64Url(signatureB64Url) ?: return false
        if (signature.size != SIGNATURE_BYTES) return false

        return try {
            Ed25519Verify(publicKey).verify(signature, message)
            true
        } catch (e: GeneralSecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * RFC 4648 §5 without padding, which is what the directory emits. The decoder tolerates
     * padding as well, so a padded signature still verifies rather than failing on a formality.
     */
    private fun decodeBase64Url(value: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
        null
    }

    private companion object {
        const val SIGNATURE_BYTES = 64
    }
}
