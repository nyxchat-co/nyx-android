package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import com.nyx.nyxchat.data.attachments.view.AttachmentViewStore
import com.nyx.nyxchat.data.attachments.view.BlobPlaintextSource
import com.nyx.nyxchat.data.attachments.view.Readability
import com.nyx.nyxchat.data.attachments.view.readability
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Export on the desktop is a save: the user picks the file in the system's save dialog and this writes the decrypted item
 * there, through a temporary file beside it that replaces the pick only once the whole item is written, marked as downloaded
 * from the outside ([Quarantine]). Nothing is
 * handed to another app, so no copy is made anywhere else, and nothing but the item's type reaches a log.
 */
@Singleton
class DesktopAttachmentExport @Inject constructor(
    private val store: AttachmentViewStore,
    private val cipher: BlobCipher,
    private val messages: Lazy<MessageDao>,
    private val conversations: Lazy<ConversationDao>,
    private val strings: AppLanguageStrings,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AttachmentExportRepository {

    override suspend fun options(attachmentId: String): ExportOptions = try {
        withContext(ioDispatcher) { optionsOf(attachmentId) }
    } catch (e: IOException) {
        ExportOptions.NONE
    }

    private suspend fun optionsOf(attachmentId: String): ExportOptions {
        val item = item(attachmentId)?.takeIf { it.whole } ?: return ExportOptions.NONE
        val options = item.decide(sniffed = null)
        if (ExportAction.SAVE !in options.actions) return ExportOptions.NONE
        val sniffed = item.storedSniffedType ?: open(item.row).use { sniff(it, item.row.size) }
        return ExportOptions(setOf(ExportAction.SAVE), options.warning, SavedDocuments.of(item.row.mediaType, sniffed, item.row.filename, strings.getString(SavedDocuments.wordOf(item.kind))))
    }

    override suspend fun handOver(attachmentId: String, action: ExportAction): ExportAttachmentResult = ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)

    override suspend fun save(attachmentId: String, documentUri: String): ExportAttachmentResult = try {
        withContext(ioDispatcher) { saveTo(attachmentId, File(documentUri)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AttachmentViewException) {
        Logger.w(TAG, "Export refused: ${e.reason.name}")
        ExportAttachmentResult.Refused(refusalOf(e.reason))
    } catch (e: IOException) {
        Logger.w(TAG, "Export failed: ${e.javaClass.simpleName}")
        ExportAttachmentResult.Refused(ExportRefusal.FAILED)
    }

    override suspend fun finished(handover: ExportHandover) = Unit

    private suspend fun saveTo(attachmentId: String, target: File): ExportAttachmentResult {
        val item = item(attachmentId)?.takeIf { it.whole } ?: return ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)
        if (ExportAction.SAVE !in item.decide(sniffed = null).actions) return ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)
        val directory = target.absoluteFile.parentFile ?: throw IOException("No folder")
        val partial = Files.createTempFile(directory.toPath(), TEMP_PREFIX, TEMP_SUFFIX).toFile()
        try {
            Quarantine.mark(partial)
            open(item.row).use { source -> partial.outputStream().use { copy(source, it) } }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            partial.delete()
        }
        return ExportAttachmentResult.Saved
    }

    private class Item(val row: AttachmentEntity, val kind: AttachmentKind, val conversation: ConversationType, val viewOnce: Boolean) {
        val whole: Boolean get() = row.readability() == Readability.WHOLE

        val storedSniffedType: SniffedType? get() = SniffedType.entries.firstOrNull { it.mediaType == row.sniffedType }

        fun decide(sniffed: SniffedType?): ExportOptions {
            val state = TransferState.entries.firstOrNull { it.name == row.transferState } ?: return ExportOptions.NONE
            return ExportPolicy.decide(kind, row.mediaType, sniffed, row.filename, conversation, state, viewOnce)
        }
    }

    private suspend fun item(attachmentId: String): Item? {
        val row = store.item(attachmentId) ?: return null
        val kind = AttachmentKind.entries.firstOrNull { it.name == row.kind } ?: return null
        val message = messages.get().getMessageById(row.messageId) ?: return null
        val conversation = conversations.get().getConversationById(message.conversationId)
            ?.let { found -> ConversationType.entries.firstOrNull { it.name == found.type } } ?: return null
        return Item(row, kind, conversation, message.viewOnce)
    }

    private fun open(row: AttachmentEntity): BufferedSource = BlobPlaintextSource.open(row, store, cipher).buffer()

    private fun sniff(source: BufferedSource, size: Long): SniffedType {
        val head = source.peek().readByteArray(minOf(size, MediaSniffer.HEAD_SIZE.toLong()))
        return MediaSniffer.sniff(head).also { head.fill(0) }
    }

    private fun copy(source: BufferedSource, output: OutputStream) {
        val buffer = Buffer()
        while (source.read(buffer, COPY_BYTES) != -1L) buffer.writeTo(output)
        output.flush()
    }

    private fun refusalOf(reason: AttachmentViewException.Reason): ExportRefusal = when (reason) {
        AttachmentViewException.Reason.SESSION_CLOSED -> ExportRefusal.LOCKED
        AttachmentViewException.Reason.MISSING, AttachmentViewException.Reason.NOT_AVAILABLE -> ExportRefusal.NOT_AVAILABLE
        AttachmentViewException.Reason.TYPE_MISMATCH -> ExportRefusal.NOT_OFFERED
        AttachmentViewException.Reason.CORRUPT, AttachmentViewException.Reason.STALLED, AttachmentViewException.Reason.UNDECODABLE -> ExportRefusal.FAILED
    }

    private companion object {
        const val TAG = "AttachmentExport"
        const val COPY_BYTES = 64L * 1024
        const val TEMP_PREFIX = ".nyx-save-"
        const val TEMP_SUFFIX = ".part"
    }
}
