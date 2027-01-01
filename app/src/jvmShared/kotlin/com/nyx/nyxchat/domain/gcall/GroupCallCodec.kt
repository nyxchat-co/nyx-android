package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The two group frames of a group call, `gcall-start` and `gcall-end` (`docs/protocols/group-calls.md`, "Group frames").
 * Bodies are `{group_id, call_id, secret, media}` and `{group_id, call_id}`; the call id is a UUID v4 and
 * the secret 32 bytes of canonical unpadded base64url.
 */
object GroupCallCodec {

    private const val FIELD_GROUP_ID = "group_id"
    private const val FIELD_CALL_ID = "call_id"
    private const val FIELD_SECRET = "secret"
    private const val FIELD_MEDIA = "media"
    private const val FIELD_KEY = "key"
    private const val FIELD_N = "n"

    private val UUID_V4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    /** What [body] holds, or null when anything is missing, not canonical or of the wrong size. */
    fun parseStart(body: JSONObject?): GroupCallStart? {
        val groupId = (body?.opt(FIELD_GROUP_ID) as? String)?.takeIf { it.isNotBlank() } ?: return null
        val callId = (body.opt(FIELD_CALL_ID) as? String)?.takeIf(::isCallId) ?: return null
        val secret = Base64Url.decode(body.opt(FIELD_SECRET) as? String ?: return null, GroupCallRules.SECRET_BYTES) ?: return null
        val media = mediaOf(body.opt(FIELD_MEDIA) as? JSONArray ?: return null) ?: return null
        return GroupCallStart(groupId, callId, secret, media)
    }

    fun parseEnd(body: JSONObject?): GroupCallEnd? {
        val groupId = (body?.opt(FIELD_GROUP_ID) as? String)?.takeIf { it.isNotBlank() } ?: return null
        val callId = (body.opt(FIELD_CALL_ID) as? String)?.takeIf(::isCallId) ?: return null
        return GroupCallEnd(groupId, callId)
    }

    /** A `gcall-ring-key` body: a group id, a 32-byte key and a whole `n` of at least 0. */
    fun parseRingKey(body: JSONObject?): GroupRingKey? {
        val groupId = (body?.opt(FIELD_GROUP_ID) as? String)?.takeIf { it.isNotBlank() } ?: return null
        val key = Base64Url.decode(body.opt(FIELD_KEY) as? String ?: return null, GroupCallRules.SECRET_BYTES) ?: return null
        val n = (body.opt(FIELD_N) as? Number)?.takeIf { it is Int || it is Long }?.toLong()?.takeIf { it >= 0 } ?: return null
        return GroupRingKey(groupId, key, n)
    }

    fun startBody(start: GroupCallStart): JSONObject = JSONObject()
        .put(FIELD_GROUP_ID, start.groupId)
        .put(FIELD_CALL_ID, start.callId)
        .put(FIELD_SECRET, Base64Url.encode(start.secret))
        .put(FIELD_MEDIA, JSONArray().put(GroupCallMedia.AUDIO.wire).also { if (start.media == GroupCallMedia.VIDEO) it.put(GroupCallMedia.VIDEO.wire) })

    fun endBody(end: GroupCallEnd): JSONObject = JSONObject().put(FIELD_GROUP_ID, end.groupId).put(FIELD_CALL_ID, end.callId)

    fun ringKeyBody(ringKey: GroupRingKey): JSONObject = JSONObject().put(FIELD_GROUP_ID, ringKey.groupId).put(FIELD_KEY, Base64Url.encode(ringKey.key)).put(FIELD_N, ringKey.n)

    /** A `gcall-ring` names its call as an end does. */
    fun ringBody(groupId: String, callId: String): JSONObject = endBody(GroupCallEnd(groupId, callId))

    fun startFrameOf(start: GroupCallStart, from: String, to: String, id: String = UUID.randomUUID().toString()): String = frameOf(DidCommTypes.GCALL_START, startBody(start), from, to, id)

    fun endFrameOf(end: GroupCallEnd, from: String, to: String, id: String = UUID.randomUUID().toString()): String = frameOf(DidCommTypes.GCALL_END, endBody(end), from, to, id)

    fun ringKeyFrameOf(ringKey: GroupRingKey, from: String, to: String, id: String = UUID.randomUUID().toString(), type: String = DidCommTypes.GCALL_RING_KEY): String = frameOf(type, ringKeyBody(ringKey), from, to, id)

    fun isCallId(text: String): Boolean = UUID_V4.matches(text)

    /** `["audio"]` or `["audio","video"]`; anything else is not a start this app understands. */
    private fun mediaOf(array: JSONArray): GroupCallMedia? {
        val words = (0 until array.length()).map { array.opt(it) as? String ?: return null }
        return when (words) {
            listOf(GroupCallMedia.AUDIO.wire) -> GroupCallMedia.AUDIO
            listOf(GroupCallMedia.AUDIO.wire, GroupCallMedia.VIDEO.wire) -> GroupCallMedia.VIDEO
            else -> null
        }
    }

    private fun frameOf(type: String, body: JSONObject, from: String, to: String, id: String): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", JSONArray().put(to))
        put("body", body)
    }.toString()
}
