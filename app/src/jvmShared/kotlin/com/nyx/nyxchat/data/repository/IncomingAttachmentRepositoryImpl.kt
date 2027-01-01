package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentDescriptor
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.CaptionLimit
import com.nyx.nyxchat.data.attachments.DescriptorParseResult
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobDeletes
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.OwnFeatures
import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.messageType
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import dagger.Lazy
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [IncomingAttachmentRepository] over Room (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`").
 *
 * A descriptor is read by [AttachmentDescriptorCodec]: the body by the size it had on the wire, then
 * every item, one failing item dropping the whole message (steps 2 and 3), with the caption limit
 * of the conversation's kind. Step 4 then stores as `REFUSED` every item of a kind this build does
 * not take ([OwnFeatures.RECEIVE]), and, in a whistle thread, every organisation item that is not
 * an image of the fixed 2 097 152-byte size class; the message is stored all the same.
 *
 * The message is filed like a text: `DELIVERED`, the caption in `content` (empty without one), the
 * kind of its first item as its type (`IMAGE`, `VIDEO`, `AUDIO` for voice, `FILE`), the
 * conversation's timestamp and unread count moved as for a text. Each item gets a row of its own
 * under a random local id, `REMOTE` or `REFUSED`, with the blob id, key and digest that open and
 * check its blob; its thumbnail or waveform goes to `attachment_previews` as it arrived. All of it is
 * one transaction, which also checks the sender's id is not stored yet and has no tombstone, so a
 * process death or a failed write leaves either all of it or nothing. The reactions and edits that
 * arrived before the message are applied in it, and so is the `timer` it carries, as the chat's
 * setting; a `view_once` message is stored with its flag and no preview.
 *
 * A gateway's `fetched` for an item marks its blob for deletion in the same write
 * ([AttachmentDao.setPeerFetchState]) and wakes the deletes ([WhistleBlobDeletes]), which send the
 * `blob-delete` outside the inbound handler.
 *
 * Nothing about a descriptor reaches a log.
 */
@Singleton
class IncomingAttachmentRepositoryImpl internal constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val attachmentDao: AttachmentDao,
    private val transaction: DatabaseTransactionRunner,
    private val codec: AttachmentDescriptorCodec,
    private val onFetched: (String) -> Unit,
) : IncomingAttachmentRepository {

    @Inject
    constructor(
        messageDao: MessageDao,
        conversationDao: ConversationDao,
        attachmentDao: AttachmentDao,
        transaction: DatabaseTransactionRunner,
        codec: AttachmentDescriptorCodec,
        blobDeletes: Lazy<WhistleBlobDeletes>,
    ) : this(messageDao, conversationDao, attachmentDao, transaction, codec, { blobDeletes.get().fetched(it) })

    override suspend fun storeDescriptor(
        conversation: Conversation,
        messageId: String,
        wireId: String,
        senderDid: String,
        body: JSONObject,
        bodyBytes: Int,
        receivedAt: Long,
    ): DescriptorStoreResult = store(conversation, messageId, wireId, senderDid, body, bodyBytes, receivedAt, ours = false)

    override suspend fun storeSentDescriptor(
        conversation: Conversation,
        messageId: String,
        wireId: String,
        senderDid: String,
        body: JSONObject,
        bodyBytes: Int,
        receivedAt: Long,
        sentAt: Long?,
    ): DescriptorStoreResult = store(conversation, messageId, wireId, senderDid, body, bodyBytes, receivedAt, ours = true, sentAt = sentAt)

    private suspend fun store(
        conversation: Conversation,
        messageId: String,
        wireId: String,
        senderDid: String,
        body: JSONObject,
        bodyBytes: Int,
        receivedAt: Long,
        ours: Boolean,
        sentAt: Long? = null,
    ): DescriptorStoreResult {
        val captionLimit = if (conversation.type == ConversationType.WHISTLE) CaptionLimit.WHISTLE else CaptionLimit.CHAT
        val descriptor = when (val parsed = codec.parse(body, bodyBytes, captionLimit)) {
            is DescriptorParseResult.Valid -> parsed.descriptor
            // The handler logs the drop, with a fixed line
            is DescriptorParseResult.Invalid -> return DescriptorStoreResult.INVALID
        }

        val message = MessageEntity(
            id = messageId,
            wireId = wireId,
            conversationId = conversation.id,
            senderId = senderDid,
            content = descriptor.text.orEmpty(),
            timestamp = receivedAt,
            status = (if (ours) MessageStatus.SENT else MessageStatus.DELIVERED).name,
            type = descriptor.items.first().kind.messageType.name,
            // The message's own lifetime; its clock starts when the chat is read
            ttlSecs = descriptor.timer?.secs?.takeIf { it > 0 },
            viewOnce = descriptor.viewOnce,
        )
        val items = rowsOf(messageId, conversation.id, receivedAt, descriptor, fromOrganisationToSource = conversation.type == ConversationType.WHISTLE)
        val previews = descriptor.items.zip(items).mapNotNull { (item, row) ->
            if (item.thumbnail == null && item.waveform == null) null else AttachmentPreviewEntity(row.id, item.thumbnail, item.waveform)
        }

        return transaction {
            val now = System.currentTimeMillis()
            if (messageDao.findBySenderAndWireId(senderDid, wireId) != null) return@transaction DescriptorStoreResult.DUPLICATE
            if (messageDao.isTombstoned(senderDid, wireId, now)) return@transaction DescriptorStoreResult.TOMBSTONED
            // A copy of our own is filed with its clock running since the send: nothing here would start it later
            val row = if (ours) message.copy(expiresAt = MessageControlOps.clockOfSentCopy(conversationDao.getConversationById(conversation.id), message.ttlSecs, sentAt, now)) else message
            messageDao.insertNewMessage(row)
            if (ours) messageDao.markFromSync(senderDid, wireId)
            // What waited for the message, and the setting its timer teaches, in the same transaction
            MessageControlOps.applyParked(messageDao, row, now)
            descriptor.timer?.let { MessageControlOps.adoptTimer(messageDao, conversationDao, conversation.id, it, byDid = null, lineAt = receivedAt - 1) }
            conversationDao.updateTimestamp(conversation.id, receivedAt, now)
            if (!ours) conversationDao.incrementUnreadCount(conversation.id, mentionsUs = false)
            attachmentDao.insertAttachments(items)
            previews.forEach { attachmentDao.insertPreview(it) }
            // One whose time has run out goes again in the same write, and leaves what the sweep would
            val goesAt = row.expiresAt
            if (ours && goesAt != null && goesAt <= now) {
                MessageControlOps.removeRow(messageDao, row, now)
                return@transaction DescriptorStoreResult.TOMBSTONED
            }
            DescriptorStoreResult.STORED
        }
    }

    override suspend fun applyFetchStatus(messageId: String, items: Map<Int, PeerFetchState>): Int {
        var moved = 0
        var fetched = false
        for ((index, state) in items) {
            // No report is not a report: NONE never overwrites the absence of one
            if (state == PeerFetchState.NONE) continue
            val changed = attachmentDao.setPeerFetchState(messageId, index, state.name)
            moved += changed
            if (changed > 0 && state == PeerFetchState.FETCHED) fetched = true
        }
        if (fetched) onFetched(messageId)
        return moved
    }

    private fun rowsOf(messageId: String, conversationId: String, timestamp: Long, descriptor: AttachmentDescriptor, fromOrganisationToSource: Boolean): List<AttachmentEntity> = descriptor.items.mapIndexed { index, item ->
        val refused = codec.isRefused(item, OwnFeatures.RECEIVE, fromOrganisationToSource)
        AttachmentEntity(
            id = UUID.randomUUID().toString(),
            messageId = messageId,
            conversationId = conversationId,
            messageTimestamp = timestamp,
            itemIndex = index,
            kind = item.kind.name,
            mediaType = item.mediaType,
            filename = item.filename,
            size = item.size,
            paddedSize = item.paddedSize,
            width = item.width,
            height = item.height,
            durationMs = item.durationMs,
            blobId = item.blobId,
            blobKey = item.key,
            digest = item.digest,
            transferState = if (refused) TransferState.REFUSED.name else TransferState.REMOTE.name,
        )
    }
}
