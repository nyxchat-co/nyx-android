package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.utils.logging.Logger

// How MessageRepositoryImpl stores a message and hands it to the route of its conversation.

/**
 * Picks the path for [message] by its conversation's type and status, with the send queue
 * already held (see [dispatch]).
 *
 * [toFailedRecipients] is a replay to the recipients whose copy failed
 * ([resendToFailedRecipients]), in a group or in a direct chat whose peer has linked devices; elsewhere it sends nothing.
 */
internal suspend fun MessageRepositoryImpl.route(message: Message, arrivedOffline: Boolean, payload: Payload, toFailedRecipients: Boolean): Message {
    // A system line is the device's own record, a code and not a text: it never goes on the wire
    if (message.type == MessageType.SYSTEM) {
        Logger.w(TAG, "Not sending a system line")
        return message
    }
    val conversationEntity = conversationDao.getConversationById(message.conversationId)
    if (conversationEntity == null) {
        Logger.e(TAG, "Conversation not found")
        return markFailed(message)
    }

    val conversation = ConversationMapper.toDomainModel(conversationEntity)
    return if (conversation.type == ConversationType.NOTE_TO_SELF) {
        // No recipient, and no DID of ours to send from: a note is never packed. It reaches here
        // as a row left in SENDING, or as an attachment whose blobs are up: it goes to our other
        // devices through the sync outbox and nowhere else.
        val envelope = when (payload) {
            Payload.TEXT -> chatEnvelope(message)
            Payload.ATTACHMENTS -> attachmentPayloadOf(message, emptyList(), conversation.type)?.let { attachmentEnvelope(message, it) } ?: return markFailed(message)
        }
        sync.get().sent(conversation.id, envelope, message.timestamp)
        settle(message, MessageStatus.SENT)
    } else if (conversation.status == ConversationStatus.CLOSED) {
        // A closed whistle keeps its history readable but takes no new messages
        // (`docs/protocols/whistles.md`, "Handshake messages"). The organisation's thread DID may already be
        // gone, so a send would be encrypted for a recipient that no longer routes. A group
        // we left is CLOSED too (`docs/protocols/groups.md`, "Leaving and removal"): its current member rows, ours
        // included, are gone, so there is no one to send to and no DID to send from.
        Logger.w(TAG, "Refusing to send into a closed conversation")
        markFailed(message)
    } else if (conversation.type == ConversationType.WHISTLE &&
        conversation.status == ConversationStatus.PENDING
    ) {
        // Until the accept rebinds the organisation participant to a per-thread DID, the only
        // recipient on file is the opener DID, and nothing but the open is packed to it
        // (`docs/protocols/whistles.md`, "Handshake messages"). The row stays queued as it is, first message
        // included, and [flushWhistleQueue] sends it to the thread DID after the accept.
        Logger.w(TAG, "Not sending into a whistle that is still pending")
        message
    } else if (conversation.type == ConversationType.WHISTLE) {
        if (toFailedRecipients) message else sendToWhistle(message, conversation, payload)
    } else {
        when (conversation.type) {
            ConversationType.GROUP -> sendToGroup(message, arrivedOffline, payload, toFailedRecipients)
            else -> when {
                conversation.participants.firstOrNull { it.isCurrentUser }?.let { ownsSocket(it.userId) } == true -> if (toFailedRecipients) message else sendToWhistle(message, conversation, payload)
                else -> sendToPeer(message, conversation, arrivedOffline, payload, toFailedRecipients)
            }
        }
    }
}

/**
 * Stores [message] of the note-to-self conversation as `SENT` and moves the conversation to its
 * time, in one transaction. It never enters [dispatch]: there is no recipient, so nothing is
 * packed, no outbox row is written and no socket is used. The other devices of the account are
 * told through the sync outbox, which writes nothing for an account of one device.
 */
internal suspend fun MessageRepositoryImpl.keepNote(message: Message): Message = storeNote(message).also { syncNote(it) }

/** The rows of [keepNote]. */
internal suspend fun MessageRepositoryImpl.storeNote(message: Message): Message {
    val note = message.copy(status = MessageStatus.SENT)
    transaction {
        storeMessage(note, received = false)
        conversationDao.updateTimestamp(note.conversationId, note.timestamp, clock())
    }
    return note
}

