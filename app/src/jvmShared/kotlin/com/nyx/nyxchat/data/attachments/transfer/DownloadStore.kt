package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The rows the receiver's downloads read and write (`docs/protocols/attachments.md`, "On the device"), in SQLCipher.
 *
 * A received item moves `REMOTE → DOWNLOADING → AVAILABLE`, or ends `EXPIRED`, `CORRUPT` or
 * `REFUSED`; those states belong to received items only, so the queries here go by state.
 *
 * Built only after the session check: the transfer layer reaches it through `dagger.Lazy`, so a job
 * in a process with no session opens no database.
 */
@Singleton
class DownloadStore @Inject constructor(
    private val attachmentDao: AttachmentDao,
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val transaction: DatabaseTransactionRunner,
    private val mailboxChats: MailboxChats = NoMailboxChats,
) {

    /** Who sent a received message, and the kind of conversation it is in: what the policy and the transport go by. */
    data class Origin(val senderDid: String, val conversationType: ConversationType) {
        /** The DID stays out, so an origin never leaks it into a log. */
        override fun toString(): String = "Origin(conversationType=$conversationType)"
    }

    suspend fun item(itemId: String): AttachmentEntity? = attachmentDao.getAttachment(itemId)

    suspend fun items(messageId: String): List<AttachmentEntity> = attachmentDao.getAttachmentsForMessage(messageId)

    /** [messageId]'s origin, or null when the message or its conversation is gone, or the conversation's type is unknown. */
    suspend fun origin(messageId: String): Origin? {
        val message = messageDao.getMessageById(messageId) ?: return null
        val conversation = conversationDao.getConversationById(message.conversationId) ?: return null
        val type = ConversationType.entries.firstOrNull { it.name == conversation.type } ?: return null
        return Origin(message.senderId, type)
    }

    /** Every item of [lane] being downloaded, oldest message first; every lane's when [lane] is null. */
    suspend fun downloading(lane: TransferLane? = TransferLane.MAIN): List<AttachmentEntity> {
        val items = attachmentDao.getItemsInStates(listOf(TransferState.DOWNLOADING.name))
        return if (lane == null) items else items.filter { item -> laneOf(item) == lane }
    }

    /** The lane of [item]: its conversation's, the whistle lane for a whistle thread and for a chat on a mailbox ([MailboxChats]). */
    private suspend fun laneOf(item: AttachmentEntity): TransferLane {
        val lane = TransferLane.of(origin(item.messageId)?.conversationType)
        return if (lane == TransferLane.MAIN && mailboxChats.isMailboxChat(item.conversationId)) TransferLane.WHISTLE else lane
    }

    /**
     * What this device already holds of [item]'s blob, under another row (the attachments protocol "The app
     * helps"), as far as it says something of [item]:
     * - an `AVAILABLE` copy first, which the caller checks again under [item]'s own descriptor;
     * - otherwise a row that found the blob `EXPIRED`: `gone` is the mediator's answer for the blob
     *   id, whoever named it;
     * - otherwise a `CORRUPT` row with [item]'s descriptor values (`key`, `digest`, `size` and
     *   `padded_size`), whose checks [item] would fail the same way.
     *
     * Narrower than "by blob id" in the attachments protocol: a `CORRUPT` row of another descriptor failed under its own
     * key or digest, which says nothing of [item]'s, so a peer who names someone else's blob id with
     * a key of its own cannot make that blob `CORRUPT` here for everyone else. A `REFUSED` row is
     * the receiver's policy for its own descriptor and fetched nothing, so it is never
     * passed on. Null when there is nothing to go by, or [item] has no blob id.
     */
    suspend fun heldCopy(item: AttachmentEntity): AttachmentEntity? {
        val blobId = item.blobId ?: return null
        val held = attachmentDao.getItemsOfBlob(blobId, HELD_STATES, item.id)
        return held.firstOrNull { it.transferState == TransferState.AVAILABLE.name }
            ?: held.firstOrNull { it.transferState == TransferState.EXPIRED.name }
            ?: held.firstOrNull { it.transferState == TransferState.CORRUPT.name && it.hasDescriptorValuesOf(item) }
    }

    /**
     * Writes [item] as it now is, by compare-and-set: only while its row is still in [from], the
     * state its writer last stored or read. So a download that is late never brings back an item
     * that another download settled or that a delete took meanwhile. The row's `conversation_id` and
     * `message_timestamp` stay as they are stored, since a fold moves them under a writer that read
     * earlier.
     *
     * @return false, writing nothing, when the row is gone or no longer the writer's
     */
    suspend fun update(item: AttachmentEntity, from: TransferState): Boolean = transaction {
        val row = attachmentDao.getAttachment(item.id) ?: return@transaction false
        if (row.transferState != from.name) return@transaction false
        attachmentDao.updateAttachment(item.copy(conversationId = row.conversationId, messageTimestamp = row.messageTimestamp)) > 0
    }

    /** Moves [itemId] from one of [from] to [to] by compare-and-set; true when it moved. */
    suspend fun transition(itemId: String, from: Collection<TransferState>, to: TransferState): Boolean = attachmentDao.transitionItem(itemId, from.map { it.name }, to.name) > 0

    /** Whether this row's descriptor names [other]'s key, digest and sizes: the values every check of the attachments protocol goes by. */
    private fun AttachmentEntity.hasDescriptorValuesOf(other: AttachmentEntity): Boolean {
        val key = blobKey ?: return false
        val digest = digest ?: return false
        return size == other.size &&
            paddedSize == other.paddedSize &&
            other.blobKey?.let(key::contentEquals) == true &&
            other.digest?.let(digest::contentEquals) == true
    }

    private companion object {
        /** The states of another row of a blob that can spare an item its grant. */
        val HELD_STATES = listOf(
            TransferState.AVAILABLE.name,
            TransferState.EXPIRED.name,
            TransferState.CORRUPT.name,
        )
    }
}
