package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.ResendStep
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// How MessageRepositoryImpl stores, sends, moves and cancels a message the person scheduled.

internal suspend fun MessageRepositoryImpl.keepScheduled(message: Message): Message {
    require(message.status == MessageStatus.SCHEDULED && message.scheduledAt != null) { "Not a scheduled message" }
    // No conversation bump and no send: the row waits for its time
    storeMessage(message, received = false)
    return message
}

/**
 * The claim is a compare-and-set, and it runs inside [tracked] like every move into `SENDING`, so
 * the stale sweep does not mistake the row for a stranded one before its send starts. A text goes
 * to [dispatch]; an attachment message goes to the transfer layer, which uploads what it prepared
 * at the schedule and sends the descriptor once every item is uploaded ([dispatchUploaded]),
 * and which prepares what is left first. A row of a closed conversation is failed instead, with no
 * claim, upload or frame.
 */
internal suspend fun MessageRepositoryImpl.sendDueScheduled(messageId: String, at: Long): Message? = tracked(messageId) { holders ->
    if (holders > 1) return@tracked null
    val existing = messageDao.getMessageById(messageId)?.takeIf { it.status == MessageStatus.SCHEDULED.name } ?: return@tracked null
    val conversation = conversationDao.getConversationById(existing.conversationId)
    if (conversation?.status == ConversationStatus.CLOSED.name) {
        // A group we left since: the route would refuse it, but only after an attachment's upload, as [resend] knows
        Logger.w(TAG, "Not sending a scheduled message into a closed conversation")
        messageDao.failScheduled(messageId, clock())
        return@tracked null
    }
    // The chat's setting now, not the one of the day it was scheduled; [timerFor] reads it again as the send packs
    val lifetime = MessageControlOps.lifetimeOf(conversation)
    val sending = MessageMapper.toDomainModel(existing).copy(status = MessageStatus.SENDING, timestamp = at, scheduledAt = null, ttlSecs = lifetime)
    val claimed = try {
        transaction {
            val moved = messageDao.claimScheduled(messageId, at, lifetime) > 0
            if (moved) messageDao.updateItemsMessageTimestamp(messageId, at)
            moved
        }
    } catch (e: CancellationException) {
        // Room can commit the claim and still resume this coroutine with the cancellation; the
        // settle is a compare-and-set, so it also holds when the claim never reached the database
        withContext(NonCancellable) { markFailed(sending) }
        throw e
    }
    if (!claimed) return@tracked null

    conversationDao.updateTimestamp(existing.conversationId, at, clock())
    if (!outgoingAttachments.hasItems(messageId)) {
        dispatch(sending)
    } else {
        when (outgoingAttachments.resumeClaimed(messageId)) {
            ResendStep.DISPATCH -> dispatch(sending, Payload.ATTACHMENTS)
            ResendStep.TRANSFER -> Unit
            ResendStep.EXPIRED -> markFailed(sending)
        }
    }
    sending
}

internal suspend fun MessageRepositoryImpl.moveScheduled(messageId: String, at: Long): Boolean = transaction {
    val moved = messageDao.rescheduleScheduled(messageId, at) > 0
    if (moved) messageDao.updateItemsMessageTimestamp(messageId, at)
    moved
}

internal suspend fun MessageRepositoryImpl.cancelScheduled(messageId: String): Boolean {
    val row = messageDao.getMessageById(messageId)?.takeIf { it.status == MessageStatus.SCHEDULED.name } ?: return false
    // Its items and files go through the transfer layer, which stops a preparation under way
    if (outgoingAttachments.hasItems(messageId)) return outgoingAttachments.cancel(row.id)
    return messageDao.deleteScheduled(messageId) > 0
}
