package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.model.SearchableMessage
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for message-related operations using domain models
 */
interface MessageRepository {
    /**
     * Get all conversations for the current user that are not hidden, pinned first and then the
     * most recent first. Every list, search and share target reads this one.
     */
    fun getConversations(): Flow<List<Conversation>>

    /**
     * The same stream with the hidden conversations in it. Only the readers that must still find a
     * hidden conversation use it: the chat screen, and the whistle close at a transfer.
     */
    fun getConversationsIncludingHidden(): Flow<List<Conversation>>

    /** The hidden conversations of any type, pinned first and then the most recent first. */
    fun getHiddenConversations(): Flow<List<Conversation>>

    /**
     * The newest messages of a conversation, as many as [limit] allows, oldest first.
     *
     * Each new value of [limit] replaces the query, so growing it loads older messages. The flow
     * emits again on every change inside the window, attachment progress included.
     */
    fun getMessageWindow(conversationId: String, limit: Flow<Int>): Flow<MessageWindow>

    /** The message of [conversationId] that holds the attachment item [attachmentId], whatever its age; null when there is none. */
    fun getMessageHoldingAttachment(conversationId: String, attachmentId: String): Flow<Message?>

    /**
     * One page of the text a search can match, oldest first, after the message at
     * ([afterTimestamp], [afterId]); system notices excluded.
     */
    suspend fun getSearchablePage(conversationId: String, afterTimestamp: Long, afterId: String, limit: Int): List<SearchableMessage>

    /**
     * Which of the messages [refs] name are in the conversation, each with its local id. A quote
     * names its original by sender and wire id, since two senders may hold the same wire id; a
     * [MessageRef] with no match is absent from the result.
     */
    suspend fun resolveQuoted(conversationId: String, refs: Collection<MessageRef>): Map<MessageRef, String>

    /**
     * How many messages of the conversation are newer than [messageId], or null when the
     * conversation holds no such message (deleted since it was quoted).
     */
    suspend fun positionOf(conversationId: String, messageId: String): Int?

    /** The local id of the oldest message from someone else that is not read yet, or null when all are read. [currentUserDid] is our DID in this conversation. */
    suspend fun firstUnreadId(conversationId: String, currentUserDid: String): String?

    /**
     * Get a single message by its local id ([Message.id]). Never with an id read from a frame: that
     * is [findMessage].
     */
    suspend fun getMessage(messageId: String): Message?

    /**
     * The message that travelled under [senderDid] with the DIDComm id [wireId] ([Message.wireSenderId]),
     * or null when there is none. The way every id read from a frame is resolved: [senderDid] is
     * the proven `from` for a peer's message, and our DID in the conversation for a message of ours
     * that a receipt names.
     */
    suspend fun findMessage(senderDid: String, wireId: String): Message?

    /**
     * Send a new message
     *
     * A message of the note-to-self conversation is stored `SENT` and goes no further: nothing is
     * packed, no socket is touched and no outbox row is written.
     */
    suspend fun sendMessage(message: Message): Message

    /**
     * Stores each of [messages], new messages of ours, as [sendMessage] would, all in one transaction, and sends none:
     * [sendStored] does, one at a time. A text that goes to several chats is written for every chat before it leaves
     * for the first, so a closed or locked app loses none: a row left `SENDING` is settled and sent again as any other.
     *
     * @return the messages as stored, in the order given
     */
    suspend fun storeForSending(messages: List<Message>): List<Message>

    /**
     * The first send of a message [storeForSending] wrote, as [sendMessage] sends one. One that is no longer
     * `SENDING`, a note to self among them, is left as it is.
     *
     * @return the message with the status it ended in, or null when it is gone
     */
    suspend fun sendStored(messageId: String): Message?

    /**
     * Persist a message that arrived from a peer and surface it in its conversation.
     *
     * Three writes, in this order and each its own statement: the message row, the conversation
     * timestamp (set to [Message.timestamp]), and the unread count, incremented in one UPDATE so a
     * concurrent reset from the chat screen cannot be overwritten by a read-then-write.
     *
     * The row is inserted, never upserted, in the one transaction that finds out whether the
     * message is stored already: a message with the same sender and [Message.wireId] is a replay,
     * and the timestamp and unread bump would otherwise resurface a conversation the user already
     * read. The caller builds the row with a local [Message.id] of its own and the frame's id as
     * [Message.wireId].
     *
     * @return what came of it: [IncomingStore.REPLAY] with nothing written when its sender's
     *   message with that wire id was already stored or has a tombstone, and otherwise [IncomingStore.STORED].
     */
    suspend fun saveIncomingMessage(message: Message): IncomingStore

