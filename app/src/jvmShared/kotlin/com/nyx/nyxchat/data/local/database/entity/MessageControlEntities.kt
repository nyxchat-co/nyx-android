package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * One reactor's reaction to one message: at most one row per (message, reactor). A removal keeps
 * the row with a null [emoji], so an older add that arrives later cannot bring the reaction back;
 * [at] is the reactor's counter and decides which of two frames is newer. The row goes with its
 * message (the foreign key cascades) and with every path that deletes the message.
 */
@Entity(
    tableName = "message_reactions",
    primaryKeys = ["message_id", "reactor_did"],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MessageReactionEntity(
    @ColumnInfo(name = "message_id")
    val messageId: String,

    // The DID the reaction came from in the chat: the proven sender of the frame
    @ColumnInfo(name = "reactor_did")
    val reactorDid: String,

    @ColumnInfo(name = "emoji")
    val emoji: String?,

    @ColumnInfo(name = "at")
    val at: Long,
) {
    override fun toString(): String = "MessageReactionEntity(removal=${emoji == null})"
}

/**
 * A reaction or an edit that arrived before the message it names. It waits here and is applied, and
 * removed, in the transaction that stores the message; a tombstone for the target drops it instead.
 * One row per (target, kind, actor), kept at its newest [at]. [payload] is the frame body as it
 * arrived, read again by the same codec when the row is applied. Rows older than 31 days are pruned,
 * and a conversation holds at most 200 per actor, the oldest dropped first.
 *
 * Never exported: it is a cache of frames in flight.
 */
@Entity(
    tableName = "message_pending_ops",
    primaryKeys = ["target_sender_did", "target_wire_id", "kind", "actor_did"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["conversation_id", "actor_did", "received_at"]),
        Index(value = ["received_at"]),
    ],
)
data class MessagePendingOpEntity(
    @ColumnInfo(name = "target_sender_did")
    val targetSenderDid: String,

    @ColumnInfo(name = "target_wire_id")
    val targetWireId: String,

    // PendingOpKind as a string
    @ColumnInfo(name = "kind")
    val kind: String,

    // The proven sender of the frame
    @ColumnInfo(name = "actor_did")
    val actorDid: String,

    // The conversation the frame's sender resolved to: the op only ever applies to a target in it
    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "payload")
    val payload: String,

    @ColumnInfo(name = "at")
    val at: Long,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    override fun toString(): String = "MessagePendingOpEntity(kind=$kind)"
}

/** What a parked op does when its target arrives. */
enum class PendingOpKind { REACTION, EDIT, PIN }

/**
 * A frame this device owes a recipient about a message: "recipient R is owed the current state of
 * target T". The row is a dirty flag, not a frame: the flusher builds the frame from the message's
 * current rows when it sends, and removes the row once the mediator accepted the frame, only if
 * [queuedAt] is still the value it read, so a change queued meanwhile stays owed.
 *
 * [kind] says which state (a delete, an edit, a reaction, the chat timer, a contact confirmation, our
 * name or a group's name);
 * [targetSenderDid] and [targetWireId] name the message, and are empty for a kind with none.
 * [payload] is used by the contact confirmation, for its proof, by the merge and by a group call's start, for its body.
 * [removal] is used by a `devices` row, and says whether it tells of a removed linked device ([RemovalTelling]).
 */
@Entity(
    tableName = "message_control_outbox",
    primaryKeys = ["kind", "conversation_id", "target_sender_did", "target_wire_id", "recipient_did"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["conversation_id"])],
)
data class MessageControlOutboxEntity(
    // ControlOutboxKind as a string
    @ColumnInfo(name = "kind")
    val kind: String,

    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "target_sender_did")
    val targetSenderDid: String,

    @ColumnInfo(name = "target_wire_id")
    val targetWireId: String,

    @ColumnInfo(name = "recipient_did")
    val recipientDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,

    @ColumnInfo(name = "payload")
    val payload: String? = null,

    @ColumnInfo(name = "removal", defaultValue = "0")
    val removal: Int = RemovalTelling.NONE,
) {
    override fun toString(): String = "MessageControlOutboxEntity(kind=$kind)"
}

/** What [MessageControlOutboxEntity.removal] holds, the higher winning when a row is queued again. */
object RemovalTelling {
    const val NONE = 0

    /** The list dropped a removed device, and goes like any list: behind the next frame to its recipient. */
    const val QUIET = 1

    /** The person said the removed device was lost or stolen: the row goes at once, also after a restart. */
    const val AT_ONCE = 2
}

/** The state a [MessageControlOutboxEntity] row owes. */
enum class ControlOutboxKind { DELETE, EDIT, REACTION, PIN, TIMER, CONFIRM, MERGE, PROFILE_NAME, GROUP_NAME, PROFILE_AVATAR, GROUP_AVATAR, GCALL_START, GCALL_END, GCALL_RING_KEY, DEVICES, SPARE, COPY }

/**
 * A message this device deleted or let expire, by the DID it travelled under and the id its sender
 * gave it. A chat message or descriptor with that pair is never stored, and no edit or reaction
 * applies to it, so a resend after a ratchet reset cannot bring it back. Past [purgeAt] (a received
 * message's resend window has closed by then) the row no longer gates anything and a sweep removes
 * it; null never expires.
 */
@Entity(
    tableName = "message_tombstones",
    primaryKeys = ["sender_did", "message_id"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["conversation_id"]), Index(value = ["purge_at"])],
)
data class MessageTombstoneEntity(
    @ColumnInfo(name = "sender_did")
    val senderDid: String,

    @ColumnInfo(name = "message_id")
    val messageId: String,

    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    @ColumnInfo(name = "purge_at")
    val purgeAt: Long? = null,
) {
    override fun toString(): String = "MessageTombstoneEntity(purges=${purgeAt != null})"
}
