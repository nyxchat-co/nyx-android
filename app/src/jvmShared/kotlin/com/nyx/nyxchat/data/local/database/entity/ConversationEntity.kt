package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing a conversation in the encrypted local database.
 *
 * Stores conversation metadata with participants serialized as JSON.
 * The last message relationship is handled via queries rather than
 * foreign keys for better performance.
 */
@Entity(
    tableName = "conversations",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["type"]),
        Index(value = ["is_pinned"]),
        Index(value = ["status"]),
    ],
)
data class ConversationEntity(
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "display_name")
    val displayName: String?,

    @ColumnInfo(name = "participants")
    val participants: String, // JSON serialized List<Participant>

    @ColumnInfo(name = "unread_count")
    val unreadCount: Int = 0,

    @ColumnInfo(name = "is_pinned")
    val isPinned: Boolean = false,

    /** When the mute ends in epoch milliseconds: null is not muted, `Long.MAX_VALUE` is muted until unmuted. */
    @ColumnInfo(name = "muted_until")
    val mutedUntil: Long? = null,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,

    @ColumnInfo(name = "type")
    val type: String, // ConversationType enum as string

    // ConversationStatus enum as string, default to ACTIVE for existing conversations
    @ColumnInfo(name = "status")
    val status: String = "ACTIVE",

    /**
     * Directory id of the organisation behind a WHISTLE conversation, null for every other type.
     *
     * Kept alongside the participants because the organisation's DID is rebound from the public
     * opener DID to a per-thread DID when the whistle is accepted, and the directory id is the
     * only stable handle left afterwards.
     */
    @ColumnInfo(name = "org_id")
    val orgId: String? = null,

    /**
     * Absolute logo URL on the mediator origin for a WHISTLE conversation, null otherwise.
     *
     * Direct and group avatars are generated locally and stored elsewhere; only organisations
     * have an image that is fetched, and it is only ever fetched from the mediator host.
     */
    @ColumnInfo(name = "logo_url")
    val logoUrl: String? = null,

    /** The chat's disappearing-messages setting in seconds; 0 is off. */
    @ColumnInfo(name = "disappear_secs", defaultValue = "0")
    val disappearSecs: Int = 0,

    /** The setting's revision: 0 until anyone sets it, then the highest adopted. */
    @ColumnInfo(name = "disappear_rev", defaultValue = "0")
    val disappearRev: Long = 0,

    /** The revision of the name a peer or a group's creator set: a direct chat's peer name, a group's name. 0 until one arrives or is set. */
    @ColumnInfo(name = "name_rev", defaultValue = "0")
    val nameRev: Long = 0,

    /** The revision of the picture a peer or a group's creator set, which [ConversationAvatarEntity] holds. 0 until one arrives or is set. */
    @ColumnInfo(name = "avatar_rev", defaultValue = "0")
    val avatarRev: Long = 0,

    /** Whether [ConversationAvatarEntity] holds a picture for this chat. */
    @ColumnInfo(name = "has_avatar", defaultValue = "0")
    val hasAvatar: Boolean = false,

    /** Whether our own picture goes to the peer of this direct chat. On until the user turns it off for this contact. */
    @ColumnInfo(name = "share_avatar", defaultValue = "1")
    val shareAvatar: Boolean = true,

    /** How this contact was verified (`VerifiedVia`), or null while it is not. Never shown as text. */
    @ColumnInfo(name = "verified_via")
    val verifiedVia: String? = null,

    @ColumnInfo(name = "verified_at")
    val verifiedAt: Long? = null,

    /**
     * How the scanner's PENDING row got its code (`ScanIntake`), kept until
     * the row goes ACTIVE or is removed. Written and read by targeted statements only.
     */
    @ColumnInfo(name = "scan_intake")
    val scanIntake: String? = null,

    /** The nonce of the code the scanner read, kept with [scanIntake] and cleared with it. */
    @ColumnInfo(name = "scan_nonce")
    val scanNonce: String? = null,

    /**
     * The 32-byte secret only the two ends of this direct chat hold, in unpadded base64url: the key
     * of the recognition tags ([com.nyx.nyxchat.domain.control.ContactFingerprint.knownTag]). Null for a
     * chat without one, which is never tagged and never recognised. It goes with the row; never shown, never logged.
     */
    @ColumnInfo(name = "pair_secret")
    val pairSecret: String? = null,

    /**
     * The conversation is hidden: every list, search and count leaves it out until the secret code
     * reveals the hidden list. Its routing, ratchet and wire behaviour are unchanged. The default
     * lets an archive made before the column existed import with the chat visible.
     */
    @ColumnInfo(name = "is_hidden", defaultValue = "0")
    val isHidden: Boolean = false,

    /** The user marked the conversation unread by hand: the list shows a dot and the badge counts it as one. */
    @ColumnInfo(name = "marked_unread", defaultValue = "0")
    val markedUnread: Boolean = false,

    /** An unread message mentions us: the list row shows an `@` until the unread count is back to zero. */
    @ColumnInfo(name = "unread_mention", defaultValue = "0")
    val unreadMention: Boolean = false,

    /** Unused: nothing reads or writes it. The column is dropped at the next schema bump. */
    @ColumnInfo(name = "mention_alerted", defaultValue = "0")
    val mentionAlerted: Boolean = false,

    /** The user blocked this contact: what it sends is dropped after it is unpacked, and it cannot call. */
    @ColumnInfo(name = "blocked", defaultValue = "0")
    val blocked: Boolean = false,

    /** The conversation was moved to the archive: the main list, its unread total and the share targets leave it out. */
    @ColumnInfo(name = "is_archived", defaultValue = "0")
    val isArchived: Boolean = false,

    /** The text left in the composer, with the message it replies to and when it was last saved; null when there is none. */
    @ColumnInfo(name = "draft_text")
    val draftText: String? = null,

    @ColumnInfo(name = "draft_reply_to_id")
    val draftReplyToId: String? = null,

    @ColumnInfo(name = "draft_at")
    val draftAt: Long? = null,
) {
    // The nonce is a bearer secret of an invite and the participants are DIDs and names
    override fun toString(): String = "ConversationEntity(type=$type, status=$status)"
}
