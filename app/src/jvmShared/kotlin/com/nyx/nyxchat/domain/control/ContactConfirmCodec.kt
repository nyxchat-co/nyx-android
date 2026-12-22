package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The `contact-confirm` frame, `https://didcomm.org/navia/1.0/contact-confirm`, with the body
 * `{"proof": b64url(HMAC-SHA256(nonce, "nyx-confirm/v1" || pair_fp))}` (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet",
 * "Contact verification"). It goes in an existing direct chat, from the device that displayed an
 * invite code to the device that scanned it, and says that the scan was of a code the sender still
 * held ([ContactFingerprint.confirmProof]).
 */
object ContactConfirmCodec {

    const val TYPE_CONTACT_CONFIRM = "https://didcomm.org/navia/1.0/contact-confirm"

    private const val FIELD_PROOF = "proof"

    /** The 32-byte proof [body] holds, or null when it has none in canonical unpadded base64url. */
    fun parse(body: JSONObject?): ByteArray? {
        val proof = body?.opt(FIELD_PROOF) as? String ?: return null
        return Base64Url.decode(proof, ContactFingerprint.PROOF_BYTES)
    }

    /** The body of a frame carrying [proof]. */
    fun body(proof: ByteArray): JSONObject = JSONObject().put(FIELD_PROOF, Base64Url.encode(proof))

    /**
     * The DIDComm document of a `contact-confirm` from [from] to [to], under a fresh id: the frame
     * is a message of its own, so the inbound journal never takes it for a duplicate of another.
     */
    fun frameOf(proof: ByteArray, from: String, to: String, id: String = UUID.randomUUID().toString()): String = JSONObject().apply {
        put("id", id)
        put("type", TYPE_CONTACT_CONFIRM)
        put("from", from)
        put("to", JSONArray().put(to))
        put("body", body(proof))
    }.toString()
}
