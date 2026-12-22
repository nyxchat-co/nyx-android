package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * An incoming connection INVITE the user has not yet accepted or ignored.
 *
 * The INVITE handler writes the row and is then done, so the frame is ACKed and the prompt no
 * longer lives only in the memory of the modal that showed it: the accept modal reads this table
 * after the PIN until the user answers (`GlobalModalManager`). An accept or an ignore deletes the
 * row, and a row older than `AppConstants.Invite.PENDING_CONNECTION_TTL_MS` is dropped, since the
 * pending connection its nonce matched has expired by then.
 *
 * The key is the nonce together with the sender: two scans of one QR code share the nonce and come
 * from two DIDs, and are two invitations.
 *
 * @property inviteId the nonce of the QR code the INVITE answers
 * @property senderDid the scanner's pairwise DID, the one the new conversation is bound to
 * @property receiverDid our pairwise DID the INVITE was addressed to
 * @property receivedAt when the row was written (epoch ms)
 */
@Entity(
    tableName = "pending_invitations",
    primaryKeys = ["invite_id", "sender_did"],
)
data class PendingInvitationEntity(
    @ColumnInfo(name = "invite_id")
    val inviteId: String,

    @ColumnInfo(name = "sender_did")
    val senderDid: String,

    @ColumnInfo(name = "sender_name")
    val senderName: String,

    @ColumnInfo(name = "receiver_did")
    val receiverDid: String,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    /** No nonce, DID or name: a log line or a failed assertion must not print them. */
    override fun toString(): String = "PendingInvitationEntity(receivedAt=$receivedAt)"
}
