package com.nyx.nyxchat.domain.control

import org.json.JSONException
import org.json.JSONObject

/**
 * A line the chat draws between messages about the chat itself, stored as a `SYSTEM` message whose
 * `content` is a code and never text, so each device draws it in its own language.
 */
sealed interface SystemLine {

    /** The DID the change came from in this chat, or null when no one is named. */
    val byDid: String?

    /**
     * The chat's disappearing-messages setting changed to [secs] (0 for off). [byDid] is the DID the
     * change came from in this chat, or null when it was learned from a message's `timer` and no one
     * set it in front of us.
     */
    data class TimerChanged(val secs: Int, override val byDid: String?) : SystemLine {
        // The setter's DID is who is in this chat
        override fun toString(): String = "TimerChanged(secs=$secs, byKnown=${byDid != null})"
    }

    /** What happened to a group's membership. */
    enum class MemberEvent(val code: String) {
        JOINED("joined"),
        LEFT("left"),
        REMOVED("removed"),

        /** The admin left and named this member to take over. */
        ADMIN("admin"),
    }

    /** [memberDid] joined, left, was removed from the group or became its admin; [byDid] is the remover, set only for a removal. */
    data class MemberChanged(val event: MemberEvent, val memberDid: String, override val byDid: String?) : SystemLine {
        // Both DIDs are members of this chat
        override fun toString(): String = "MemberChanged(event=$event)"
    }

    /** [byDid] pinned the message [targetSender] sent as [targetId]; a tap on the line jumps to it. */
    data class Pinned(override val byDid: String, val targetId: String, val targetSender: String) : SystemLine {
        // All three name people in this chat and a message of theirs
        override fun toString(): String = "Pinned"
    }

    /** [byDid] unpinned the message [targetSender] sent as [targetId]; a tap on the line jumps to it. */
    data class Unpinned(override val byDid: String, val targetId: String, val targetSender: String) : SystemLine {
        // All three name people in this chat and a message of theirs
        override fun toString(): String = "Unpinned"
    }

    /** [did] changed the name they go by in this chat from [was] to [now]. */
    data class NameChanged(val did: String, val was: String, val now: String) : SystemLine {
        override val byDid: String get() = did

        // Both are people's names
        override fun toString(): String = "NameChanged"
    }

    /** [byDid], the group's creator, renamed the group to [now]. */
    data class GroupRenamed(override val byDid: String, val now: String) : SystemLine {
        // The name is the group's and the DID is a member's
        override fun toString(): String = "GroupRenamed"
    }

    /** The other side of a direct chat restored its device from a backup: its identity key is a new one, and the chat is no longer verified. */
    data object DeviceRestored : SystemLine {
        override val byDid: String? = null
    }

    /** [byDid], the group's creator, set the group's picture, or took it away. */
    data class GroupPictureChanged(override val byDid: String) : SystemLine {
        // The DID is a member's
        override fun toString(): String = "GroupPictureChanged"
    }
}

/**
 * Writes and reads the `content` of a `SYSTEM` message: `{"k":"timer","secs":int,"by":"did"?}`,
 * `{"k":"member","ev":"joined"|"left"|"removed"|"admin","did":"did","by":"did"?}` or
 * `{"k":"pin","by":"did","id":"wire id","from":"sender did"}` (`"k":"unpin"` for an unpin),
 * `{"k":"name","did":"did","was":"name","now":"name"}` `{"k":"gname","by":"did","now":"name"}`, `{"k":"gpic","by":"did"}` or `{"k":"restored"}`.
 */
object SystemLineCodec {

    private const val FIELD_KIND = "k"
    private const val FIELD_SECS = "secs"
    private const val FIELD_BY = "by"
    private const val FIELD_EVENT = "ev"
    private const val FIELD_DID = "did"
    private const val KIND_TIMER = "timer"
    private const val KIND_MEMBER = "member"
    private const val KIND_PIN = "pin"
    private const val KIND_UNPIN = "unpin"
    private const val KIND_NAME = "name"
    private const val KIND_GROUP_NAME = "gname"
    private const val KIND_GROUP_PICTURE = "gpic"
    private const val KIND_RESTORED = "restored"
    private const val FIELD_WAS = "was"
    private const val FIELD_NOW = "now"
    private const val FIELD_ID = "id"
    private const val FIELD_FROM = "from"

