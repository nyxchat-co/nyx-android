package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.BuildConfig
import java.util.Base64

/**
 * The Ed25519 public keys this build will accept a signed organisation directory from
 * (`docs/protocols/whistles.md`, "Signed directory").
 *
 * The directory is the list of organisations a source can blow a whistle to, and each entry
 * carries the DID their first message is encrypted for. A forged entry is a forged recipient, so
 * the trust decision cannot live on the mediator: the keys are compiled into the app and a
 * document signed by anything else is rejected whole.
 *
 * ### Key lifecycle
 *
 * The signing key never exists on the mediator. It is generated offline with
 * the mediator's `sign-directory keygen`, which prints the `key_id` and the base64url public
 * key that belong in [ANCHORS]. `nyx-dir-prod-2026a` signs every document; `nyx-dir-prod-2026b`
 * is a standby whose private half stays offline. One document carries one signature, so a switch
 * away from `a` reaches every shipped version only if `b` is already pinned. `nyx-dir-dev-2026`
 * is for fixtures and the local compose stack and is pinned in debug builds only: a release
 * trusts exactly the two production keys.
 *
 * Rotation ships in an app release and nowhere else — there is deliberately no way for the
 * mediator to hand the app a new trust anchor.
 */
object DirectoryTrustAnchors {

    /** `key_id` → raw 32-byte Ed25519 public key, base64url without padding. */
    private val ANCHORS: Map<String, String> = buildMap {
        put("nyx-dir-prod-2026a", "nXSRiP5js1egCNiFIDFIIMSRuUnGsPg7-DPawiONG44")
        put("nyx-dir-prod-2026b", "QN16uaiCz0-Wr3lzf_sy4dHyl3z5Mgh0RwzYKyDEd_I")
        if (BuildConfig.DEBUG) put("nyx-dir-dev-2026", "NoRE4gLhpxT-jyv94UwmPxrYQ38aRFkZcRVzJ66Z6Gs")
    }

    /** Raw 32-byte public key for [keyId], or null when this build does not trust that key. */
    fun publicKeyFor(keyId: String): ByteArray? {
        val encoded = ANCHORS[keyId] ?: return null
        return try {
            Base64.getUrlDecoder().decode(encoded).takeIf { it.size == ED25519_PUBLIC_KEY_BYTES }
        } catch (e: IllegalArgumentException) {
            // A malformed constant is a build-time mistake, not something a document can trigger.
            null
        }
    }

    /** Every `key_id` this build trusts. */
    fun knownKeyIds(): Set<String> = ANCHORS.keys

    private const val ED25519_PUBLIC_KEY_BYTES = 32
}