/** The copy of [note] for our other devices. */
internal suspend fun MessageRepositoryImpl.syncNote(note: Message) = sync.get().sent(note.conversationId, chatEnvelope(note), note.timestamp)

/**
 * Writes [message] and the thumbnail of its link preview, if it has one, in one transaction.
 * The preview is not stored for a whistle conversation, whatever the message carries.
 *
 * A [received] message is inserted and nothing else: its (sender, wire id) is checked by the
 * caller in the same transaction, and an upsert would turn a collision on that pair into a lost
 * message. One of ours is upserted, as a resend writes it again.
 */
internal suspend fun MessageRepositoryImpl.storeMessage(message: Message, received: Boolean) {
    if (message.linkPreview == null) {
        writeRow(message, received)
        return
    }
    val whistle = conversationDao.getConversationById(message.conversationId)?.type == ConversationType.WHISTLE.name
    val kept = if (whistle) message.copy(linkPreview = null) else message
    transaction {
        writeRow(kept, received)
        kept.linkPreview?.thumb?.let { messageDao.insertThumb(LinkPreviewThumbEntity(kept.id, it)) }
    }
}

private suspend fun MessageRepositoryImpl.writeRow(message: Message, received: Boolean) {
    val entity = MessageMapper.toEntity(message)
    if (received) messageDao.insertNewMessage(entity) else messageDao.insertMessage(entity)
}

/**
 * What waited for the message is applied in the same transaction: the reactions and edits that
 * arrived before it ([MessageControlOps.applyParked]), and the `timer` it carries as the chat's
 * setting, whose system line is drawn just before it. A message with a tombstone is not stored.
 * A group message that names us sets the chat's mention mark in the same statement as the unread count. A message that is [ours] moves neither.
 */
internal suspend fun MessageRepositoryImpl.storeIncoming(message: Message, timer: ChatTimer?, ours: Boolean = false, sentAt: Long? = null): IncomingStore = transaction {
    val now = clock()
    if (messageDao.findBySenderAndWireId(message.senderId, message.wireId) != null) return@transaction IncomingStore.REPLAY
    if (messageDao.isTombstoned(message.senderId, message.wireId, now)) return@transaction IncomingStore.REPLAY
    val conversation = conversationDao.getConversationById(message.conversationId)
    // A copy of our own is filed with its clock running since the send: nothing here would start it later
    val expiresAt = if (ours) MessageControlOps.clockOfSentCopy(conversation, message.ttlSecs, sentAt, now) else message.expiresAt
    // A reply to a message that is deleted here is stored without what it quoted
    val stored = message.copy(replyTo = MessageControlOps.quoteAsStored(messageDao, message.replyTo, now), expiresAt = expiresAt)
    storeMessage(stored, received = true)
    if (ours) messageDao.markFromSync(stored.senderId, stored.wireId)
    val inGroup = conversation?.type == ConversationType.GROUP.name
    MessageControlOps.applyParked(messageDao, MessageMapper.toEntity(stored), now, inGroup)
    if (timer != null) MessageControlOps.adoptTimer(messageDao, conversationDao, message.conversationId, timer, byDid = null, lineAt = message.timestamp - 1)
    conversationDao.updateTimestamp(message.conversationId, message.timestamp, now)
    if (ours) {
        // One whose time has run out goes again in the same write, and leaves what the sweep would
        if (expiresAt != null && expiresAt <= now) {
            MessageControlOps.removeRow(messageDao, MessageMapper.toEntity(stored), now)
            return@transaction IncomingStore.REPLAY
        }
        // A message of ours from another device of ours is read already
        return@transaction IncomingStore.STORED
    }
    val ourDid = if (inGroup && message.mentions.isNotEmpty()) groupMemberDao.getOurGroupDid(message.conversationId) else null
    val mentionsUs = ourDid != null && message.mentions.any { it.did == ourDid }
    conversationDao.incrementUnreadCount(message.conversationId, mentionsUs)
    IncomingStore.STORED
}