    /**
     * [saveIncomingMessage] for a message that carried a `timer`: in the same transaction the
     * timer is adopted as the chat's disappearing-messages setting when it supersedes the stored
     * one (with its system line), so the setting and the message that taught it are never apart.
     * The message's own lifetime is [Message.ttlSecs], which the caller sets.
     *
     * @return as [saveIncomingMessage]
     */
    suspend fun saveIncomingMessage(message: Message, timer: ChatTimer): IncomingStore

    /**
     * [saveIncomingMessage] for a message our own other device sent (`sync`, protocol 7.7): the
     * same row, parked ops and [timer], but the unread count and the mention mark stay as they are.
     * A disappearing timer runs from [sentAt], when it left that device, and from now where that is not known.
     */
    suspend fun saveSentCopy(message: Message, timer: ChatTimer?, sentAt: Long?): IncomingStore

    /**
     * Whether a message from [senderDid] with the wire id [wireId] was deleted or expired here and
     * its tombstone still gates, so it is never stored again.
     */
    suspend fun isTombstoned(senderDid: String, wireId: String): Boolean

    /**
     * Re-send a message that is already stored locally, keeping its id and timestamp.
     *
     * The message goes back to `SENDING` and settles exactly as a first send would: `SENT` or
     * `FAILED`, or `DELIVERED` when the recipient's receipt arrives before the send path settles
     * (see [markDelivered]). Reusing the id matters: the recipient files a message under the id in the envelope,
     * so a resend with a fresh id would arrive as a duplicate conversation entry.
     *
     * Only a `FAILED` message is replayed. The move back to `SENDING` is a compare-and-set from
     * `FAILED`, so a message in any other status comes back exactly as stored and nothing is sent.
     * That includes a direct or whistle message whose receipt claimed the row first: it comes
     * back `DELIVERED` and stays off the wire (see [markDelivered]).
     *
     * The one exception to the id is an attachment message whose uploaded blob is past its replay
     * window (`docs/protocols/attachments.md`, "Lifetimes"): a new message, with a new id, new items, a new upload and a
     * new key, takes its place and is returned, and the old message is gone, so a second call for
     * it finds nothing and sends nothing.
     *
     * @return the message with its new status (or its stored status when it was not `FAILED`),
     *   the new message in its place past its replay window, or null when no message with that id
     *   exists.
     *
     * A replay carries the time the message was written, and the receiver files it there; the
     * user's Retry ([byUser]) does not, so a message retried days later lands where it is seen.
     */
    suspend fun resendMessage(messageId: String, byUser: Boolean = false): Message?

    /**
     * Sends the messages a whistle queued while it was `PENDING`, now that its accept has bound
     * the thread DID (`docs/protocols/whistles.md`, "Handshake messages"): the conversation's own messages in `SENDING`
     * or `FAILED`, oldest first, each one the way [resendMessage] sends it, so the first message
     * (stored `SENDING` when the whistle opened) goes out before anything typed afterwards.
     *
     * A row another attempt is already sending is skipped, and a conversation that is not an
     * active whistle sends nothing.
     *
     * [includeFailed] false leaves the `FAILED` rows alone: the flush a whistle's link runs each time it
     * authenticates sends the `SENDING` ones, and a refused row is not sent again on every poll.
     */
    suspend fun flushWhistleQueue(conversationId: String, includeFailed: Boolean = true)

    /**
     * Sends the messages a group held `SENDING` while none of its invitees had joined, oldest first,
     * now that one has: each the way [resendMessage] sends it, to the members it was written for.
     * Never throws.
     */
    suspend fun flushGroupQueue(groupId: String)

