package com.nyx.nyxchat.data.attachments.export

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateFormat
import androidx.core.content.FileProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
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
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the exporter needs of an item's message: the kind of its conversation, and whether it is
 * view once, which lets nothing out ([ExportPolicy]).
 */
internal class ExportMessage(val conversation: ConversationType, val viewOnce: Boolean)

/**
 * Takes an item out of the app (`docs/protocols/attachments.md`, "On the device"), as [ExportPolicy] allows: one
 * received and verified, or one this device sent, from its encryption on; never a view-once item:
 *
 * - **"Open with" and "Share"** ([export]) decrypt the item into a copy in [ExportDirectory], under
 *   its sanitised file name or `Nyx <kind> <share time>`, in a folder named at random, and hand out the copy's `content://` URI from
 *   [ExportFileProvider], the claimed type and the sanitised name. [ExportIntents] builds the
 *   intent, which grants read access to that one app. The copy goes when the app returns
 *   ([finished]), 10 minutes after it was written at the latest, and at the app lock.
 * - **"Save to device"** ([writeTo]) streams the plaintext into the document the user created with
 *   SAF `CreateDocument`, which [options] named and typed by what the bytes are
 *   ([SavedDocuments]). Nothing is written anywhere else.
 * - **The checks.** Each call reads the item's row afresh and asks the policy again, whatever the
 *   UI showed. What may go to another app depends on the bytes, so its first bytes are decrypted
 *   and sniffed first, and nothing is written for an action the policy does not offer.
 * - **The session.** The row is read under the session check, every chunk is decrypted under it
 *   ([BlobPlaintextSource]), and a copy is checked against it once more after its last chunk: a
 *   lock at any point leaves no copy behind, and a document whose save it stopped is deleted where
 *   its provider allows.
 *
 * No log line names an item, a file, a URI or a type.
 */
