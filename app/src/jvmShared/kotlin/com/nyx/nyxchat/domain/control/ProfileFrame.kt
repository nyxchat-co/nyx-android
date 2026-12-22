package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/** A name and the revision its writer gave it: `{"rev": int, "value": string}`. */
data class ProfileName(val rev: Long, val value: String) {
    // The value is a person's name
    override fun toString(): String = "ProfileName"
}

/** A picture and the revision its writer gave it: a baseline JPEG, or null for "no picture". */
class ProfileAvatar(val rev: Long, val jpeg: ByteArray?) {
    // The bytes are a person's picture
    override fun toString(): String = "ProfileAvatar"
}

/**
 * A `profile` or `group-info` frame, read: the sender's [name] and [avatar], each null when the
 * frame carries none that reads, and for `group-info` the group it is about ([groupId], null for a
 * `profile`). At least one of the two is set.
 */
class ProfileFrame(val groupId: String?, val name: ProfileName?, val avatar: ProfileAvatar?) {
    // The group id, the name and the picture name the chat and its people
    override fun toString(): String = "ProfileFrame"
}

/**
 * The `profile` frame, `https://didcomm.org/navia/1.0/profile`, with the body
 * `{"name": {"rev": int, "value": string}, "avatar": {"rev": int, "jpeg": base64}}`, and the
 * `group-info` frame, `.../group-info`, with `{"group_id": string, ...}` and the same two members.
 * Both members are optional and read on their own: one that does not read is dropped and the
 * other still applies. An `avatar` with no `jpeg` is a removal.
 *
 * Each register has one writer: a peer writes its own name and picture, the creator the group's.
 * So a register applies when its revision is above the stored one, and nothing else decides between two.
 */
object ProfileCodec {

    const val MAX_REV = ChatTimerCodec.MAX_REV

    /** A picture's bytes, at most: the size a link preview's thumbnail has. */
    const val MAX_AVATAR_BYTES = LinkPreviewCodec.MAX_THUMB_BYTES

    private const val MAX_AVATAR_BASE64_LENGTH = (MAX_AVATAR_BYTES + 2) / 3 * 4

    private const val FIELD_NAME = "name"
    private const val FIELD_AVATAR = "avatar"
    private const val FIELD_JPEG = "jpeg"
    private const val FIELD_REV = "rev"
    private const val FIELD_VALUE = "value"
    private const val FIELD_GROUP_ID = "group_id"

    /** The `profile` frame [body] holds, or null when it carries no member that reads. */
    fun parseProfile(body: JSONObject?): ProfileFrame? = frameOf(null, body)

    /** The `group-info` frame [body] holds, or null when it names no group or carries no member that reads. */
    fun parseGroupInfo(body: JSONObject?): ProfileFrame? {
        val groupId = (body?.opt(FIELD_GROUP_ID) as? String)?.takeIf { it.isNotBlank() } ?: return null
        return frameOf(groupId, body)
    }

    private fun frameOf(groupId: String?, body: JSONObject?): ProfileFrame? {
        val name = nameOf(body)
        val avatar = avatarOf(body)
        return if (name == null && avatar == null) null else ProfileFrame(groupId, name, avatar)
    }

    /** Whether a register arriving at [incoming] replaces one stored at [stored]: only a higher revision does. */
    fun supersedes(incoming: Long, stored: Long): Boolean = incoming > stored

    /** The revision for a change made at [nowMs] to a register stored at [stored], or null when [stored] is at the ceiling. */
    fun nextRev(stored: Long, nowMs: Long): Long? = maxOf(nowMs, stored + 1).takeIf { it in 1..MAX_REV }

    /** The DIDComm document of a `profile` frame from [from] to [to], under a fresh id. */
    fun profileFrameOf(name: ProfileName?, avatar: ProfileAvatar?, from: String, to: String, id: String = UUID.randomUUID().toString()): String = frameOf(DidCommTypes.PROFILE, JSONObject(), name, avatar, from, to, id)

    /** The DIDComm document of a `group-info` frame about [groupId] from [from] to [to], under a fresh id. */
    fun groupInfoFrameOf(groupId: String, name: ProfileName?, avatar: ProfileAvatar?, from: String, to: String, id: String = UUID.randomUUID().toString()): String = frameOf(DidCommTypes.GROUP_INFO, JSONObject().put(FIELD_GROUP_ID, groupId), name, avatar, from, to, id)

    private fun frameOf(type: String, body: JSONObject, name: ProfileName?, avatar: ProfileAvatar?, from: String, to: String, id: String): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", JSONArray().put(to))
        if (name != null) body.put(FIELD_NAME, JSONObject().put(FIELD_REV, name.rev).put(FIELD_VALUE, name.value))
        if (avatar != null) {
            val register = JSONObject().put(FIELD_REV, avatar.rev)
            if (avatar.jpeg != null) register.put(FIELD_JPEG, Base64.getEncoder().encodeToString(avatar.jpeg))
            body.put(FIELD_AVATAR, register)
        }
        put("body", body)
    }.toString()

    private fun nameOf(body: JSONObject?): ProfileName? {
        val register = body?.opt(FIELD_NAME) as? JSONObject ?: return null
        val rev = revOf(register) ?: return null
        val value = DisplayNameSanitizer.sanitize(register.opt(FIELD_VALUE) as? String ?: return null).takeIf { it.isNotBlank() } ?: return null
        return ProfileName(rev, value)
    }

    private fun avatarOf(body: JSONObject?): ProfileAvatar? {
        val register = body?.opt(FIELD_AVATAR) as? JSONObject ?: return null
        val rev = revOf(register) ?: return null
        val encoded = when (val value = register.opt(FIELD_JPEG)) {
            null, JSONObject.NULL -> return ProfileAvatar(rev, null)
            is String -> value
            else -> return null
        }
        // Measured before decoding, so a huge string costs no allocation
        if (encoded.length > MAX_AVATAR_BASE64_LENGTH) return null
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { it.size <= MAX_AVATAR_BYTES && LinkPreviewCodec.looksLikeJpeg(it) }?.let { ProfileAvatar(rev, it) }
    }

    private fun revOf(register: JSONObject): Long? = when (val value = register.opt(FIELD_REV)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it in 1..MAX_REV }
}
