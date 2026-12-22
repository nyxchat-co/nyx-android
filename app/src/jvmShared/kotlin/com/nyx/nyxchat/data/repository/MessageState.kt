package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.DELIVERABLE_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.DELIVERABLE_FROM_SINGLE_RECIPIENT
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.SETTLE_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException

// How MessageRepositoryImpl settles the status of a message.

internal suspend fun MessageRepositoryImpl.markFailed(message: Message): Message = settle(message, MessageStatus.FAILED)

/** [markFailed], except for a message of a whistle that is not closed: that row stays `SENDING` for its link to send. */
internal suspend fun MessageRepositoryImpl.markFailedUnlessQueuedForLink(message: Message): Message = if (isLiveWhistle(message.conversationId)) message else markFailed(message)

/**
 * Ends a send attempt by moving the row from `SENDING` to [to], by compare-and-set.
 *
 * [dispatch] only ever runs on a `SENDING` row this process holds in flight, so `SENDING` is
 * the one status a settle expects. A row that has already left it was moved by a `delivered`
 * receipt while the send was in progress (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), or deleted along with
 * its conversation. A receipt proves a recipient holds the message, so `DELIVERED` outranks
 * both `SENT` and a late `FAILED`, and the row keeps it.
 *
 * @return the message as the database now holds it.
 */
internal suspend fun MessageRepositoryImpl.settle(message: Message, to: MessageStatus): Message {
    val moved = messageDao.transitionStatus(message.id, SETTLE_FROM, to.name)
    if (moved > 0) {
        if (to == MessageStatus.SENT || to == MessageStatus.DELIVERED) messageDao.stampSentAt(message.id, clock(), overwrite = true)
        return message.copy(status = to)
    }

    Logger.d(TAG, "Send settled after the row had already left SENDING")
    return getMessage(message.id) ?: message.copy(status = to)
}

/**
 * Picks the from-set by the type of the message's conversation, then moves the row by
 * compare-and-set.
 *
 * The type is read before the statement, which is safe because a conversation keeps its type
 * for life; the status, which does change under us, is decided inside the one UPDATE. A row
 * whose conversation is gone, or carries a type this build does not know, gets the group set,
 * so `FAILED` moves only where the conversation is known to have a single recipient.
 */
internal suspend fun MessageRepositoryImpl.settleDelivered(messageId: String): Boolean {
    val message = messageDao.getMessageById(messageId) ?: return false
    val from = when (conversationDao.getConversationById(message.conversationId)?.type) {
        ConversationType.DIRECT.name, ConversationType.WHISTLE.name -> DELIVERABLE_FROM_SINGLE_RECIPIENT
        else -> DELIVERABLE_FROM
    }
    val moved = messageDao.transitionStatus(
        messageId = messageId,
        from = from,
        to = MessageStatus.DELIVERED.name,
    ) > 0
    if (moved) messageDao.stampSentAt(messageId, clock(), overwrite = false)
    return moved
}

internal suspend fun MessageRepositoryImpl.refreshUnreadCount(conversationId: String) {
    // The current user's DID, to exclude sent messages
    val conversationEntity = conversationDao.getConversationById(conversationId)
    val currentUserId = if (conversationEntity != null) {
        val conversation = ConversationMapper.toDomainModel(conversationEntity)
        conversation.participants.firstOrNull { it.isCurrentUser }?.userId ?: ""
    } else {
        ""
    }

    conversationDao.recountUnread(conversationId, currentUserId)
}

/**
 * Confirms stored messages back to whoever sent them (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * Deliberately unremarkable: the receipt travels the same pairwise channel and the same
 * envelope shape as a chat message. The only asymmetry is failure —
 * a chat message that cannot be sent becomes FAILED and joins the outbox, while a receipt that
 * cannot be sent is simply dropped. There is nothing to retry against: the sender re-sends
 * nothing and the message is already stored here. A lost receipt is not recovered — that
 * message stays on a single tick forever, because the next receipt names the *next* id, not
 * this one. Phase 1 accepts that: the cost is a glyph. So one attempt, no queue, no throw, and
 * debug-level logs — the caller is the message-persistence path and must not learn that any of
 * this went wrong.
 *
 * It packs on an open Navia only ([NaviaManager.packRoutedIfOpen]), unlike the chat send
 * paths, which open Navia on demand: it runs inside the inbound dispatch stage for every stored
 * message, chat and whistle alike, and must never reopen Navia behind the app lock. A receipt
 * that finds Navia closed is dropped like one that finds the socket down.
 */
