package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorItem
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.CaptionLimit
import com.nyx.nyxchat.data.attachments.DescriptorBuildResult
import com.nyx.nyxchat.data.attachments.GenericFilenames
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [OutgoingAttachments] over the `attachments` rows.
 *
 * The descriptor is built from the uploaded items each time it goes out, never stored: the message
 * row keeps the caption in `content`, and the keys stay in the item rows.
 *
 * Every recipient takes the descriptor. The basic message of the attachments protocol, the
 * caption and then a line in the sender's language for the kind of the first item, is built
 * beside it for a recipient that cannot take it.
 *
 * In a whistle thread no item carries the name the source picked unless it is a file whose name
 * the source kept: a file the row holds no name for goes as `document.<ext>` ([GenericFilenames]),
 * and no other kind carries a `filename` member.
 */
@Singleton
class RoomOutgoingAttachments internal constructor(
    private val attachmentDao: AttachmentDao,
    private val codec: AttachmentDescriptorCodec,
    private val sources: AttachmentSources,
    private val files: AttachmentFileStore,
    private val transfers: Lazy<OutgoingTransfers>,
    private val fallbackLine: (AttachmentKind) -> String,
) : OutgoingAttachments {

    @Inject
    constructor(
        attachmentDao: AttachmentDao,
        codec: AttachmentDescriptorCodec,
        sources: AttachmentSources,
        files: AttachmentFileStore,
        transfers: Lazy<OutgoingTransfers>,
        strings: AppLanguageStrings,
    ) : this(attachmentDao, codec, sources, files, transfers, { kind -> strings.getString(fallbackLineOf(kind)) })

    override suspend fun hasItems(messageId: String): Boolean = attachmentDao.countForMessage(messageId) > 0

    override suspend fun replayOf(messageId: String): OutboxReplay = transfers.get().replayOf(messageId)

    override suspend fun descriptorReplayable(messageId: String): Boolean = transfers.get().descriptorReplayable(messageId)

    override suspend fun resumeClaimed(messageId: String): ResendStep = transfers.get().resend(messageId)

    override suspend fun resendAsNew(messageId: String): String? = transfers.get().resendAsNew(messageId)

    override suspend fun cancel(messageId: String): Boolean = transfers.get().cancel(messageId)

    override suspend fun deleteItemsOf(messageId: String): List<String> {
        val localFiles = attachmentDao.getAttachmentsForMessage(messageId).flatMap(TransferStore::filesOf)
        attachmentDao.deletePreviewsForMessage(messageId)
        attachmentDao.deleteForMessage(messageId)
        return localFiles
    }

    override suspend fun payloadOf(
        messageId: String,
        caption: String,
        recipientDids: List<String>,
        conversationType: ConversationType,
        timer: ChatTimer?,
        viewOnce: Boolean,
    ): AttachmentPayload? {
        val rows = attachmentDao.getAttachmentsForMessage(messageId)
        if (rows.isEmpty() || rows.any { it.transferState != TransferState.UPLOADED.name }) return null
        val isGroup = conversationType == ConversationType.GROUP
        val genericNames = conversationType == ConversationType.WHISTLE
        val items = rows.map { row -> descriptorItemOf(row, genericNames) ?: return null }

        // Thumbnails are left out in groups of more than 32 members, us included
        val includeThumbnails = !isGroup || recipientDids.size + 1 <= MAX_MEMBERS_WITH_THUMBNAILS
        val built = try {
            codec.build(caption.takeIf { it.isNotEmpty() }, items, CaptionLimit.CHAT, includeThumbnails, timer, viewOnce)
        } catch (e: IllegalArgumentException) {
            // The type only: the message names the rule, never a value, but stays out all the same
            Logger.e(TAG, "Descriptor not built: ${e.javaClass.simpleName}")
            return null
        }
        val descriptor = when (built) {
            is DescriptorBuildResult.Built -> built.body
            DescriptorBuildResult.TooLarge -> {
                Logger.e(TAG, "Descriptor over the sender limit")
                return null
            }
        }

        val recipients = recipientDids.toSet()
        val line = fallbackLine(items.first().kind)
        val fallbackText = if (caption.isEmpty()) line else "$caption\n\n$line"
        return AttachmentPayload(descriptor, fallbackText, recipients)
    }

    override suspend fun staleState(messageId: String): StaleAttachments {
        val rows = attachmentDao.getAttachmentsForMessage(messageId)
        if (rows.any { it.transferState == TransferState.PREPARING.name && !isSourceKept(it) }) return StaleAttachments.SOURCE_LOST
        if (rows.any { it.transferState in TransferStore.IN_TRANSFER_STATES }) return StaleAttachments.IN_TRANSFER
        return StaleAttachments.NONE
    }

    override suspend fun failForLostSource(messageId: String): Boolean = transfers.get().failForLostSource(messageId)

    override suspend fun localFilesOf(conversationId: String): List<String> = attachmentDao.getLocalFileNamesForConversation(conversationId)

    override suspend fun deleteLocalFiles(localFiles: List<String>) = files.deleteFiles(localFiles)

    override suspend fun pickedSourcesOf(conversationId: String): List<String> = attachmentDao.getPickedSourcesForConversation(conversationId)

    override fun releaseSources(sourceUris: List<String>) = sourceUris.forEach(sources::releaseGrant)

    /** Whether [row]'s source can still be read: a picked URI this device holds a grant on, or this device's own copy, still on disk under its key. */
    private suspend fun isSourceKept(row: AttachmentEntity): Boolean {
        val source = row.sourceUri ?: return false
        if (!AttachmentFileStore.isLocalFileName(source)) return sources.isGranted(source)
        return row.blobKey != null && files.exists(source)
    }

    /** [row] as a descriptor item; with [genericNames], under the whistle names of [GenericFilenames]. */
    private suspend fun descriptorItemOf(row: AttachmentEntity, genericNames: Boolean): AttachmentDescriptorItem? {
        val kind = AttachmentKind.entries.firstOrNull { it.name == row.kind } ?: return null
        val blobId = row.blobId ?: return null
        val key = row.blobKey ?: return null
        val digest = row.digest ?: return null
        // A plain file has no preview, and nothing is read for it
        val preview = if (kind == AttachmentKind.FILE) null else attachmentDao.getPreview(row.id)
        return AttachmentDescriptorItem(
            kind = kind,
            mediaType = row.mediaType,
            blobId = blobId,
            key = key,
            digest = digest,
            size = row.size,
            paddedSize = row.paddedSize,
            width = row.width,
            height = row.height,
            durationMs = row.durationMs,
            thumbnail = preview?.thumb,
            waveform = preview?.waveform,
            filename = when {
                !genericNames -> row.filename
                kind == AttachmentKind.FILE -> row.filename ?: GenericFilenames.document(row.sniffedType, row.mediaType)
                else -> null
            },
        )
    }

    private companion object {
        const val TAG = "OutgoingAttachments"

        /** Senders omit thumbnails in groups of more than 32 members. */
        const val MAX_MEMBERS_WITH_THUMBNAILS = 32

        fun fallbackLineOf(kind: AttachmentKind): Int = when (kind) {
            AttachmentKind.IMAGE -> R.string.attachment_fallback_photo
            AttachmentKind.VIDEO -> R.string.attachment_fallback_video
            AttachmentKind.VOICE -> R.string.attachment_fallback_voice
            AttachmentKind.FILE -> R.string.attachment_fallback_file
        }
    }
}
