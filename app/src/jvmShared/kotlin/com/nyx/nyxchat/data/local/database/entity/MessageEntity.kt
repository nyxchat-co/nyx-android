package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing a message in the encrypted local database.
 *
 * This entity stores decrypted message content for fast local access while
 * maintaining referential integrity with conversations. The database itself
 * is encrypted using SQLCipher for security.
 *
 * Foreign key constraint ensures messages belong to existing conversations
 * and cascade delete when conversations are removed.
 *
 * `id` is a key of this device only: the child tables (`attachments`, `message_recipients`,
 * `link_preview_thumbs`) hang off it, and it is never compared with an id read from a frame. The
 * message's identity is the pair (`wire_sender_id`, `wire_id`): the DID the message travelled under
 * and the DIDComm id its sender gave it, which is unique per sender and not across senders, since
 * two members of a group may send the same id. Our own rows have `wire_id` equal to `id`; an inbound
 * row has a random local `id` and the frame's id in `wire_id`.
 *
 * `sender_id` is who the message is attributed to on this device (ours or a peer's), and it can be
 * rewritten: when we join a group again, our messages from before the leave move to the new group
 * DID. `wire_sender_id` is rewritten only when the sender itself moves to a new DID: a whistle's
 * organisation moving its thread (`docs/protocols/whistles.md`, "Handshake messages") files what it wrote under the new one
 * ([com.nyx.nyxchat.data.local.database.dao.MessageDao.reassignWireSender]), as it will send a resend
 * of it from there. A group rejoin leaves it alone, because peers still hold those messages under the
 * DID they were sent from, and a quote or a delete from a peer names that one.
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["conversation_id"]),
        Index(value = ["conversation_id", "timestamp", "id"]),
        Index(value = ["timestamp"]),
        Index(value = ["sender_id"]),
        Index(value = ["wire_sender_id", "wire_id"], unique = true),
        Index(value = ["status"]),
        Index(value = ["expires_at"]),
        Index(value = ["status", "scheduled_at"]),
    ],
)
data class MessageEntity(
    @PrimaryKey
    val id: String,

    // The DIDComm id this message travels under, unique per wire_sender_id. No default: every row
    // writer has to say it.
    @ColumnInfo(name = "wire_id")
    val wireId: String,

    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "sender_id")
    val senderId: String,

    @ColumnInfo(name = "content")
    val content: String,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,

    @ColumnInfo(name = "status")
    val status: String, // MessageStatus enum as string

    @ColumnInfo(name = "type")
    val type: String, // MessageType enum as string

    @ColumnInfo(name = "attachment_references")
    val attachmentReferences: String? = null, // JSON array of attachment reference IDs

    @ColumnInfo(name = "reply_to_message_id")
    val replyToMessageId: String? = null,

    // The reply_to JSON a reply carried (id, from, kind, snippet), kept so the quote survives the
    // original being gone; reply_to_message_id mirrors its id for lookups.
    @ColumnInfo(name = "reply_quote")
    val replyQuote: String? = null,

    // The link preview a message carries (url, title, description, whether it has a thumbnail) as
    // JSON; null for a message with none. The thumbnail itself lives in link_preview_thumbs, so a
    // list query never loads the picture.
    @ColumnInfo(name = "link_preview")
    val linkPreview: String? = null,

    // The validated `mentions` array of a group message (start, len, did) as JSON; null for none
    @ColumnInfo(name = "mentions")
    val mentions: String? = null,

    // The DID the message travelled under; see the class comment. Equal to sender_id when the row
    // is written, and sender_id alone moves afterwards, except when a whistle's organisation moves its
    // thread to a new DID.
    @ColumnInfo(name = "wire_sender_id")
    val wireSenderId: String = senderId,

    // The lifetime in seconds this message carries (its own `timer`), or null for none. The clock
    // starts when expires_at is set: at SENT for our own message, at the chat being read for a received one.
    @ColumnInfo(name = "ttl_secs")
    val ttlSecs: Int? = null,

    // When the message goes, epoch millis; null while its clock has not started
    @ColumnInfo(name = "expires_at")
    val expiresAt: Long? = null,

    // A view-once message: one image or video that opens once. Never exported.
    @ColumnInfo(name = "view_once", defaultValue = "0")
    val viewOnce: Boolean = false,

    // When a view-once message was opened, epoch millis; set before the item is decrypted, once
    @ColumnInfo(name = "viewed_at")
    val viewedAt: Long? = null,

    // The author's counter of the last edit applied, which orders edits and says the row was edited
    @ColumnInfo(name = "edited_at")
    val editedAt: Long? = null,

    // Unused and never written: a deleted message leaves no row. Kept so the schema stays at version 24 until the next squash
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long? = null,

    // When a SCHEDULED message is to be sent, epoch millis; null for every other message. The
    // send clears it in the same statement that moves the row to SENDING, so it is set only while
    // the row waits on this device, or after a failure before its time (FAILED with a time is out of
    // the outbox, and the user's Retry clears it).
    @ColumnInfo(name = "scheduled_at")
    val scheduledAt: Long? = null,

    // The counter of the last pin frame applied to this message, kept after an unpin so an older
    // frame cannot bring the pin back; null while it never had one
    @ColumnInfo(name = "pinned_at")
    val pinnedAt: Long? = null,

    // When the pin ends, epoch millis, 0 for forever; null while the message is not pinned
    @ColumnInfo(name = "pinned_until")
    val pinnedUntil: Long? = null,

    // The DID in the chat behind the last pin frame, ours or a peer's, kept after an unpin: it breaks a tie on an equal counter
    @ColumnInfo(name = "pinned_by")
    val pinnedBy: String? = null,

    // When a note of the Note to self chat reminds its owner, epoch millis (the first time of a repeating one); null for none. Carried by a backup
    @ColumnInfo(name = "remind_at")
    val remindAt: Long? = null,

    // How the reminder repeats: none, daily, weekly or monthly
    @ColumnInfo(name = "repeat", defaultValue = "'none'")
    val repeat: String = "none",

    // When the row last left this device, in epoch millis: its mediator ACK. A resend after a peer's
    // restore compares have_until with it, not with the compose time in [timestamp]. Null until sent.
    @ColumnInfo(name = "sent_at")
    val sentAt: Long? = null,

    // A message our other device sent, which a `sync sent` item filed here. That device holds its session
    // with the peer, so it resends the message after the peer restored (protocol 7.5), never this one
    @ColumnInfo(name = "from_sync", defaultValue = "0")
    val fromSync: Boolean = false,
)
