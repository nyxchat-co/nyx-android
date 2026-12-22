package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.ReplyToCodec
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One pin frame, read: the actor's pin or unpin of the message [targetId] that [targetSender]
 * sent, with the sender's counter [at]. [until] is the epoch millis the pin ends at, 0 for
 * forever, and is 0 for an unpin, which carries none.
 */
class PinFrame(val targetId: String, val targetSender: String, val pin: Boolean, val until: Long, val at: Long) {

    /** Whether the frame leaves the message pinned at [now]: a pin whose [until] has passed does not. */
    fun pinsAt(now: Long): Boolean = pin && (until == 0L || until > now)

    // Ids and DIDs name the message and the people in the chat
    override fun toString(): String = "PinFrame(pin=$pin)"
}

/**
 * The `pin` frame, `https://didcomm.org/navia/1.0/pin`, with the body
 * `{"id": <target wire id>, "from": <target wire sender DID>, "pin": true, "until": <epoch ms, 0 = forever>, "at": <ms>}`
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). `id` and `from` name the target the way a `reply_to` does;
 * `until` is there only when `pin` is true.
 */
object PinCodec {

    const val TYPE_PIN = "https://didcomm.org/navia/1.0/pin"

    private const val FIELD_ID = "id"
    private const val FIELD_FROM = "from"
    private const val FIELD_PIN = "pin"
    private const val FIELD_UNTIL = "until"
    private const val FIELD_AT = "at"

    /**
     * The frame [body] holds, or null when it is to be dropped: the id breaks the message id rule,
     * `from` is blank or over [ReplyToCodec.MAX_DID_BYTES], `at` is not a positive JSON integer,
     * `pin` is not a boolean, or `pin` is true and `until` is not a non-negative JSON integer.
     */
    fun parse(body: JSONObject?): PinFrame? {
        if (body == null) return null
        val id = (body.opt(FIELD_ID) as? String)?.takeIf { MessageId.isValid(it) } ?: return null
        val from = (body.opt(FIELD_FROM) as? String)?.takeIf { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= ReplyToCodec.MAX_DID_BYTES } ?: return null
        val at = integer(body.opt(FIELD_AT))?.takeIf { it > 0 } ?: return null
        val pin = body.opt(FIELD_PIN) as? Boolean ?: return null
        val until = if (pin) integer(body.opt(FIELD_UNTIL))?.takeIf { it >= 0 } ?: return null else 0L
        return PinFrame(id, from, pin, until, at)
    }

    /**
     * The DIDComm document of a `pin` frame from [from] to [to], under a fresh id so the inbound
     * journal does not take it for a duplicate of the message it is about. An unpin leaves `until` out.
     */
    fun frameOf(
        targetId: String,
        targetSender: String,
        pin: Boolean,
        until: Long,
        at: Long,
        from: String,
        to: String,
        id: String = UUID.randomUUID().toString(),
    ): String = JSONObject().apply {
        put("id", id)
        put("type", TYPE_PIN)
        put("from", from)
        put("to", JSONArray().put(to))
        put(
            "body",
            JSONObject().apply {
                put(FIELD_ID, targetId)
                put(FIELD_FROM, targetSender)
                put(FIELD_PIN, pin)
                if (pin) put(FIELD_UNTIL, until)
                put(FIELD_AT, at)
            },
        )
    }.toString()

    private fun integer(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }
}
