package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The `contact-merge` frame, `https://didcomm.org/navia/1.0/contact-merge`, with the body
 * `{"did_new_self", "did_new_peer", "proof"}` (`docs/protocols/whistles.md`, "Contact verification").
 * It goes in the old chat of a contact whose new chat turned out to be with the same person, and asks
 * the other end to fold the new chat into the old one. [ContactMerge.didNewSelf] is the sender's DID
 * in the new chat and [ContactMerge.didNewPeer] the receiver's. The proof is
 * [ContactFingerprint.mergeProof] under the old chat's pair secret.
 */
object ContactMergeCodec {

    const val TYPE_CONTACT_MERGE = "https://didcomm.org/navia/1.0/contact-merge"

    private const val FIELD_SELF = "did_new_self"
    private const val FIELD_PEER = "did_new_peer"
    private const val FIELD_PROOF = "proof"

    /** What [body] holds, or null when a DID is missing or blank, or the proof is not canonical unpadded base64url of [ContactFingerprint.PROOF_BYTES] bytes. */
    fun parse(body: JSONObject?): ContactMerge? {
        val didSelf = (body?.opt(FIELD_SELF) as? String)?.takeIf { it.isNotBlank() } ?: return null
        val didPeer = (body.opt(FIELD_PEER) as? String)?.takeIf { it.isNotBlank() } ?: return null
        val proof = Base64Url.decode(body.opt(FIELD_PROOF) as? String ?: return null, ContactFingerprint.PROOF_BYTES) ?: return null
        return ContactMerge(didSelf, didPeer, proof)
    }

    /** The body of a frame carrying [merge]. */
    fun body(merge: ContactMerge): JSONObject = JSONObject()
        .put(FIELD_SELF, merge.didNewSelf)
        .put(FIELD_PEER, merge.didNewPeer)
        .put(FIELD_PROOF, Base64Url.encode(merge.proof))

    /** The DIDComm document of a `contact-merge` from [from] to [to], the old chat's two DIDs, under a fresh id. */
    fun frameOf(merge: ContactMerge, from: String, to: String, id: String = UUID.randomUUID().toString()): String = JSONObject().apply {
        put("id", id)
        put("type", TYPE_CONTACT_MERGE)
        put("from", from)
        put("to", JSONArray().put(to))
        put("body", body(merge))
    }.toString()
}

/** The members of a `contact-merge`; the DIDs name the new chat. */
class ContactMerge(val didNewSelf: String, val didNewPeer: String, val proof: ByteArray) {
    // The DIDs are relationship metadata
    override fun toString(): String = "ContactMerge"
}