    /**
     * Sends the messages of ours that [conversationId] holds in `SENDING` from the mailbox [ourDid], oldest
     * first: the flush a mailbox link runs each time it authenticates, for what was written while it was down.
     * `FAILED` rows are the outbox's and the user's, not the link's. A row another attempt is sending is skipped.
     */
    suspend fun flushMailboxQueue(conversationId: String, ourDid: String)

    /**
     * Sends what waited for an Olm session with [peerDid] now that [ourDid] has one: the direct and whistle messages of ours left in
     * `SENDING` or `FAILED`, oldest first, and the group copies whose recipient row is
     * `AWAITING_SESSION`, which move to `FAILED` and go out through the replay to failed
     * recipients. A row another attempt is sending is skipped.
     */
    suspend fun flushAwaitingSession(ourDid: String, peerDid: String)

    /**
     * Sends again the messages [peerDid] may have lost when its sessions were lost or its device
     * restored: those of ours to it newer than [haveUntil] (what it says it still holds, epoch ms),
     * or, when it names none, those it has not confirmed. At most
     * [com.nyx.nyxchat.constants.AppConstants.Ratchet.MAX_RESEND_PER_PEER] of the last 30 days,
     * under their original ids, so a peer that has one drops the duplicate.
     */
    suspend fun resendUndelivered(ourDid: String, peerDid: String, haveUntil: Long?)

    /**
     * The (our DID, peer DID) pairs something waits on for a session: a group copy in
     * `AWAITING_SESSION`, and a direct or whistle message of ours left in `SENDING`. A pair is listed
     * whether or not the session exists now; what a connect sweeps is the listed pairs that have one
     * ([flushAwaitingSession]).
     */
    suspend fun pairsAwaitingSession(): List<Pair<String, String>>

    /**
     * Re-send a group message that reached somebody, `SENT` or `DELIVERED`, to its recipients whose
     * copy failed and who are members of the group now (`docs/protocols/groups.md`, "Reliability"), keeping its id.
     *
     * The message's own status never moves back: it stays `SENT` or `DELIVERED`, and only those
     * recipients' copies go out again. A recipient who left the group since is not sent it, and
     * a recipient who already holds it drops the duplicate by its id. A message sent before
     * per-recipient delivery was tracked has no failed recipients on record and sends nothing.
     *
     * @return true when every such recipient's copy was ACKed by the mediator, false when one is
     *   still owed, null when there was nothing to resend: no such message, not a group message in
     *   `SENT` or `DELIVERED`, a closed conversation, or no failed recipient who is still a member.
     *
     * [byUser] as in [resendMessage].
     */
    suspend fun resendToFailedRecipients(messageId: String, byUser: Boolean = false): Boolean?

    /**
     * Every message the outbox owes a send, oldest first: each one still sitting in `FAILED`, and
     * each group message that is `SENT` or `DELIVERED` with a failed recipient who is still a
     * member ([resendToFailedRecipients]).
     *
     * Oldest first because the outbox replays in the order the user wrote the messages.
     */
    suspend fun getFailedMessages(): List<Message>

    /**
     * The ids of the messages left in `FAILED` that the outbox replays, followed as they change.
     * A group message that only owes a copy to a member is not in it: that state is not a status
     * of the message.
     */
    fun observeFailedMessageIds(): Flow<Set<String>>

    /**
     * Settle messages stuck in `SENDING` since before [olderThan], marking them `FAILED` so the
     * outbox can pick them up.
     *
     * Nothing else reconciles them: a send that dies between writing `SENDING` and settling —
     * process death, a cancelled coroutine — leaves a row no code path will ever revisit.
     *
     * @return how many rows were settled.
     */
    suspend fun failStaleSendingMessages(olderThan: Long): Int

    /**
     * [failStaleSendingMessages] behind the link of one mailbox, [link], that came up: its rows only, so that the
     * waiting messages of other chats do not turn red for it.
     */
    suspend fun failStaleSendingMessagesOf(link: String, olderThan: Long): Int

    /**
     * The messages written while the socket was down and left `SENDING` for a connection (a first
     * send that found none), oldest first, that nothing is sending now. They are read from memory:
     * after a process death the rows are only a stale `SENDING`, which the first sweep of the
     * process settles whatever its age. A held row the person cancelled or deleted, or a receipt
     * settled, drops out of the list.
     *
     * The outbox replays them with [resendHeld] beside the `FAILED` messages, in the order they
     * were written. They never pass through `FAILED`, so a bubble written offline reads as
     * sending until it is sent.
     */
    suspend fun heldOfflineMessages(): List<Message>

