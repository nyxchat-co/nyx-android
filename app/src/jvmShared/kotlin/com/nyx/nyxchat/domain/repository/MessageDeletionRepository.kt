package com.nyx.nyxchat.domain.repository

/** What [MessageDeletionRepository.applyDelete] did with the ids of one `message-delete` frame. */
data class RemoteDeleteResult(
    /** Messages of the author that were stored and are now erased. */
    val erased: Int,
    /** Ids with no stored message: each now has a tombstone, so the message is not stored if it arrives later. */
    val tombstoned: Int,
)

/** What [MessageDeletionRepository.deleteForMe] did. */
data class DeleteForMeResult(
    /** Messages that were removed from this device. */
    val removed: Int,
    /** Messages that stay: a whistle source's item whose blob is still owed a delete on the mediator, as a clear keeps it. */
    val kept: Int,
)

/**
 * Deleting messages (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): what a `message-delete` frame does here,
 * and the two things the user can do to a message of a chat.
 *
 * Nothing here promises the message is gone anywhere else. "For everyone" is a request that the
 * other apps of the chat may ignore, a copy may have been saved, and a member who left keeps theirs.
 */
interface MessageDeletionRepository {
    /** Whether a change of ours to a message or the chat of [conversationId] is still queued to be told. */
    suspend fun hasQueuedControls(conversationId: String): Boolean = false


    /**
     * Applies a `message-delete` frame whose proven sender is [authorDid], resolved to
     * [conversationId], a direct or group conversation, for [wireIds] (the ids the author gave the
     * messages). One transaction for the whole frame. A message stored under (author, id) in this
     * conversation, and not a system line, is removed without a trace: its row, items, reactions,
     * parked ops and control-outbox rows go, the quotes of it lose their snippet, and a tombstone of
     * its id is written. An id that is not stored writes a tombstone. A message of another
     * conversation changes nothing, and a replay is a no-op. After the commit the item
     * files are deleted and the decrypted caches emptied.
     *
     * A database failure throws, so the inbound journal keeps the frame and runs it again.
     */
    suspend fun applyDelete(conversationId: String, authorDid: String, wireIds: List<String>): RemoteDeleteResult

    /**
     * Removes [messageIds] of [conversationId] from this device only: each row goes, with its
     * items, files and reactions, the quotes of it lose their snippet, and a received message
     * leaves a tombstone so a resend cannot bring it back. Nothing is sent, and the delete requests
     * already owed to the peers for a message of ours stay owed. A message of ours still being sent
     * is cancelled first. A system line is never removed here. A message with an item of a whistle
     * source's whose blob is still owed a delete on the mediator stays, since its row carries that
     * debt.
     *
     * @return how many messages were removed and how many were kept
     */
    suspend fun deleteForMe(conversationId: String, messageIds: List<String>): DeleteForMeResult

    /**
     * Asks the other side of [conversationId] to remove [messageIds], and removes them here
     * without a trace. It is all or nothing: nothing happens, and 0
     * is returned, unless every id is a message of ours under our current DID in the chat, not a
     * system line, and the chat is an active direct or group conversation. In one
     * transaction the rows are removed and one DELETE row per message and recipient joins the control
     * outbox; after the commit the packed copy, the local files and, when connected, the uploaded
     * blobs go. Sending is [ControlOutboxRepository.flush]'s job.
     *
     * @return how many messages were deleted
     */
    suspend fun deleteForEveryone(conversationId: String, messageIds: List<String>): Int

    /**
     * Erases every message stored in [conversationId] under [authorDid], as a `message-delete`
     * frame naming all of them would: for a member of a group who left with `"erase": true`. The
     * author's DID is dead after the leave, so the tombstones this writes cost nothing.
     */
    suspend fun applyDeleteAllFrom(conversationId: String, authorDid: String): RemoteDeleteResult

    /**
     * What a conversation that is about to be deleted leaves outside its own rows: the blobs of
     * our own messages on the mediator, and whether a notification may still announce an unread
     * message. Read before the rows go.
     */
    suspend fun leftoversOf(conversationId: String): ConversationLeftovers

    /**
     * Asks the mediator to drop [leftovers]' blobs, best effort and bounded: what stays expires with
     * the mediator's retention. With [withdrawNotifications] a notification that announced an unread
     * message of the deleted conversation is taken back. Called after the delete commits, except for a
     * whistle thread, whose blobs go on its own lane and so before its link ends.
     */
    suspend fun clearLeftovers(conversationId: String, leftovers: ConversationLeftovers, withdrawNotifications: Boolean = false)
}

/** See [MessageDeletionRepository.leftoversOf]. Ids stay out of [toString]. */
class ConversationLeftovers(val blobIds: List<String>, val hadUnread: Boolean, val lane: BlobsOf = BlobsOf.Unknown) {
    override fun toString(): String = "ConversationLeftovers(blobs=${blobIds.size}, hadUnread=$hadUnread)"
}

/**
 * Which account may be asked to delete the blobs of a conversation that is gone. It is read while the chat's row stands,
 * since the row is what says where the chat runs.
 */
sealed interface BlobsOf {
    data object MainAccount : BlobsOf

    /** A whistle thread's, deleted before its row goes, by the thread's own account. */
    data object WhistleThread : BlobsOf

    /** The mailbox [did] the chat ran on. */
    class Mailbox(val did: String) : BlobsOf {
        override fun toString(): String = "Mailbox"
    }

    /** Nobody can say any more: nothing is asked, and the blobs expire. */
    data object Unknown : BlobsOf
}
