package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.ReplyToCodec
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One reaction frame, read: the reactor's emoji for the message [targetId] that [targetSender]
 * sent, with the sender's counter [at]. A null [emoji] removes the reaction.
 */
class ReactionFrame(val targetId: String, val targetSender: String, val emoji: String?, val at: Long) {
    // Ids and DIDs name the message and the people in the chat
    override fun toString(): String = "ReactionFrame(removal=${emoji == null})"
}

/**
 * The `reaction` frame, `https://didcomm.org/navia/1.0/reaction`, with the body
 * `{"id": <target wire id>, "from": <target wire sender DID>, "emoji": "👍", "at": <ms>}`
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). `id` and `from` name the target the way a `reply_to`
 * does. An absent, null or empty `emoji` removes the reaction.
 */
object ReactionCodec {

    const val TYPE_REACTION = "https://didcomm.org/navia/1.0/reaction"

    private const val FIELD_ID = "id"
    private const val FIELD_FROM = "from"
    private const val FIELD_EMOJI = "emoji"
    private const val FIELD_AT = "at"

    /**
     * The frame [body] holds, or null when it is to be dropped: the id breaks the message id rule,
     * `from` is blank or over [ReplyToCodec.MAX_DID_BYTES], `at` is not a positive JSON integer,
     * or `emoji` is present and is not a string that [EmojiRules.isValid] takes.
     */
    fun parse(body: JSONObject?): ReactionFrame? {
        if (body == null) return null
        val id = (body.opt(FIELD_ID) as? String)?.takeIf { MessageId.isValid(it) } ?: return null
        val from = (body.opt(FIELD_FROM) as? String)?.takeIf { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= ReplyToCodec.MAX_DID_BYTES } ?: return null
        val at = positiveInteger(body.opt(FIELD_AT)) ?: return null
        val emoji = when (val raw = body.opt(FIELD_EMOJI)) {
            null, JSONObject.NULL -> null
            is String -> if (raw.isEmpty()) null else raw.takeIf(EmojiRules::isValid) ?: return null
            else -> return null
        }
        return ReactionFrame(id, from, emoji, at)
    }

    /**
     * The DIDComm document of a `reaction` frame from [from] to [to], under a fresh id: the frame is
     * a message of its own, never the id of the message it is about, or the inbound journal would
     * take it for a duplicate of that message. A null [emoji] is a removal and leaves the member
     * out. The pack stamps its times, as for every control frame, so the frame is built again at
     * each send and never kept.
     */
    fun frameOf(
        targetId: String,
        targetSender: String,
        emoji: String?,
        at: Long,
        from: String,
        to: String,
        id: String = UUID.randomUUID().toString(),
    ): String = JSONObject().apply {
        put("id", id)
        put("type", TYPE_REACTION)
        put("from", from)
        put("to", JSONArray().put(to))
        put(
            "body",
            JSONObject().apply {
                put(FIELD_ID, targetId)
                put(FIELD_FROM, targetSender)
                if (emoji != null) put(FIELD_EMOJI, emoji)
                put(FIELD_AT, at)
            },
        )
    }.toString()

    private fun positiveInteger(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it > 0 }
}

/**
 * What a reaction's `emoji` may be: at most [MAX_CODE_POINTS] code points and [MAX_BYTES] bytes of
 * UTF-8, every code point inside a fixed table, so a peer cannot put arbitrary text, a link or a
 * wall of characters under someone's message. The table is the same on every platform, pinned by
 * the shared fixture.
 *
 * Allowed: U+200D (zero width joiner), U+FE0F (variation selector 16), U+20E3 (combining keycap),
 * U+2000 to U+2BFF, U+3030, U+303D, U+3297, U+3299, U+1F000 to U+1FAFF and the tag characters
 * U+E0020 to U+E007F. The digits, `#` and `*` only as the base of a keycap: followed by U+20E3,
 * with U+FE0F between the two when the sender wrote one.
 */
object EmojiRules {

    const val MAX_CODE_POINTS = 12
    const val MAX_BYTES = 48

    private const val ZWJ = 0x200D
    private const val VS16 = 0xFE0F
    private const val KEYCAP = 0x20E3

    /** Whether [emoji] is a valid, non-empty reaction; the empty string is a removal and is not one. */
    fun isValid(emoji: String): Boolean {
        if (emoji.isEmpty()) return false
        if (emoji.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return false
        val points = emoji.codePoints().toArray()
        if (points.size > MAX_CODE_POINTS) return false
        for (index in points.indices) {
            val point = points[index]
            if (point == '#'.code || point == '*'.code || point in '0'.code..'9'.code) {
                if (!startsKeycap(points, index)) return false
            } else if (!isInTable(point)) {
                return false
            }
        }
        return true
    }

    private fun startsKeycap(points: IntArray, index: Int): Boolean {
        val next = points.getOrNull(index + 1) ?: return false
        if (next == KEYCAP) return true
        return next == VS16 && points.getOrNull(index + 2) == KEYCAP
    }

    private fun isInTable(point: Int): Boolean = point == ZWJ ||
        point == VS16 ||
        point == KEYCAP ||
        point in 0x2000..0x2BFF ||
        point == 0x3030 ||
        point == 0x303D ||
        point == 0x3297 ||
        point == 0x3299 ||
        point in 0x1F000..0x1FAFF ||
        point in 0xE0020..0xE007F
}
