package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
import com.nyx.nyxchat.data.attachments.media.VoiceDraft
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.OutgoingNames
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.repository.OutgoingAttachmentRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [OutgoingAttachmentRepository] over Room (`docs/protocols/attachments.md`, "On the device" step 1).
 *
 * Each item's row starts `PREPARING` with its source URI, the provider's display name (sanitised,
 * the attachments protocol, for a file only, and in a whistle thread only for a file whose name the user kept),
 * its claimed type and its size; the type is the provider's when it is a lowercase `type/subtype`
 * that the attachments protocol lets a file claim, and `application/octet-stream` otherwise. The padded size stays 0
 * until the item is prepared. A picture's or video's width and height are read from its source's
 * header meanwhile, orientation applied, so its bubble keeps its shape when preparation ends.
 *
 * A `SCHEDULED` message is stored as it comes, with its time, no lifetime and no move of the
 * conversation's time: its items are prepared like any, and nothing is uploaded before its send.
 *
 * A voice note's item is stored `ENCRYPTED` from what its [VoiceDraft] holds: it was encrypted when
 * its recording stopped. The draft is taken for the transaction and given back
 * when it fails; once the rows are stored, the item owns the file and the copy of the key handed
 * to it is zeroed, as is the draft's own.
 */
@Singleton
class OutgoingAttachmentRepositoryImpl @Inject constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val attachmentDao: AttachmentDao,
    private val transaction: DatabaseTransactionRunner,
    private val sources: AttachmentSources,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : OutgoingAttachmentRepository {

    override suspend fun createMessage(message: Message, items: List<OutgoingAttachment>, names: OutgoingNames): Message = createMessages(listOf(message), items, names).single()

    override suspend fun createMessages(messages: List<Message>, items: List<OutgoingAttachment>, names: OutgoingNames): List<Message> {
        val sending = messages.map { stored(it) }
        // Provider calls are IPC: off the caller's thread, once for all the messages, and before the transaction
        val picked = withContext(ioDispatcher) {
            items.mapIndexed { index, item -> rowOf(sending.first(), index, item, names) }
        }
        val rows = sending.map { message ->
            picked.map { it.copy(id = UUID.randomUUID().toString(), messageId = message.id, conversationId = message.conversationId, messageTimestamp = message.timestamp) }
        }
        transaction {
            sending.zip(rows).forEach { (message, its) ->
                messageDao.insertMessage(MessageMapper.toEntity(message))
                // A scheduled message has not been sent: the chat's own time moves when it is
                if (message.status == MessageStatus.SENDING) conversationDao.updateTimestamp(message.conversationId, message.timestamp, System.currentTimeMillis())
                attachmentDao.insertAttachments(its)
            }
        }
        return sending
    }

    override suspend fun paddedSizeOf(item: OutgoingAttachment): Long? {
        // A photo's size is its re-encoded output's
        if (item.kind != AttachmentKind.FILE) return null
        val size = withContext(ioDispatcher) { sources.describe(item.sourceUri).size } ?: return null
        return BlobBuckets.pad(size)
    }

    override suspend fun createVoiceMessage(message: Message, draft: VoiceNoteDraft): Message {
        val voice = draft as? VoiceDraft ?: throw AppError.ValidationError("Not a voice note of this device")
        val sending = stored(message)
        // The file check is a stat: off the caller's thread
        val taken = withContext(ioDispatcher) { voice.take() } ?: throw AppError.ValidationError("Voice note is gone")
        val row = AttachmentEntity(
            id = UUID.randomUUID().toString(),
            messageId = sending.id,
            conversationId = sending.conversationId,
            messageTimestamp = sending.timestamp,
            itemIndex = 0,
            kind = AttachmentKind.VOICE.name,
            mediaType = VOICE_MEDIA_TYPE,
            size = taken.size,
            paddedSize = taken.paddedSize,
            durationMs = taken.durationMs,
            blobKey = taken.key,
            digest = taken.digest,
            localFile = taken.localFile,
            transferState = TransferState.ENCRYPTED.name,
        )
        try {
            transaction {
                messageDao.insertMessage(MessageMapper.toEntity(sending))
                if (sending.status == MessageStatus.SENDING) conversationDao.updateTimestamp(sending.conversationId, sending.timestamp, System.currentTimeMillis())
                attachmentDao.insertAttachments(listOf(row))
                attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = row.id, waveform = taken.waveform))
            }
        } catch (e: Throwable) {
            voice.notSent()
            throw e
        } finally {
            taken.key.fill(0)
        }
        voice.sent()
        return sending
    }

    /**
     * [message] as it is stored: `SENDING` under the lifetime the chat gives a message sent now, or
     * as it came when it is `SCHEDULED`, with no lifetime, which the send gives it from the chat's
     * setting of that day.
     */
    private suspend fun stored(message: Message): Message = if (message.status == MessageStatus.SCHEDULED) {
        message.copy(ttlSecs = null)
    } else {
        message.copy(status = MessageStatus.SENDING, ttlSecs = message.ttlSecs ?: lifetimeOf(message.conversationId))
    }

    /** The lifetime the chat gives a message sent now: its clock starts when the mediator takes it. */
    private suspend fun lifetimeOf(conversationId: String): Int? = MessageControlOps.lifetimeOf(conversationDao.getConversationById(conversationId))

    private fun rowOf(message: Message, index: Int, item: OutgoingAttachment, names: OutgoingNames): AttachmentEntity {
        sources.keepGrant(item.sourceUri)
        val description = sources.describe(item.sourceUri)
        // The size it will be shown at, so the bubble has its shape before the item is prepared; the preparer overwrites it
        val shown = sources.shownSize(item.sourceUri, item.kind)
        val keepsName = item.kind == AttachmentKind.FILE && (names == OutgoingNames.PICKED || item.keepOriginalName)
        return AttachmentEntity(
            id = UUID.randomUUID().toString(),
            messageId = message.id,
            conversationId = message.conversationId,
            messageTimestamp = message.timestamp,
            itemIndex = index,
            kind = item.kind.name,
            mediaType = description.mediaType?.let(::fileMediaType) ?: OCTET_STREAM,
            filename = if (keepsName) description.displayName?.let(FilenameSanitizer::sanitize) else null,
            size = description.size ?: 0,
            paddedSize = 0,
            width = shown?.first,
            height = shown?.second,
            sourceUri = item.sourceUri,
            transferState = TransferState.PREPARING.name,
        )
    }

    /** [type] as a file may claim it: without parameters, lowercase, of a form the codec takes. */
    private fun fileMediaType(type: String): String? = type.substringBefore(';').trim().lowercase(Locale.ROOT)
        .takeIf { AttachmentDescriptorCodec.isFileMediaType(it) }

    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
        const val VOICE_MEDIA_TYPE = "audio/mp4"
    }
}
