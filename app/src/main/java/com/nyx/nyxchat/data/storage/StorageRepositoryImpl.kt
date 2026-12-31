package com.nyx.nyxchat.data.storage

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.dao.RemovableMediaRow
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MessageControlOps
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.storage.AutoDeleteResult
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.ClearChatResult
import com.nyx.nyxchat.domain.storage.MediaRemoval
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.storage.StorageRepository
import com.nyx.nyxchat.domain.storage.StorageTotals
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [StorageRepository] over the message tables and the attachment files.
 *
 * Sizes: the total of the media is a walk over `attachments/` (it also counts files no row names
 * yet and every `.part`); a chat's media is the on-disk length of the files its items name. The
 * `padded_size` column is the blob's length without the envelope and says nothing of a partial
 * download, so it is not summed. A chat's message count is a database count.
 *
 * Removing media never touches a message row. A received item the mediator still holds (under
 * `BLOB_RETENTION_MS`) goes back to `REMOTE` with its blob key, so a tap fetches it again; our own
 * item, and a received one past that, ends `EXPIRED` ("no longer available"). Auto-delete and a clear follow the exclusions of
 * `AUTO_DELETABLE_MESSAGE` and `CLEARABLE_MESSAGE` in the message DAO.
 */
@Singleton
class StorageRepositoryImpl @Inject constructor(
    private val attachmentDao: AttachmentDao,
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val files: AttachmentFileStore,
    private val footprint: StorageFootprint,
    private val transaction: DatabaseTransactionRunner,
    private val outgoing: Lazy<OutgoingAttachments>,
    private val navia: Lazy<NaviaManager>,
    private val compaction: DatabaseCompaction,
    private val clock: StorageClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : StorageRepository {

    override suspend fun totals(): StorageTotals = withContext(ioDispatcher) {
        StorageTotals(
            messagesBytes = footprint.databaseBytes(),
            mediaBytes = files.attachmentsBytes(),
            cacheBytes = footprint.cacheBytes() + files.tmpBytes(),
        )
    }

    override suspend fun chatUsages(): List<ChatStorageUsage> {
        val counts = messageDao.getMessageCounts().associate { it.conversationId to it.messageCount }
        val bytes = mediaBytesByConversation()
        return conversationDao.getVisibleConversations().first()
            .map { entity ->
                val domain = ConversationMapper.toDomainModel(entity)
                ChatStorageUsage(
                    conversationId = entity.id,
                    name = domain.displayName,
                    type = domain.type,
                    messageCount = counts[entity.id] ?: 0,
                    mediaBytes = bytes[entity.id] ?: 0L,
                )
            }
            .filter { it.messageCount > 0 || it.mediaBytes > 0 }
            .sortedWith(compareByDescending<ChatStorageUsage> { it.mediaBytes }.thenByDescending { it.messageCount })
    }

    override suspend fun chatUsage(conversationId: String): ChatStorageUsage? {
        val entity = conversationDao.getConversationById(conversationId) ?: return null
        val domain = ConversationMapper.toDomainModel(entity)
        val counts = messageDao.getMessageCounts().firstOrNull { it.conversationId == conversationId }?.messageCount ?: 0
        return ChatStorageUsage(
            conversationId = entity.id,
            name = domain.displayName,
            type = domain.type,
            messageCount = counts,
            mediaBytes = mediaBytesByConversation()[conversationId] ?: 0L,
        )
    }

    private suspend fun mediaBytesByConversation(): Map<String, Long> = withContext(ioDispatcher) {
        val sizes = HashMap<String, Long>()
        for (row in attachmentDao.getLocalFilesByConversation()) {
            sizes.merge(row.conversationId, files.sizeOf(row.localFile), Long::plus)
        }
        sizes
    }

    override suspend fun removeMedia(olderThan: Long, conversationId: String?): MediaRemoval = withContext(NonCancellable) {
        takeMediaOffPhone(olderThan, conversationId).also { if (it.items > 0) compactBestEffort() }
    }

    private suspend fun takeMediaOffPhone(olderThan: Long, conversationId: String?): MediaRemoval {
        val now = clock.nowMillis()
        val rows = attachmentDao.getRemovableMedia(olderThan, REMOVABLE_STATES, conversationId, now)
        var items = 0
        var bytes = 0L
        val removed = ArrayList<String>(rows.size)
        try {
            for (row in rows) {
                val name = row.localFile ?: continue
                val size = withContext(ioDispatcher) { files.sizeOf(name) }
                // The row first, the file after: a crash in between leaves a file the orphan sweep deletes
                if (attachmentDao.markMediaRemoved(row.id, name, REMOVABLE_STATES, stateAfterRemoval(row, now).name, row.hasBlob) > 0) {
                    removed += name
                    items++
                    bytes += size
                }
            }
        } finally {
            deleteFilesAlways(removed)
        }
        return MediaRemoval(items, bytes)
    }

    /**
     * Our own item, whose blob only the receivers fetch, and a received one past what the mediator
     * keeps, end `EXPIRED` ("no longer available"); only a received one the mediator still holds
     * goes back to `REMOTE` for a new download.
     */
    private fun stateAfterRemoval(row: RemovableMediaRow, now: Long): TransferState {
        if (!row.hasBlob || row.transferState != TransferState.AVAILABLE.name) return TransferState.EXPIRED
        val since = row.uploadedAt ?: row.messageTimestamp
        return if (now - since < AppConstants.Attachments.BLOB_RETENTION_MS) TransferState.REMOTE else TransferState.EXPIRED
    }

    override suspend fun clearChat(conversationId: String): ClearChatResult = withContext(NonCancellable) {
        // A failed message with items is cancelled, which deletes the blobs it uploaded
        var cancelled = 0
        for (id in messageDao.getFailedMessageIdsWithItems(conversationId)) {
            if (outgoing.get().cancel(id)) cancelled++
        }
        val names = ArrayList<String>()
        val packed = ArrayList<String>()
        val now = clock.nowMillis()
        val deleted = transaction {
            val rows = messageDao.getClearableMessages(conversationId, now)
            MessageControlOps.tombstoneReceived(messageDao, rows, now)
            MessageControlOps.rewriteQuotesOfRemoved(messageDao, rows)
            rows.forEach { messageDao.deleteSyncCopiesOf(it.conversationId, it.wireId) }
            // Only our own message has a packed copy, under the id it travels under
            packed += rows.filter { it.wireId == it.id }.map { it.id }
            names += messageDao.getClearableItems(conversationId, now).flatMap(TransferStore::filesOf)
            val count = messageDao.deleteClearableMessages(conversationId, now)
            messageDao.clampUnreadCount(conversationId)
            count
        }
        val bytes = withContext(ioDispatcher) { names.sumOf { files.sizeOf(it) } }
        deleteFilesAlways(names)
        removePacked(packed)
        if (deleted > 0) compactBestEffort()
        ClearChatResult(messages = deleted + cancelled, mediaBytes = bytes)
    }

    override suspend fun autoDelete(olderThan: Long): AutoDeleteResult = withContext(NonCancellable) {
        val media = takeMediaOffPhone(olderThan, conversationId = null)
        val names = ArrayList<String>()
        val packed = ArrayList<String>()
        val now = clock.nowMillis()
        val deleted = transaction {
            val rows = messageDao.getAutoDeletableMessages(olderThan, now)
            MessageControlOps.tombstoneReceived(messageDao, rows, now)
            MessageControlOps.rewriteQuotesOfRemoved(messageDao, rows)
            rows.forEach { messageDao.deleteSyncCopiesOf(it.conversationId, it.wireId) }
            // Only our own message has a packed copy, under the id it travels under
            packed += rows.filter { it.wireId == it.id }.map { it.id }
            names += messageDao.getAutoDeletableItems(olderThan, now).flatMap(TransferStore::filesOf)
            val count = messageDao.deleteAutoDeletableMessages(olderThan, now)
            if (count > 0) messageDao.clampUnreadCounts()
            count
        }
        deleteFilesAlways(names)
        removePacked(packed)
        if (deleted > 0 || media.items > 0) compactBestEffort()
        AutoDeleteResult(media, deleted)
    }

    /** The copy of a text is in Navia's store only while Navia is open; a failure here changes nothing for the user. */
    private suspend fun removePacked(ids: List<String>) {
        for (id in ids) {
            try {
                navia.get().removeIfOpen(MessageControlOps.PACKED_CATEGORY, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Navia is closed, or the copy is not there
            }
        }
    }

    private suspend fun compactBestEffort() {
        try {
            compaction.compact()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Database not compacted: ${e.javaClass.simpleName}")
        }
    }

    /** The rows are gone: the files go whatever happens to the caller. */
    private suspend fun deleteFilesAlways(names: List<String>) {
        withContext(NonCancellable) { files.deleteFiles(names) }
    }

    private companion object {
        const val TAG = "StorageRepo"

        /** Finished items: received and downloaded, or our own after the upload. */
        val REMOVABLE_STATES = listOf(TransferState.AVAILABLE.name, TransferState.UPLOADED.name)
    }
}