internal suspend fun MessageRepositoryImpl.sendReceipt(
    conversationId: String,
    senderDid: String,
    ids: List<String>,
) {
    if (ids.isEmpty() || senderDid.isBlank()) return

    try {
        val conversationEntity = conversationDao.getConversationById(conversationId)
        if (conversationEntity == null) {
            Logger.d(TAG, "No conversation - dropping a delivered receipt")
            return
        }

        val conversation = ConversationMapper.toDomainModel(conversationEntity)
        if (conversation.status == ConversationStatus.CLOSED) {
            // Same reasoning as `dispatch`: after a close the peer's thread DID may already be
            // gone, so the frame would be encrypted for something that no longer routes. It
            // also matters for what it says — an encrypted frame leaving the whistle DID after
            // a close tells a mediator-side observer the source is still live on that pairing,
            // which is exactly the metadata a whistle exists to withhold.
            Logger.d(TAG, "Conversation is closed - dropping a delivered receipt")
            return
        }

        val ourDid = ourDidIn(conversation)
        if (ourDid == null) {
            Logger.d(TAG, "No DID of ours on this conversation - dropping a delivered receipt")
            return
        }

        // The receipt of a whistle or a mailbox goes on its own link and nowhere else; the link it arrived on is
        // up, or the receipt is dropped. Packed on an open Navia only, the same as below. The
        // wire checks the link and writes on the same one, and wakes none: a receipt is not
        // work a link should dial for.
        if (conversation.type == ConversationType.WHISTLE || ownsSocket(ourDid)) {
            val written = whistleWire.sendUnconfirmed(ourDid, senderDid, deliveredEnvelope(from = ourDid, to = senderDid, ids = ids), openNavia = false)
            if (!written) Logger.d(TAG, "The whistle link is down - dropping a delivered receipt")
            return
        }

        // Checked before packing: encryption we cannot put on the wire is wasted work, and
        // unlike a chat message there is no outbox to hand it to. Deliberately without the
        // wait the send paths make: this runs on the ordered inbound path, where every message
        // behind this one waits for it to return.
        if (!webSocketRepository.isConnected.value) {
            Logger.d(TAG, "Not connected - dropping a delivered receipt")
            return
        }

        // On an open Navia only, never the lazy pack: this runs inside the inbound dispatch
        // stage, and a handler still running when the app lock closes Navia would otherwise
        // reopen the store behind the lock.
        val packed = naviaManager.packRoutedIfOpen(
            message = deliveredEnvelope(from = ourDid, to = senderDid, ids = ids),
            from = ourDid,
            to = senderDid,
        )
        // Not waited for: this runs on the ordered inbound path, and a receipt that goes
        // unanswered is dropped like one that finds the socket down
        webSocketRepository.sendRoutedUnconfirmed(packed)
    } catch (e: CancellationException) {
        // The WebSocket scope is going away. The rows are already committed; only the courtesy
        // frame is lost, and swallowing the cancellation here would outlive the disconnect.
        throw e
    } catch (e: NaviaClosedException) {
        // The app lock or a logout closed Navia while this handler ran. Dropped like a receipt
        // that finds the socket down: the message is stored either way.
        Logger.d(TAG, "Navia closed - dropping a delivered receipt")
    } catch (e: Exception) {
        // Debug, and without the throwable: a receipt that never lands costs the sender a tick
        // mark, not a message, and this runs on the receive path of every single message.
        Logger.d(TAG, "Could not send a delivered receipt")
    }
}