    /**
     * Sends the held message [messageId] ([heldOfflineMessages]) from `SENDING`, claiming it with
     * the same compare-and-set a flush uses; a row another attempt is sending is left to that
     * attempt. Settles like [resendMessage]: `SENT`, `FAILED` when the send fails, `SENDING` when
     * an attachment's transfer holds it.
     *
     * @return the message as it stands after the attempt, or null once it is gone
     */
    suspend fun resendHeld(messageId: String): Message?

    /**
     * Settles the held message [messageId] ([heldOfflineMessages]) `FAILED`: the outbox left it
     * behind an older message of its chat whose replay failed. Out of the hold, it holds no message
     * written after it, and it goes with a later replay of the outbox or the user's Retry. One that
     * another attempt is sending right now is left to that attempt.
     */
    suspend fun failHeld(messageId: String)

    /**
     * Confirm to [senderDid] that [ids] are now stored on this device — a `delivered` receipt
     * (`https://didcomm.org/navia/1.0/delivered`, `docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
     *
     * Sent over the same pairwise channel the messages arrived on, from the DID we speak as in
     * [conversationId] (our pairwise or whistle DID; our group DID for a group) to [senderDid].
     *
     * Call it only once the rows are committed, and never for a message that was dropped: the
     * sender stops chasing a message on the strength of the receipt, so one sent early or wrongly
     * promises something this device cannot honour.
     *
     * Best-effort: one attempt, no retry, and no failure is reported to the caller — a receipt is
     * worth a tick mark, not a queue, and losing one costs the sender nothing but a glyph. The one
     * thing that does propagate is `CancellationException`, so a caller on a scope that is being
     * torn down still unwinds instead of outliving its disconnect.
     *
     * @param conversationId the conversation the messages were filed under
     * @param senderDid the `from` DID the messages arrived from, which is where the receipt goes
     * @param ids the message ids to confirm, at most 64 when the caller is the receipt queue
     * ([com.nyx.nyxchat.domain.message.DeliveredReceiptQueue]), which is where the handlers put
     * a receipt and which batches the ids owed to one sender into one call
     */
    suspend fun sendDeliveredReceipt(
        conversationId: String,
        senderDid: String,
        ids: List<String>,
    )

    /**
     * Apply a `delivered` receipt to one of our outbound messages (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"):
     * `SENDING` or `SENT` moves to `DELIVERED` in one compare-and-set statement, and so does
     * `FAILED` in a direct or whistle conversation.
     *
     * `SENDING` is accepted because a receipt can land while the send path is still working on
     * the row — a group fan-out still packing for later members, or the moment between the
     * socket write and the status write. The send path settles only from `SENDING`, so it finds
     * the row already `DELIVERED` and leaves it there.
     *
     * `FAILED` is accepted where the message has a single recipient, because an attempt can be
     * marked failed after its frame has left the device: a send cancelled between the socket
     * write and the settle, or a row recovered by [failStaleSendingMessages] after a process
     * death. The receipt proves that recipient stored the message, so the row leaves the outbox.
     * A group's `FAILED` row stays for the outbox: one member's receipt says nothing about the
     * members whose copies never left, and the replay reaches them under the same id, while the
     * confirming member's own copy is settled by [markRecipientDelivered].
     *
     * [messageId] is the local id. A receipt names the wire id, which [findMessage] resolves first.
     *
     * A resend and a receipt can race for a `FAILED` row. [resendMessage] claims it only from
     * `FAILED`, so whichever write lands first wins: a resend that loses sends nothing, and a
     * resend that wins puts the row back in `SENDING`, which a receipt still moves, after which
     * the send path's settle from `SENDING` leaves the `DELIVERED` row alone. `DELIVERED`/`READ`
     * are terminal.
     *
     * @return true when this call moved the row; false when the row was in any other status or
     *   does not exist.
     */
    suspend fun markDelivered(messageId: String): Boolean

