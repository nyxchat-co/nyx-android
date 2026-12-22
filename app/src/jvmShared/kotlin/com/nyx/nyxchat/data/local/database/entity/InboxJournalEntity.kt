package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One inbound frame the app has taken in, from the moment it is unpacked until its handlers have
 * run and its delivery is ACKed: the inbound journal.
 *
 * The journal is the only record that a frame was seen, and the replacement of the old
 * `processed_messages` dedupe. A row is written in the same transaction that decides the frame is
 * new, with the unpacked document the handlers read in [payload], so a process that dies after
 * the commit still has what it needs to run the handlers again at the next session start. The
 * ACK follows the handlers, never the row.
 *
 * A frame of type `navia-ratchet/1.0/msg` is decrypted in
 * the transaction that inserts its row ([com.nyx.nyxchat.data.ratchet.RatchetService.receive]): the
 * session blob, the pinned peer key and the row commit together, the row is keyed by the inner
 * message's id, and [payload] is the inner message's handler document. A frame whose digest is
 * here is never decrypted again.
 *
 * Two keys, both unique:
 *  - [frameDigest], the primary key: the SHA-256 of the frame as the mediator stored it (the JWE
 *    before the unpack, without the `delivery_id` the mediator mints per delivery), so every
 *    delivery of one stored frame lands on one row;
 *  - ([senderDid], [messageId]): the sender is part of the key, so a member of a group who knows
 *    another sender's in-flight id cannot make that sender's message a duplicate, and a sender
 *    that packs the same message again (a retry re-encrypts, so its digest is new) lands on the
 *    row of the first.
 *
 * Only a message whose sender Navia proved is journaled; every handler that acts on `from` drops
 * the others, so a row for them would record nothing.
 *
 * @property payload the document the handlers read; null once the row is [InboxState.DONE] or
 *   [InboxState.DEAD], so no plaintext outlives its processing
 * @property attempts how many runs of the handlers this row has had: a run is counted when it
 *   starts, and given back when the session closed under it, so a run that never returns stays counted
 * @property receivedAt when the row was written (epoch ms); [InboxState.DONE] and
 *   [InboxState.DEAD] rows are pruned [com.nyx.nyxchat.constants.AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS]
 *   after it
 */
@Entity(
    tableName = "inbox_journal",
    indices = [
        Index(value = ["sender_did", "message_id"], unique = true),
        Index(value = ["state", "received_at"]),
    ],
)
data class InboxJournalEntity(
    @PrimaryKey
    @ColumnInfo(name = "frame_digest")
    val frameDigest: String,

    @ColumnInfo(name = "sender_did")
    val senderDid: String,

    @ColumnInfo(name = "message_id")
    val messageId: String,

    @ColumnInfo(name = "payload")
    val payload: String?,

    @ColumnInfo(name = "state")
    val state: String,

    @ColumnInfo(name = "attempts")
    val attempts: Int = 0,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    /** No digest, DID, id or payload: a log line or a failed assertion must not print them. */
    override fun toString(): String = "InboxJournalEntity(state=$state, attempts=$attempts, hasPayload=${payload != null})"
}

/** Where a journal row stands; stored by name in `inbox_journal.state`. */
enum class InboxState {
    /** Written, handlers not yet run to the end; the row is replayed at the next session start. */
    PENDING,

    /** The handlers ran to the end; the row keeps only its keys. */
    DONE,

    /** The handlers failed [com.nyx.nyxchat.constants.AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS] times; the frame is given up on. */
    DEAD,
}
