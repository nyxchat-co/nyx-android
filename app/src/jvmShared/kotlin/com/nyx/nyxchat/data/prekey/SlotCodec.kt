package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONException
import org.json.JSONObject

/**
 * The bodies of `slot-put`, `slot-take`, `slot-get` and `slot-drop` and the strict reading of the `slot` answer
 * (`docs/protocols/word-codes.md`). A slot id and a claim are 16 bytes in 22 base64url characters; a blob is exactly
 * 4134 characters. Nothing here reaches a log line.
 */
internal object SlotCodec {
    const val TYPE_PUT = "https://didcomm.org/navia/1.0/slot-put"
    const val TYPE_TAKE = "https://didcomm.org/navia/1.0/slot-take"
    const val TYPE_GET = "https://didcomm.org/navia/1.0/slot-get"
    const val TYPE_DROP = "https://didcomm.org/navia/1.0/slot-drop"
    const val TYPE_SLOT = "https://didcomm.org/navia/1.0/slot"

    private const val BLOB_CHARS = 4134
    private const val FIELD_ID = "id"
    private const val FIELD_BLOB = "blob"

    /** The members of a `slot-put`. An [open] slot is read by any caller, any number of times, and never taken; the member is left out for a one-time slot. */
    fun putMembers(id: String, blob: String, ttlS: Long, open: Boolean = false): JSONObject? {
        if (!isId(id) || blob.length != BLOB_CHARS) return null
        return JSONObject().put(FIELD_ID, id).put(FIELD_BLOB, blob).put("ttl_s", ttlS).apply { if (open) put("open", true) }
    }

    fun getMembers(id: String): JSONObject? = if (isId(id)) JSONObject().put(FIELD_ID, id) else null

    fun takeMembers(id: String, claim: ByteArray): JSONObject? {
        if (!isId(id) || claim.size != 16) return null
        return JSONObject().put(FIELD_ID, id).put("claim", Base64Url.encode(claim))
    }

    fun dropMembers(id: String): JSONObject? = if (isId(id)) JSONObject().put(FIELD_ID, id) else null

    /** Whether [body] is the `slot` answer for [id]. */
    fun isReplyFor(body: String, id: String): Boolean = objectOf(body)?.optString(FIELD_ID) == id

    /** The blob [body] hands over for [id], or null when the answer is not what a take must get. */
    fun blobOf(body: String, id: String): String? {
        val fields = objectOf(body) ?: return null
        if (fields.optString(FIELD_ID) != id) return null
        return fields.optString(FIELD_BLOB).takeIf { it.length == BLOB_CHARS }
    }

    private fun isId(id: String): Boolean = Base64Url.decode(id, 16) != null

    private fun objectOf(body: String): JSONObject? = try {
        JSONObject(body)
    } catch (e: JSONException) {
        null
    }
}