    /**
     * Apply a `delivered` receipt from [recipientDid] to that recipient's copy of the group message
     * [messageId], a local id (`docs/protocols/groups.md`, "Reliability"): their copy moves to `DELIVERED` from any earlier status,
     * `FAILED` included, because the receipt proves the frame arrived, and the outbox owes them
     * nothing more. The message's own status is [markDelivered]'s business.
     *
     * @return true when this call moved that recipient's copy; false when it was already
     *   `DELIVERED`, or the message has no record of that recipient (a message sent before
     *   per-recipient delivery was tracked, or a direct or whistle message).
     */
    suspend fun markRecipientDelivered(messageId: String, recipientDid: String): Boolean

    /**
     * Mark messages as read
     */
    suspend fun markMessagesAsRead(
        conversationId: String,
        messageIds: List<String>,
    )

    /**
     * Marks every message from someone else in the conversation read, however old, resets its unread
     * count and clears the by-hand unread mark.
     */
    suspend fun markConversationAsRead(conversationId: String)

    /** [markConversationAsRead] for each of [conversationIds], in one transaction. */
    suspend fun markConversationsRead(conversationIds: List<String>)

    /** Pins or unpins [conversationIds] to the top of the list, in one transaction. */
    suspend fun setConversationsPinned(conversationIds: List<String>, pinned: Boolean)

    /** Mutes [conversationIds] until [mutedUntil], or unmutes them for null, in one transaction, then re-advertises each one's DID as [setConversationMuted] does. */
    suspend fun setConversationsMuted(conversationIds: List<String>, mutedUntil: Long?)

    /** Archives or unarchives [conversationIds] in one transaction; archiving also unpins them. */
    suspend fun setConversationsArchived(conversationIds: List<String>, archived: Boolean)

    /** Stores the composer's draft of [conversationId] with the message it replies to, or clears it when [text] is null. */
    suspend fun setConversationDraft(conversationId: String, text: String?, replyToId: String?)

    /** Sets or clears the by-hand unread mark of [conversationIds], in one transaction. */
    suspend fun setConversationsMarkedUnread(conversationIds: List<String>, unread: Boolean)

    /**
     * Hides or reveals [conversationIds], in one transaction. A hidden conversation keeps routing,
     * receiving and advertising as before; it is only left out of every list.
     */
    suspend fun setConversationsHidden(conversationIds: List<String>, hidden: Boolean)

    /**
     * Search messages
     */
    suspend fun searchMessages(query: String): List<Message>

    /**
     * Create a new conversation with the given status (PENDING or ACTIVE)
     */
    suspend fun createConversation(conversation: Conversation): Conversation

    /**
     * Update conversation status (e.g., PENDING -> ACTIVE when invitation accepted). Our DID in the
     * conversation is then re-advertised as it stands (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    suspend fun updateConversationStatus(
        conversationId: String,
        status: com.nyx.nyxchat.domain.model.ConversationStatus,
    )

    /**
     * Update conversation status with optimistic locking.
     * Only updates if current status matches expectedStatus.
     * Returns true if update was successful, false if status didn't match or conversation not found.
     * A successful update re-advertises our DID in the conversation as it now stands, so a row
     * turning ACTIVE moves its DID to class `chat` (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    suspend fun updateConversationStatusWithLock(
        conversationId: String,
        expectedStatus: com.nyx.nyxchat.domain.model.ConversationStatus,
        newStatus: com.nyx.nyxchat.domain.model.ConversationStatus,
    ): Boolean

    /**
     * Get conversation by ID
     */
    suspend fun getConversationById(conversationId: String): Conversation?

    /**
     * The account's note-to-self conversation, created on the first call: an ACTIVE conversation
     * whose only participant is us. One that exists already is returned as it is, messages
     * included, however many calls race: an account never has two.
     */
    suspend fun getOrCreateNoteToSelf(): Conversation

    /**
     * The pairwise conversation (DIRECT, or an accepted WHISTLE) that has [participantDid] as a
     * participant: the one an inbound message from that DID is filed in.
     *
     * When several match, a conversation that is not PENDING wins over a PENDING one. A PENDING
     * DIRECT row is hidden from the chat list, so a leftover one must not capture messages meant
     * for the ACTIVE conversation with the same peer.
     */
    suspend fun findConversationByParticipantDid(participantDid: String): Conversation?

