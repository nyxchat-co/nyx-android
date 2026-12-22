package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.ForwardAttachmentRepository
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ForwardAttachmentRepository] over Room and the attachment files.
 *
 * A new item is written the way an item of a message sent again past its replay window is
 * (`TransferStore.replace`): `PREPARING`, its `source_uri` the copy of the source's ciphertext, its
 * `blob_key` the key that copy is read under, its `padded_size` the copy's, and no blob id, digest
 * or upload. `ItemPreparer` then reads the copy chunk by chunk, encrypts it under a fresh key and
 * deletes it, so the plaintext is never written out. The source message keeps its own file, key
 * and blob.
 *
 * The copies are made before the transaction and deleted again when it fails, and a file is held
 * against the orphan sweep from its creation until a row names it.
 */
@Singleton
class ForwardAttachmentRepositoryImpl @Inject constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val attachmentDao: AttachmentDao,
    private val transaction: DatabaseTransactionRunner,
    private val files: AttachmentFileStore,
) : ForwardAttachmentRepository {

    override suspend fun isForwardable(messageId: String): Boolean = attachmentDao.getAttachmentsForMessage(messageId).all { copyableFile(it) != null }

    override suspend fun createForward(message: Message, sourceMessageId: String): Message? {
        val items = attachmentDao.getAttachmentsForMessage(sourceMessageId)
        if (items.isEmpty()) return null
        val sending = message.copy(status = MessageStatus.SENDING, ttlSecs = message.ttlSecs ?: MessageControlOps.lifetimeOf(conversationDao.getConversationById(message.conversationId)))

        val copies = ArrayList<String>()
        try {
            val rows = items.map { item ->
                val source = copyableFile(item) ?: return abandon(copies)
                val copy = files.copyOf(source) ?: return abandon(copies)
                copies += copy
                rowOf(sending, item, copy)
            }
            transaction {
                messageDao.insertMessage(MessageMapper.toEntity(sending))
                conversationDao.updateTimestamp(sending.conversationId, sending.timestamp, System.currentTimeMillis())
                attachmentDao.insertAttachments(rows)
                for ((item, row) in items.zip(rows)) {
                    attachmentDao.getPreview(item.id)?.let { attachmentDao.insertPreview(it.copy(attachmentId = row.id)) }
                }
            }
        } catch (e: Throwable) {
            // Cancelled or failed: no row names the copies, so they go now rather than at the next sweep
            withContext(NonCancellable) { files.deleteFiles(copies) }
            copies.forEach(files::release)
            throw e
        }
        copies.forEach(files::release)
        return sending
    }

    /** Deletes the [copies] already made, and gives up: null. */
    private suspend fun abandon(copies: List<String>): Message? {
        withContext(NonCancellable) { files.deleteFiles(copies) }
        copies.forEach(files::release)
        return null
    }

    /** The file [item] can be copied from: finished, with the key and digest that read and prove it. */
    private suspend fun copyableFile(item: AttachmentEntity): String? {
        val file = item.localFile ?: return null
        if (item.blobKey == null || item.digest == null || item.paddedSize <= 0) return null
        return file.takeIf { files.exists(it) }
    }

    private fun rowOf(message: Message, item: AttachmentEntity, copy: String) = AttachmentEntity(
        id = UUID.randomUUID().toString(),
        messageId = message.id,
        conversationId = message.conversationId,
        messageTimestamp = message.timestamp,
        itemIndex = item.itemIndex,
        kind = item.kind,
        mediaType = item.mediaType,
        filename = item.filename,
        size = item.size,
        paddedSize = item.paddedSize,
        width = item.width,
        height = item.height,
        durationMs = item.durationMs,
        blobKey = item.blobKey?.copyOf(),
        sourceUri = copy,
        transferState = TransferState.PREPARING.name,
    )
}
