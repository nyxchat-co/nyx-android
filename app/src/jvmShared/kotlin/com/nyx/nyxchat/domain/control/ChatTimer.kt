package com.nyx.nyxchat.domain.control

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A chat's disappearing-messages setting as it travels: `{"secs": int, "rev": int}`
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * [secs] is 0 for off, otherwise [ChatTimerCodec.MIN_SECS] to [ChatTimerCodec.MAX_SECS]. [rev] is the
 * setting's revision, 1 to [ChatTimerCodec.MAX_REV]: the setter sends the revision it knows plus
 * one. On a content message the same object is both that message's own lifetime and the sender's
 * view of the chat's setting, so there is one value and nothing to disagree.
 */
data class ChatTimer(val secs: Int, val rev: Long)

/**
 * Reads and orders [ChatTimer]s: the `timer` member of a chat body and of an attachment descriptor
 * body, and the body of a `chat-timer` frame.
 *
 * The two readings differ on purpose. A content message is never dropped for its timer, so
 * [ofMessage] clamps `secs` into range and reads an unusable value as absent. A `chat-timer` frame
 * has nothing else in it, so [ofFrame] refuses an out-of-range value and the frame is dropped.
 */
object ChatTimerCodec {

    const val TYPE_CHAT_TIMER = "https://didcomm.org/navia/1.0/chat-timer"

    const val FIELD_TIMER = "timer"
    private const val FIELD_SECS = "secs"
    private const val FIELD_REV = "rev"

    /** The shortest lifetime a timer sets, in seconds. */
    const val MIN_SECS = 30

    /** The longest, 28 days. */
    const val MAX_SECS = 2_419_200

    /**
     * The highest revision, 2^53 - 1: the largest integer every JSON implementation reads exactly.
     * Stepping a chat there takes about 2^43 frames of [MAX_REV_JUMP] each, so the ceiling is
     * never reached by honest use or by a member's frames.
     */
    const val MAX_REV = 9_007_199_254_740_991L

    /**
     * The highest revision a group invite may seed its group with, 2^31: far past any honest
     * history and far below [MAX_REV], so an invite cannot start a group at the ceiling.
     */
    const val MAX_INVITE_REV = 2_147_483_648L

    /**
     * How far past the local revision a received one may be before it is ignored, so one member
     * cannot pin the setting forever by sending a huge revision.
     */
    const val MAX_REV_JUMP = 1_024

    /**
     * The lifetimes the chat settings offer, in seconds: off, 1 minute, 5 minutes, 1 hour, 1 day and 1 week.
     * Every one is a value [ofFrame] takes, and a receiver adopts any lifetime in range, so the list
     * is what this build offers and not what a peer may send.
     */
    val CHOICES: List<Int> = listOf(0, 60, 300, 3_600, 86_400, 604_800)

    /** [timer] as its wire object. */
    fun toJson(timer: ChatTimer): JSONObject = JSONObject().put(FIELD_SECS, timer.secs).put(FIELD_REV, timer.rev)

    /**
     * The DIDComm document of a `chat-timer` frame from [from] to [to], under a fresh id: the frame
     * is a message of its own, never the id of anything it is about, or the inbound journal would
     * take it for a duplicate. The body is [timer] as [toJson] writes it.
     */
    fun frameOf(timer: ChatTimer, from: String, to: String, id: String = UUID.randomUUID().toString()): String = JSONObject().apply {
        put("id", id)
        put("type", TYPE_CHAT_TIMER)
        put("from", from)
        put("to", JSONArray().put(to))
        put("body", toJson(timer))
    }.toString()

    /**
     * The timer a content message carries in [value], its `timer` member, or null when it carries
     * none that can be read. `secs` is clamped into 0 or [MIN_SECS]..[MAX_SECS]: a value below
     * zero reads as off, one from 1 to 29 as [MIN_SECS], one above [MAX_SECS] as [MAX_SECS]. A
     * `secs` or `rev` that is not a JSON integer, and a `rev` below 1 or past [MAX_REV], make
     * the whole timer absent. The message is stored either way.
     */
    fun ofMessage(value: Any?): ChatTimer? {
        val obj = value as? JSONObject ?: return null
        val secs = integerOf(obj.opt(FIELD_SECS)) ?: return null
        val rev = revOf(obj.opt(FIELD_REV)) ?: return null
        val clamped = when {
            secs <= 0L -> 0
            secs < MIN_SECS -> MIN_SECS
            secs > MAX_SECS -> MAX_SECS
            else -> secs.toInt()
        }
        return ChatTimer(clamped, rev)
    }

    /**
     * The timer a group invite carries in [value], its `timer` member: [ofMessage]'s reading, and
     * absent when its `rev` is past [MAX_INVITE_REV].
     */
    fun ofInvite(value: Any?): ChatTimer? = ofMessage(value)?.takeIf { it.rev <= MAX_INVITE_REV }

    /**
     * The timer a `chat-timer` frame's [body] carries, or null when the frame is to be dropped:
     * `secs` must be a JSON integer, 0 or within [MIN_SECS]..[MAX_SECS], and `rev` an integer from
     * 1 to [MAX_REV].
     */
    fun ofFrame(body: JSONObject?): ChatTimer? {
        if (body == null) return null
        val secs = integerOf(body.opt(FIELD_SECS)) ?: return null
        if (secs != 0L && secs !in MIN_SECS..MAX_SECS) return null
        val rev = revOf(body.opt(FIELD_REV)) ?: return null
        return ChatTimer(secs.toInt(), rev)
    }

    /**
     * Whether [incoming] replaces [current]: the higher revision wins; on a tie the shorter
     * non-zero `secs` wins and off loses. An equal pair replaces nothing, which is what makes a
     * replayed frame a no-op.
     */
    fun supersedes(incoming: ChatTimer, current: ChatTimer): Boolean {
        if (incoming.rev != current.rev) return incoming.rev > current.rev
        if (incoming.secs == current.secs) return false
        if (current.secs == 0) return true
        if (incoming.secs == 0) return false
        return incoming.secs < current.secs
    }

    /** Whether [incoming] is within [MAX_REV_JUMP] of [current]'s revision, or below it. */
    fun isWithinJump(incoming: ChatTimer, current: ChatTimer): Boolean = incoming.rev <= current.rev + MAX_REV_JUMP

    private fun revOf(value: Any?): Long? = integerOf(value)?.takeIf { it in 1..MAX_REV }

    /** The JSON integer [value] holds, or null for anything else: a fraction, a string, a boolean. */
    private fun integerOf(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }
}
