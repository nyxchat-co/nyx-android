package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey

/**
 * Where one recipient's copy of one of our group messages stands (`docs/protocols/groups.md`, "Reliability"), added in
 * v11.
 *
 * The group fan-out writes a row per recipient in `SENDING` before its first copy leaves, and moves
 * each one by compare-and-set: to `SENT` or `FAILED` by the send result, to `DELIVERED` by that
 * recipient's `delivered` receipt. The outbox replays a `SENT` or `DELIVERED` message to its
 * `FAILED` recipients who are still members, under the same id. A copy the mediator answers `gone` ends in `GONE`, which no replay claims.
 *
 * A message sent before v11 has no rows, and neither does a direct or whistle message. The rows go
 * with their message by the foreign key.
 *
 * Composite primary key (messageId, recipientDid). Its `message_id` prefix serves every query by
 * message, and no query looks a row up by recipient alone, so the table needs no extra index.
 */
@Entity(
    tableName = "message_recipients",
    primaryKeys = ["message_id", "recipient_did"],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MessageRecipientEntity(
    @ColumnInfo(name = "message_id")
    val messageId: String,

    // The recipient's group DID, the value `group_members.group_did` holds
    @ColumnInfo(name = "recipient_did")
    val recipientDid: String,

    // A MessageRecipientStatus name
    @ColumnInfo(name = "status")
    val status: String,

    // When the row last moved, in epoch millis
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,

    // When the copy last left this device (it moved to SENT, or was found DELIVERED first), in epoch millis
    @ColumnInfo(name = "sent_at")
    val sentAt: Long? = null,
)

/** The status of one recipient's copy of a group message ([MessageRecipientEntity.status]). */
enum class MessageRecipientStatus {
    /** The copy is being packed or written by the attempt that holds the row. */
    SENDING,

    /** The socket took the copy. */
    SENT,

    /** The copy did not leave: it failed to pack, the socket refused it, or the attempt ended first. */
    FAILED,

    /** The recipient's `delivered` receipt named the message. */
    DELIVERED,

    /**
     * No Olm session with the recipient yet: the copy waits, it
     * is not failed and spends no retry. It moves to `FAILED` when the session exists, which hands
     * it to the replay to failed recipients, and the stale sweep never touches it.
     */
    AWAITING_SESSION,

    /**
     * The mediator answered `gone` to the copy: the member's account is closed, and no DID of theirs routes. The row is
     * final: no replay claims it, and it never keeps a message in the outbox. The member stays in the group.
     */
    GONE,
}
