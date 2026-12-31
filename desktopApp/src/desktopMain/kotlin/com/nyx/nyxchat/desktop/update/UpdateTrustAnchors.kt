package com.nyx.nyxchat.desktop.update

import java.util.Base64
import javax.inject.Inject

/**
 * The Ed25519 public keys a desktop update manifest is accepted from. Their private halves stay offline with the owner and are
 * not the directory's keys; an update key's id starts `nyx-upd-`, and no other id is looked up here.
 *
 * A release pins none yet, so nothing is fetched and nothing is accepted until the keys exist.
 */
class UpdateTrustAnchors internal constructor(private val keys: Map<String, String>) {
    @Inject
    constructor() : this(RELEASE_KEYS)

    val isEmpty: Boolean get() = keys.isEmpty()

    /** The raw public key of [keyId], or null when this build does not trust it. */
    fun publicKeyFor(keyId: String): ByteArray? {
        if (!keyId.startsWith(KEY_ID_PREFIX)) return null
        return keys[keyId]?.let { Base64.getUrlDecoder().decode(it) }
    }

    private companion object {
        const val KEY_ID_PREFIX = "nyx-upd-"

        /** `key_id` to the raw 32-byte public key, base64url without padding. */
        val RELEASE_KEYS = emptyMap<String, String>()
    }
}