    /**
     * Every PENDING DIRECT conversation whose peer is [peerDid].
     *
     * A PENDING DIRECT row is the scanner waiting for INVITE-ACCEPT, and scanning the same QR code
     * twice leaves one such row per scan: the same peer, each with its own pairwise DID of ours.
     * The peer is the participant that is not the current user, compared by `userId` exactly, so
     * a row where [peerDid] is our own DID or only part of a display name is not returned.
     */
    suspend fun findPendingDirectConversations(peerDid: String): List<Conversation>

    /**
     * Delete a conversation and every local row that belongs to it.
     *
     * No protocol message goes to the other side, so it keeps its copy. Leaving a group is a
     * separate operation, which the delete use case runs first for an ACTIVE group
     * (`DeleteConversationUseCase`); a leave still queued outlives the delete. Our DID in the
     * conversation gets its closing advertise, on a connection that lists `push/1`
     * (`docs/protocols/push.md`, "Advertise attributes and hints").
     *
     * With [forEveryone], for an ACTIVE direct chat, the request to the peer to delete it too is
     * queued in the same transaction, in a table that outlives the conversation (the control
     * outbox sends it, `chat-delete`). Any other conversation, or a [forEveryone] that finds the
     * chat not ACTIVE, is deleted as without it.
     */
    suspend fun deleteConversation(conversationId: String, forEveryone: Boolean = false)

    /**
     * Folds the PENDING DIRECT conversation [conversationId] into [moveMessagesTo], the DIRECT
     * conversation with the same peer, and deletes it. Like [deleteConversation], nothing goes to
     * the peer, and the removed row's DID gets its closing advertise.
     *
     * The status is checked again inside the same transaction as the delete, so a row that went
     * ACTIVE after the caller listed it is kept. Any message already filed in the row moves to
     * [moveMessagesTo] with its unread count, rather than being deleted with it.
     *
     * @return true when the row was removed; false, with nothing changed, when it is gone, is not
     *   a PENDING DIRECT conversation, or [moveMessagesTo] is not a DIRECT conversation with the
     *   same peer.
     */
    suspend fun removePendingDirectConversation(conversationId: String, moveMessagesTo: String): Boolean

    /**
     * Deletes the PENDING DIRECT conversation [conversationId] if no message was filed in it. Our
     * DID in it is left as it is: the invite that minted it may still be answered for someone else.
     *
     * @return false, with nothing changed, when it holds a message, is gone or is not a PENDING
     *   DIRECT conversation
     */
    suspend fun removeEmptyPendingDirect(conversationId: String): Boolean

    /**
     * Folds the ACTIVE DIRECT conversation [conversationId] into [keptId], another ACTIVE DIRECT
     * conversation, and deletes it: its messages move with their unread count, its contact goes and
     * its DID gets the closing advertise. Nothing goes to the peer. A contact merge does this to the
     * chat a repeated pairing made.
     *
     * @return true when the row was folded; false, with nothing changed, when either is gone or is
     *   not an ACTIVE DIRECT conversation.
     */
    suspend fun foldDirectConversation(conversationId: String, keptId: String): Boolean

    /**
     * Mute a conversation until [mutedUntil] (`Conversation.MUTED_ALWAYS` for no end), or unmute it
     * for null. A muted conversation still receives messages; it is only left out of the unread
     * badge. A mute with no end also re-advertises our DID without the `message` wake type, on a
     * connection that lists `push/1` (`docs/protocols/push.md`, "Advertise attributes and hints"); a timed one does not, since
     * nothing runs when it ends to advertise the wake type again.
     */
    suspend fun setConversationMuted(
        conversationId: String,
        mutedUntil: Long?,
    )

    /**
     * Blocks or unblocks the contact of [conversationId], and re-advertises our DID in it: blocked,
     * it says `call: false` and takes no message or ring wake.
     */
    suspend fun setConversationBlocked(conversationId: String, blocked: Boolean)

    /**
     * Stream of the total unread count across active, unmuted conversations.
     */
    fun observeUnreadCount(): Flow<Int>
}

/** What storing an incoming message came to. */
enum class IncomingStore {
    /** The message was stored before, or has a tombstone: nothing was written. */
    REPLAY,

    /** Stored as a new message. */
    STORED,
}
