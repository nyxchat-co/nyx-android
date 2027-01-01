package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPeer
import org.json.JSONException
import org.json.JSONObject

/** What one device of ours did with a ring, as the other devices are told it. */
enum class CallHandledHow(val wire: String) {
    JOINED("joined"),
    DECLINED("declined"),
}

/**
 * The body of a `gcall-handled` message (`docs/protocols/calls.md`, "Handled on another device"): [groupId] for a group call, none
 * for a 1:1 call, of which only a decline means anything.
 */
data class CallHandledBody(val groupId: String?, val callId: String, val how: CallHandledHow) {
    fun encode(): String = JSONObject().apply { groupId?.let { put(GROUP_ID, it) } }.put(CALL_ID, callId).put(HOW, how.wire).toString()

    override fun toString(): String = "CallHandledBody(${how.wire}, group=${groupId != null})"

    companion object {
        private const val GROUP_ID = "group_id"
        private const val CALL_ID = "call_id"
        private const val HOW = "how"

        /** The body of [inner], the message a `sent` item carries, where [inner] holds it as a string or as an object; null when it is none. */
        fun parse(inner: String): CallHandledBody? = try {
            val body = when (val raw = JSONObject(inner).opt("body")) {
                is JSONObject -> raw
                is String -> JSONObject(raw)
                else -> null
            }
            body?.let(::read)
        } catch (e: JSONException) {
            null
        }

        private fun read(body: JSONObject): CallHandledBody? {
            val callId = body.text(CALL_ID) ?: return null
            val how = CallHandledHow.entries.firstOrNull { it.wire == body.text(HOW) } ?: return null
            val groupId = if (body.has(GROUP_ID)) body.text(GROUP_ID) ?: return null else null
            return CallHandledBody(groupId, callId, how)
        }

        private fun JSONObject.text(name: String): String? = (opt(name) as? String)?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Tells the person's other devices of a ring this one answered or declined, so that they stop ringing. Nothing goes to anyone else,
 * and nothing at all unless the device is at the level Standard. A failure is kept to itself: the other devices then ring on.
 */
interface CallHandledSync {
    /** The person declined the 1:1 call [callId] of [peer], which began [ageMs] ago. */
    suspend fun declined(peer: CallPeer, callId: CallId, ageMs: Long)

    /** The person did [how] with the call [callId] of the group [groupId], which began [ageMs] ago. */
    suspend fun group(groupId: String, callId: String, how: CallHandledHow, ageMs: Long)

    object None : CallHandledSync {
        override suspend fun declined(peer: CallPeer, callId: CallId, ageMs: Long) = Unit

        override suspend fun group(groupId: String, callId: String, how: CallHandledHow, ageMs: Long) = Unit
    }
}