    /** The content of the line for a timer change. */
    fun timerContent(secs: Int, byDid: String?): String = JSONObject().apply {
        put(FIELD_KIND, KIND_TIMER)
        put(FIELD_SECS, secs)
        if (byDid != null) put(FIELD_BY, byDid)
    }.toString()

    /** The content of the line for a membership change; [byDid] is written only for a removal. */
    fun memberContent(event: SystemLine.MemberEvent, memberDid: String, byDid: String?): String = JSONObject().apply {
        put(FIELD_KIND, KIND_MEMBER)
        put(FIELD_EVENT, event.code)
        put(FIELD_DID, memberDid)
        if (event == SystemLine.MemberEvent.REMOVED && byDid != null) put(FIELD_BY, byDid)
    }.toString()

    /** The content of the line for a pin, or an unpin when [pinned] is false, of the message [targetSender] sent as [targetId]. */
    fun pinContent(byDid: String, targetId: String, targetSender: String, pinned: Boolean = true): String = JSONObject().apply {
        put(FIELD_KIND, if (pinned) KIND_PIN else KIND_UNPIN)
        put(FIELD_BY, byDid)
        put(FIELD_ID, targetId)
        put(FIELD_FROM, targetSender)
    }.toString()

    /** The content of the line for a name [did] changed from [was] to [now]. */
    fun nameContent(did: String, was: String, now: String): String = JSONObject().apply {
        put(FIELD_KIND, KIND_NAME)
        put(FIELD_DID, did)
        put(FIELD_WAS, was)
        put(FIELD_NOW, now)
    }.toString()

    /** The content of the line for the group's rename to [now] by [byDid]. */
    fun groupNameContent(byDid: String, now: String): String = JSONObject().apply {
        put(FIELD_KIND, KIND_GROUP_NAME)
        put(FIELD_BY, byDid)
        put(FIELD_NOW, now)
    }.toString()

    /** The content of the line for a picture [byDid], the group's creator, set or removed. */
    fun groupPictureContent(byDid: String): String = JSONObject().apply {
        put(FIELD_KIND, KIND_GROUP_PICTURE)
        put(FIELD_BY, byDid)
    }.toString()

    /** The content of the line for a peer who restored its device. */
    fun restoredContent(): String = JSONObject().put(FIELD_KIND, KIND_RESTORED).toString()

    /** The line [content] holds, or null when it is not a code this build knows. */
    fun decode(content: String): SystemLine? {
        if (!content.startsWith("{")) return null
        return try {
            val json = JSONObject(content)
            when (json.opt(FIELD_KIND)) {
                KIND_TIMER -> {
                    val secs = (json.opt(FIELD_SECS) as? Int)?.takeIf { it >= 0 } ?: return null
                    SystemLine.TimerChanged(secs, json.opt(FIELD_BY) as? String)
                }
                KIND_MEMBER -> {
                    val event = SystemLine.MemberEvent.entries.firstOrNull { it.code == json.opt(FIELD_EVENT) } ?: return null
                    val did = (json.opt(FIELD_DID) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    val by = (json.opt(FIELD_BY) as? String)?.takeIf { it.isNotBlank() }
                    if (event == SystemLine.MemberEvent.REMOVED) {
                        SystemLine.MemberChanged(event, did, by ?: return null)
                    } else {
                        SystemLine.MemberChanged(event, did, null)
                    }
                }
                KIND_PIN, KIND_UNPIN -> {
                    val by = (json.opt(FIELD_BY) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    val id = (json.opt(FIELD_ID) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    val from = (json.opt(FIELD_FROM) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    if (json.opt(FIELD_KIND) == KIND_PIN) SystemLine.Pinned(by, id, from) else SystemLine.Unpinned(by, id, from)
                }
                KIND_NAME -> {
                    val did = (json.opt(FIELD_DID) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    val was = json.opt(FIELD_WAS) as? String ?: return null
                    val now = (json.opt(FIELD_NOW) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    SystemLine.NameChanged(did, was, now)
                }
                KIND_GROUP_NAME -> {
                    val by = (json.opt(FIELD_BY) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    val now = (json.opt(FIELD_NOW) as? String)?.takeIf { it.isNotBlank() } ?: return null
                    SystemLine.GroupRenamed(by, now)
                }
                KIND_GROUP_PICTURE -> SystemLine.GroupPictureChanged((json.opt(FIELD_BY) as? String)?.takeIf { it.isNotBlank() } ?: return null)
                KIND_RESTORED -> SystemLine.DeviceRestored
                else -> null
            }
        } catch (e: JSONException) {
            null
        }
    }
}
