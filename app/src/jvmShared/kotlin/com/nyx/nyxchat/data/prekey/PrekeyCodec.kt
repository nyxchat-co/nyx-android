package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject

/**
 * The bodies of `prekey-put` and `prekey-get` and the strict reading of the `prekey` answer: the
 * ML-KEM key of a pending QR or link invite, which the code carries only as a fingerprint.
 *
 * An answer is read strictly: a JSON object whose `did` is the one asked about, and for a get a
 * `kem` that is exactly 1184 bytes of canonical unpadded base64url. The key is public, but no DID
 * or key reaches a log line.
 */
internal object PrekeyCodec {
    const val TYPE_PUT = "https://didcomm.org/navia/1.0/prekey-put"
    const val TYPE_GET = "https://didcomm.org/navia/1.0/prekey-get"
    const val TYPE_PREKEY = "https://didcomm.org/navia/1.0/prekey"

    private const val FIELD_DID = "did"
    private const val FIELD_KEM = "kem"

    fun putMembers(did: String, kem: ByteArray): JSONObject? {
        if (did.isEmpty() || kem.size != PeerBundle.KEM_BYTES) return null
        return JSONObject().put(FIELD_DID, did).put(FIELD_KEM, Base64Url.encode(kem))
    }

    fun getMembers(did: String): JSONObject? = if (did.isEmpty()) null else JSONObject().put(FIELD_DID, did)

    /** Whether [body] is the `prekey` answer to a put of [did]: the reply of a stored key, with no `kem`. */
    fun isStoredReply(body: String, did: String): Boolean = objectOf(body)?.let { it.optString(FIELD_DID) == did } == true

    /** The key [body] hands over for [did], or null when the answer is not what a get must get. */
    fun kemOf(body: String, did: String): ByteArray? {
        val fields = objectOf(body) ?: return null
        if (fields.optString(FIELD_DID) != did) return null
        return Base64Url.decode(fields.optString(FIELD_KEM), PeerBundle.KEM_BYTES)
    }

    private fun objectOf(body: String): JSONObject? = try {
        JSONObject(body)
    } catch (e: org.json.JSONException) {
        null
    }
}
