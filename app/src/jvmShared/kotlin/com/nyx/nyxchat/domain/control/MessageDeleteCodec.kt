package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.MessageId
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The `message-delete` frame, `https://didcomm.org/navia/1.0/message-delete`, with the body
 * `{"ids": ["<message id>", ...]}` (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): its author asks the
 * other side to remove messages it sent. The targets are the messages stored under the proven
 * sender and each id, so only an author can delete, and the frame names no conversation.
 */
object MessageDeleteCodec {

    const val TYPE_MESSAGE_DELETE = "https://didcomm.org/navia/1.0/message-delete"

    /** The most ids one frame carries, and the most a receiver reads from one. */
    const val MAX_IDS = 100

    private const val FIELD_IDS = "ids"

    /**
     * The ids [body] names, or null when the frame is to be dropped: `ids` is not an array, or
     * none of its entries is a string that breaks no message id rule ([MessageId.isValid]). An entry
     * that is not such a string is skipped; the rest are capped at [MAX_IDS], in order, and then
     * de-duplicated, the order a `delivered` receipt reads its ids in.
     */
    fun parse(body: JSONObject?): List<String>? {
        val ids = body?.opt(FIELD_IDS) as? JSONArray ?: return null
        val valid = (0 until ids.length()).asSequence()
            .mapNotNull { index -> (ids.opt(index) as? String)?.takeIf(MessageId::isValid) }
            .take(MAX_IDS)
            .distinct()
            .toList()
        return valid.takeIf { it.isNotEmpty() }
    }

    /**
     * The DIDComm document of a `message-delete` frame from [from] to [to] for [ids], at most
     * [MAX_IDS], under a fresh id: the frame is a message of its own, never the id of one it names, or the
     * inbound journal would take it for a duplicate of that message. The pack stamps its times, as
     * for every control frame, so the frame is built again at each send and never kept.
     */
    fun frameOf(ids: List<String>, from: String, to: String, id: String = UUID.randomUUID().toString()): String {
        require(ids.size in 1..MAX_IDS) { "A message-delete frame carries 1 to $MAX_IDS ids" }
        return JSONObject().apply {
            put("id", id)
            put("type", TYPE_MESSAGE_DELETE)
            put("from", from)
            put("to", JSONArray().put(to))
            put("body", JSONObject().put(FIELD_IDS, JSONArray(ids)))
        }.toString()
    }
}
