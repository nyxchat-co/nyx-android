package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.DecryptedMedia
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.ExpiryResult
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.repository.ViewOnceOpen
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MessageLifetimeRepository] over Room.
 *
 * ## Expiry
 * A message's clock is `expires_at`, set by the write that starts it: our own message when the
 * mediator takes it ([MessageDao.transitionStatus]), a received one when it is read
 * ([MessageDao.markIncomingAsRead]). The sweep removes the due rows [BATCH] at a time. Each batch is
 * one transaction that
 * 1. collects the file names of the items,
 * 2. leaves a tombstone for a received message, kept [MessageControlOps.TOMBSTONE_RETENTION_MS], so a resend after a
 *    ratchet reset cannot bring it back,
 * 3. blanks the snippet in the rows that quote it,
 * 4. deletes the row, and with it the items, previews, recipients, thumbnail and reactions by foreign
 *    key, and the control-outbox rows that name it,
 * 5. clamps the unread counts.
 *
 * After the commit, and whatever happens to the caller, the files go, the image cache and the
 * export directory are emptied (a decrypted copy of a deleted item must not outlive it), and the
 * packed copy in Navia's store is removed. Nothing is sent: the peer runs the same clock, and a
 * `blob-delete` on expiry would tell the mediator when it was read.
 *
 * ## View once
 * [openViewOnce] is one compare-and-set on `viewed_at` before the item is decrypted. [consumeViewOnce]
 * deletes the item and its file and keeps the row as the "Opened" line. A look that was opened and
 * never closed (a kill, a lock) is finished by [consumeViewOnceBacklog], which leaves a message the
 * viewer of this process is still on.
 */
@Singleton
class MessageLifetimeRepositoryImpl internal constructor(
    private val messageDao: MessageDao,
    private val attachmentDao: AttachmentDao,
    private val transaction: DatabaseTransactionRunner,
    private val control: MessageControlRepository,
    private val clock: StorageClock,
    private val deleteFiles: suspend (List<String>) -> Unit,
    private val clearDecrypted: suspend () -> Unit,
    private val removePacked: suspend (String) -> Unit,
    private val inFlight: SendsInFlight = SendsInFlight(),
) : MessageLifetimeRepository {

    @Inject
    constructor(
        messageDao: MessageDao,
        attachmentDao: AttachmentDao,
        transaction: DatabaseTransactionRunner,
        control: MessageControlRepository,
        clock: StorageClock,
        files: AttachmentFileStore,
        decryptedMedia: DecryptedMedia,
        naviaManager: Lazy<NaviaManager>,
        inFlight: SendsInFlight,
    ) : this(
        messageDao,
        attachmentDao,
        transaction,
        control,
        clock,
        deleteFiles = { files.deleteFiles(it) },
        clearDecrypted = decryptedMedia::clear,
        removePacked = { id -> naviaManager.get().removeIfOpen(PACKED_CATEGORY, id) },
        inFlight = inFlight,
    )

    /** The view-once messages this process has opened and not yet consumed: the viewer is on one, so the backlog sweep leaves it. */
    private val inView: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun observeNextExpiry(): Flow<Long?> = messageDao.observeNextExpiry().endOnLock()

    override fun observeViewOnceBacklog(): Flow<Int> = messageDao.observeViewOnceBacklog().endOnLock()

    override suspend fun startMissingClocks() {
        messageDao.startClocksOfSentCopies()
    }

    override suspend fun expireDue(): ExpiryResult {
        val now = clock.nowMillis()
        var expired = 0
        var skipped = 0
        while (true) {
            val found = messageDao.getDueMessages(now, BATCH)
            if (found.isEmpty()) break
            // A row a send attempt holds is left to it: it may be the send of a message that waited, which a delete would cut off
            val due = found.filterNot { it.status == MessageStatus.SENDING.name && inFlight.holds(it.id) }
            skipped += found.size - due.size
            if (due.isEmpty()) break
            val names = ArrayList<String>()
            var hadItems = false
            transaction {
                for (row in due) {
                    val items = attachmentDao.getAttachmentsForMessage(row.id)
                    if (items.isNotEmpty()) hadItems = true
                    names += items.flatMap(TransferStore::filesOf)
                }
                MessageControlOps.removeRows(messageDao, due, now)
                for (conversationId in due.map { it.conversationId }.distinct()) messageDao.clampUnreadCount(conversationId)
            }
            expired += due.size
            afterCommit(names, hadItems, due)
            if (found.size < BATCH || due.size < found.size) break
        }
        runCatching { control.pruneExpired() }.onFailure { if (it is CancellationException) throw it }
        val heldBack = messageDao.countHeldBack(now) + skipped
        if (expired > 0 || heldBack > 0) Logger.d(TAG, "Expiry pass removed $expired message(s), $heldBack held back")
        return ExpiryResult(expired = expired, heldBack = heldBack)
    }

    /** What follows the commit of a batch: it runs to the end even when the caller is cancelled. */
    private suspend fun afterCommit(names: List<String>, hadItems: Boolean, rows: List<MessageEntity>) = withContext(NonCancellable) {
        try {
            deleteFiles(names)
            if (hadItems) clearDecrypted()
        } catch (e: Exception) {
            Logger.e(TAG, "Expired files were not all removed: ${e.javaClass.simpleName}")
        }
        // Best effort: the copy of a text is in Navia's store only while Navia is open
        for (row in rows) {
            try {
                removePacked(row.id)
            } catch (e: Exception) {
                // Nothing to do: the copy is not there, or Navia is closed
            }
        }
    }

    override suspend fun openViewOnce(messageId: String): ViewOnceOpen {
        // Registered before the commit: the write is what makes the row match the backlog sweep, which
        // runs on another thread and must already find the viewer on it
        val registered = inView.add(messageId)
        var opened = false
        try {
            opened = messageDao.markViewed(messageId, clock.nowMillis()) > 0
        } finally {
            // Refused, or the write did not finish: this call put no viewer on the message (a look already
            // open keeps its mark)
            if (!opened && registered) inView -= messageId
        }
        return if (opened) ViewOnceOpen.OPENED else ViewOnceOpen.REFUSED
    }

    override suspend fun consumeViewOnce(messageId: String) {
        inView -= messageId
        val names = transaction {
            val names = attachmentDao.getAttachmentsForMessage(messageId).flatMap(TransferStore::filesOf)
            attachmentDao.deletePreviewsForMessage(messageId)
            attachmentDao.deleteForMessage(messageId)
            messageDao.clearViewOnceContent(messageId)
            messageDao.getMessageById(messageId)?.let { MessageControlOps.removeSyncCopyOfMessage(messageDao, it) }
            names
        }
        withContext(NonCancellable) {
            try {
                deleteFiles(names)
                clearDecrypted()
            } catch (e: Exception) {
                Logger.e(TAG, "A consumed view-once file was not removed: ${e.javaClass.simpleName}")
            }
        }
    }

    override suspend fun consumeViewOnceBacklog(): Int {
        val ids = (messageDao.getOpenedViewOnceWithItems() + messageDao.getSentViewOnceReadyToConsume()).distinct().filter { it !in inView }
        for (id in ids) consumeViewOnce(id)
        return ids.size
    }

    companion object {
        private const val TAG = "MESSAGE_LIFETIME"

        /** The Navia category a text message's packed copy is kept in, under the message id ([MessageRepositoryImpl]). */
        private const val PACKED_CATEGORY = "messages"

        /** Rows removed per transaction. */
        const val BATCH = 50
    }
}