@Singleton
class AttachmentExporter internal constructor(
    private val store: AttachmentViewStore,
    private val conversationOf: suspend (messageId: String) -> ExportMessage?,
    private val cipher: BlobCipher,
    private val directory: ExportDirectory,
    private val uriFor: (File) -> Uri,
    private val shareName: (AttachmentEntity, AttachmentKind, extension: String?) -> String,
    private val openDocument: (Uri) -> OutputStream?,
    private val discardDocument: (Uri) -> Unit,
    private val ioDispatcher: CoroutineDispatcher,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        store: AttachmentViewStore,
        messageDao: Lazy<MessageDao>,
        conversationDao: Lazy<ConversationDao>,
        cipher: BlobCipher,
        directory: ExportDirectory,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        store = store,
        conversationOf = { messageId ->
            messageDao.get().getMessageById(messageId)?.let { message ->
                conversationDao.get().getConversationById(message.conversationId)
                    ?.let { conversation -> ConversationType.entries.firstOrNull { it.name == conversation.type } }
                    ?.let { ExportMessage(it, message.viewOnce) }
            }
        },
        cipher = cipher,
        directory = directory,
        uriFor = { file -> FileProvider.getUriForFile(context, ExportFileProvider.authority(context), file) },
        shareName = { row, kind, extension ->
            val locale = Locale.getDefault()
            ShareFileName.of(
                filename = row.filename,
                extension = extension,
                kindWord = context.getString(kindWordOf(kind)),
                now = Instant.now(),
                zone = ZoneId.systemDefault(),
                locale = locale,
                datePattern = DateFormat.getBestDateTimePattern(locale, "yyyyMMdd HHmm"),
            )
        },
        // "wt": a provider that does not truncate on "w" would keep the tail of what was there
        openDocument = { uri -> context.contentResolver.openOutputStream(uri, "wt") },
        discardDocument = { uri -> DocumentsContract.deleteDocument(context.contentResolver, uri) },
        ioDispatcher = ioDispatcher,
    )

    /**
     * What [attachmentId] offers, with the document a save of it creates ([SavedDocuments]). Its
     * first bytes are decrypted and sniffed when they decide it: for an available item of a direct
     * or group conversation that could go to another app, and for a save whose row holds no
     * sniffed type this build knows. Otherwise the save takes the type the download sniffed.
     *
     * @throws AttachmentViewException when the session is locked, or the item's content does not open
     */
    suspend fun options(attachmentId: String): ExportOptions = withContext(ioDispatcher) {
        val item = item(attachmentId)?.takeIf { it.whole } ?: return@withContext ExportOptions.NONE
        val sniffed = if (item.mayGoToOtherApps()) sniffNow(item) else null
        val options = decide(item, sniffed)
        if (ExportAction.SAVE !in options.actions) return@withContext options
        val saved = sniffed ?: item.storedSniffedType ?: sniffNow(item)
        options.copy(save = SavedDocuments.of(item.kind, item.row.mediaType, saved, item.row.filename))
    }

    /**
     * "Open with" or "Share" of [attachmentId]: decrypts it into a new copy in the export
     * directory, after deleting what expired there.
     *
     * @return the copy's URI, the claimed type and the sanitised name; null, with nothing written,
     *   when the policy does not offer [action] for the item
     * @throws IllegalArgumentException for [ExportAction.SAVE], which is [writeTo]
     * @throws AttachmentViewException when the session is locked or locks before the copy is
     *   complete, the item has no file, or a chunk does not open; the copy is deleted
     * @throws IOException when the copy cannot be written; it is deleted
     */
    suspend fun export(attachmentId: String, action: ExportAction): ExportedFile? {
        require(action != ExportAction.SAVE) { "Save to device writes into the user's document" }
        return withContext(ioDispatcher) {
            directory.expire()
            val item = item(attachmentId)?.takeIf { it.whole && it.mayGoToOtherApps() } ?: return@withContext null
            open(item.row).use { source ->
                if (action !in decide(item, sniff(source, item.row.size)).actions) return@withContext null
                val extension = extensionOf(item.row.mediaType)
                val copy = directory.newFile(extension, shareName(item.row, item.kind, extension))
                try {
                    copy.sink().buffer().use { sink -> sink.writeAll(source) }
                    // A lock after the last chunk leaves no copy either
                    store.requireSession()
                    val uri = uriFor(copy)
                    directory.track(copy, uri)
                    ExportedFile(uri, item.row.mediaType, displayNameOf(item.row))
                } catch (e: Throwable) {
                    directory.discard(copy)
                    throw e
                }
            }
        }
    }

    /**
     * "Save to device" of [attachmentId]: streams its plaintext into [output], which the caller
     * opened and closes.
     *
     * @return false, with nothing written, when the policy does not offer saving the item
     * @throws AttachmentViewException when the session is locked or locks before the end, the item
     *   has no file, or a chunk does not open
     * @throws IOException when [output] cannot be written
     */
    suspend fun writeTo(attachmentId: String, output: OutputStream): Boolean = withContext(ioDispatcher) {
        val source = openForSave(attachmentId) ?: return@withContext false
        source.use { copy(it, output) }
        true
    }

    /**
     * "Save to device" of [attachmentId] into [document], which the user created with SAF
     * `CreateDocument`: the document is opened, written and closed here. A save that does not
     * happen, for any reason, deletes the document where its provider allows, so no empty or partial
     * file stays where the user put it.
     *
     * @return false when the policy does not offer saving the item
     * @throws AttachmentViewException as [writeTo] with a stream does
     * @throws IOException when the document cannot be opened or written
     */
    suspend fun writeTo(attachmentId: String, document: Uri): Boolean = withContext(ioDispatcher) {
        try {
            val source = openForSave(attachmentId)
            if (source == null) {
                discard(document)
                return@withContext false
            }
            source.use { content ->
                val output = openDocument(document) ?: throw IOException("The document has no stream")
                output.use { copy(content, it) }
            }
            true
        } catch (e: Throwable) {
            discard(document)
            throw e
        }
    }

    /** The other app returned from [uri]: its copy is deleted now, with whatever else expired. */
    suspend fun finished(uri: Uri) {
        withContext(ioDispatcher) {
            directory.remove(uri)
            directory.expire()
        }
    }

    /** [attachmentId]'s content when the policy offers saving it, or null. */
    private suspend fun openForSave(attachmentId: String): BufferedSource? {
        val item = item(attachmentId)?.takeIf { it.whole } ?: return null
        if (ExportAction.SAVE !in decide(item, sniffed = null).actions) return null
        return open(item.row)
    }

    /** An item's row, its kind and what its message says, read under the session check. */
    private class Item(val row: AttachmentEntity, val kind: AttachmentKind, val message: ExportMessage) {
        /** Whether its file holds its whole object, under a key. */
        val whole: Boolean get() = row.readability() == Readability.WHOLE

        /**
         * Whether its bytes could still let it go to another app: something is offered without
         * them, and its claim is one that can go. Only then are they decrypted to be sniffed.
         */
        fun mayGoToOtherApps(): Boolean = decide(this, sniffed = null).actions.isNotEmpty() && ExportPolicy.mayGoToOtherApps(kind, row.mediaType)

        /** What the download sniffed its first bytes as; null when it stored nothing, or a type this build does not know. */
        val storedSniffedType: SniffedType? get() = SniffedType.entries.firstOrNull { it.mediaType == row.sniffedType }
    }

    /** [attachmentId]'s row and conversation; null when either is gone or its kind is unknown. */
    private suspend fun item(attachmentId: String): Item? {
        val row = store.item(attachmentId) ?: return null
        val kind = AttachmentKind.entries.firstOrNull { it.name == row.kind } ?: return null
        val message = conversationOf(row.messageId) ?: return null
        return Item(row, kind, message)
    }

    private fun open(row: AttachmentEntity): BufferedSource = BlobPlaintextSource.open(row, store, cipher).buffer()

    /** What [item]'s first bytes are, decrypted for this alone. */
    private fun sniffNow(item: Item): SniffedType = open(item.row).use { source -> sniff(source, item.row.size) }

    /** What the first bytes of [source] are; they stay in its buffer for the copy. */
    private fun sniff(source: BufferedSource, size: Long): SniffedType {
        val head = source.peek().readByteArray(minOf(size, MediaSniffer.HEAD_SIZE.toLong()))
        return MediaSniffer.sniff(head).also { head.fill(0) }
    }

    private fun copy(source: BufferedSource, output: OutputStream) {
        val buffer = Buffer()
        while (source.read(buffer, COPY_BYTES) != -1L) buffer.writeTo(output)
        output.flush()
    }

    private fun discard(document: Uri) {
        try {
            discardDocument(document)
        } catch (e: Exception) {
            // A provider that cannot delete keeps the document; the type only
            Logger.w(TAG, "Unsaved document not deleted: ${e.javaClass.simpleName}")
        }
    }

    private fun displayNameOf(row: AttachmentEntity): String = FilenameSanitizer.sanitize(row.filename ?: FilenameSanitizer.FALLBACK)

    /** The copy's extension, from the claimed type: one the policy can let go to another app, or none. */
    private fun extensionOf(claimedType: String): String? = EXTENSIONS[claimedType]

    private companion object {
        const val TAG = "AttachmentExporter"

        fun kindWordOf(kind: AttachmentKind): Int = when (kind) {
            AttachmentKind.IMAGE -> R.string.attachment_share_name_photo
            AttachmentKind.VIDEO -> R.string.attachment_share_name_video
            AttachmentKind.VOICE -> R.string.attachment_share_name_voice
            AttachmentKind.FILE -> R.string.attachment_share_name_file
        }

        /** What [item] offers with its first bytes sniffed as [sniffed], or not read for null. */
        fun decide(item: Item, sniffed: SniffedType?): ExportOptions {
            val state = TransferState.entries.firstOrNull { it.name == item.row.transferState } ?: return ExportOptions.NONE
            return ExportPolicy.decide(item.kind, item.row.mediaType, sniffed, item.row.filename, item.message.conversation, state, item.message.viewOnce)
        }

        const val COPY_BYTES = 64L * 1024

        /** The claimed types the policy lets go to another app, by the extension their copy carries. */
        val EXTENSIONS = mapOf(
            SniffedType.PDF.mediaType to "pdf",
            SniffedType.TEXT.mediaType to "txt",
            SniffedType.DOCX.mediaType to "docx",
            SniffedType.XLSX.mediaType to "xlsx",
            SniffedType.PPTX.mediaType to "pptx",
            SniffedType.ODT.mediaType to "odt",
            SniffedType.ODS.mediaType to "ods",
            SniffedType.ODP.mediaType to "odp",
            SniffedType.ODG.mediaType to "odg",
            SniffedType.JPEG.mediaType to "jpg",
            SniffedType.PNG.mediaType to "png",
            SniffedType.MP4.mediaType to "mp4",
            SniffedType.M4A.mediaType to "m4a",
        )
    }
}
