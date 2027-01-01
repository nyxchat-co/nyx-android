package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.DecryptedMedia
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.transfer.MailboxChats
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.WhistleBlobLanes
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.BlobsOf
import com.nyx.nyxchat.domain.repository.ConversationLeftovers
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.RemoteDeleteResult
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MessageDeletionRepository] over Room.
 *
 * ## Deleting leaves no trace
 * [erase] is the one write behind a `message-delete` frame that arrives and a delete for everyone
 * of ours: the row goes, with its items, previews, recipients, thumbnail and reactions by foreign
 * key; the parked ops and the outbox rows that name it go; the rows that quote it lose their
 * snippet; and a tombstone of its wire id stays, kept [MessageControlOps.TOMBSTONE_RETENTION_MS],
 * so a late edit or reaction and a redelivered original are dropped. A received message that was not
 * read lowers the unread count. All of it is in the caller's transaction. The item files are
 * deleted after the commit, and the decrypted caches emptied, as expiry does ([MessageLifetimeRepositoryImpl]).
 *
 * ## Delete for me
 * The row goes ([MessageControlOps.removeRow]); a received message leaves a tombstone, so a
 * redelivery or a resend after a ratchet reset does not bring it back. The control-outbox rows
 * that ask the peers to delete a message of ours stay, even when the placeholder of it goes. A
 * message with a whistle blob still owed a delete on the mediator stays, as it does in a clear
 * ([MessageDao.getIdsHoldingBlobDebt]), and is counted as kept.
 *
 * ## Delete for everyone
 * Every row is removed and the control outbox is told who is owed the delete, in one transaction. A
 * message still scheduled never left the device, so it is cancelled like a delete for me and
 * no delete is queued for it. A
 * message whose descriptor may not have left yet is cancelled first, the way a delete of it was
 * always handled ([OutgoingAttachments.cancel]), and is still owed to its peers, since a failed
 * send may have left the device. Whatever follows the commit, the packed copy in
 * Navia's store, the files and the uploaded blobs, runs to the end even when the caller is
 * cancelled, and a blob that cannot be deleted at once is left to the mediator's retention.
 */
@Singleton
class MessageDeletionRepositoryImpl internal constructor(
    private val messageDao: MessageDao,
    private val attachmentDao: AttachmentDao,
    private val conversationDao: ConversationDao,
    private val groupMemberDao: GroupMemberDao,
    private val outboxDao: MessageControlOutboxDao,
    private val outgoingAttachments: OutgoingAttachments,
    private val transaction: DatabaseTransactionRunner,
    private val clock: StorageClock,
    private val deleteFiles: suspend (List<String>) -> Unit,
    private val clearDecrypted: suspend () -> Unit,
    private val removePacked: suspend (String) -> Unit,
    private val deleteBlobs: suspend (List<String>) -> Unit,
    private val deleteWhistleBlobs: suspend (conversationId: String, blobIds: List<String>) -> Unit = { _, _ -> },
    private val clearNotifications: (Set<NotificationKind>) -> Unit = {},
    private val mailboxDidOf: suspend (conversationId: String) -> String? = { null },
    private val devices: PeerDevices = PeerDevices.None,
    private val deleteMailboxBlobs: suspend (did: String, blobIds: List<String>) -> Unit = { _, _ -> },
    private val awaitsMailbox: suspend (conversationId: String) -> Boolean = { false },
) : MessageDeletionRepository {

    @Inject
    constructor(
        messageDao: MessageDao,
        attachmentDao: AttachmentDao,
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
        outboxDao: MessageControlOutboxDao,
        outgoingAttachments: OutgoingAttachments,
        transaction: DatabaseTransactionRunner,
        clock: StorageClock,
        files: AttachmentFileStore,
        decryptedMedia: DecryptedMedia,
        naviaManager: Lazy<NaviaManager>,
        grants: Lazy<BlobGrants>,
        whistleLanes: Lazy<WhistleBlobLanes>,
        mailboxChats: Lazy<MailboxChats>,
        notificationsClearer: Lazy<IncomingNotificationsClearer>,
        devices: PeerDevices,
    ) : this(
        messageDao,
        attachmentDao,
        conversationDao,
        groupMemberDao,
        outboxDao,
        outgoingAttachments,
        transaction,
        clock,
        deleteFiles = { files.deleteFiles(it) },
        clearDecrypted = decryptedMedia::clear,
        removePacked = { id -> naviaManager.get().removeIfOpen(PACKED_CATEGORY, id) },
        deleteBlobs = { blobIds -> blobIds.forEach { grants.get().delete(it) } },
        // A whistle thread's blob, and a mailbox chat's, is the account's own: its delete goes on that account's link, never the main socket
        deleteWhistleBlobs = { conversationId, blobIds ->
            whistleLanes.get().laneOf(conversationId)?.let { lane -> blobIds.forEach { lane.grants.delete(it) } }
        },
        clearNotifications = { notificationsClearer.get().clearIncoming(it) },
        mailboxDidOf = { mailboxChats.get().mailboxDidOf(it) },
        devices = devices,
        deleteMailboxBlobs = { did, blobIds ->
            whistleLanes.get().laneOfMailbox(did)?.let { lane -> blobIds.forEach { lane.grants.delete(it) } }
        },
        awaitsMailbox = { mailboxChats.get().awaitsMailbox(it) },
    )

    override suspend fun applyDelete(conversationId: String, authorDid: String, wireIds: List<String>): RemoteDeleteResult = withContext(NonCancellable) {
        val now = clock.nowMillis()
        val gone = Gone()
        var erased = 0
        var tombstoned = 0
        transaction {
            for (wireId in wireIds) {
                val row = messageDao.findBySenderAndWireId(authorDid, wireId)
                when {
                    row == null -> {
                        MessageControlOps.writeTombstone(messageDao, conversationId, authorDid, wireId, now)
                        tombstoned++
                    }
                    row.conversationId != conversationId || !MessageControlOps.isTargetable(row) -> Unit
                    else -> if (erase(row, now, gone)) erased++
                }
            }
            MessageControlOps.removeSyncCopies(messageDao, gone.copies)
        }
        afterCommit(gone)
        if (erased > 0 || tombstoned > 0) Logger.d(TAG, "Delete from a peer: erased=$erased tombstoned=$tombstoned")
        RemoteDeleteResult(erased = erased, tombstoned = tombstoned)
    }

    override suspend fun deleteForMe(conversationId: String, messageIds: List<String>): DeleteForMeResult = withContext(NonCancellable) {
        val now = clock.nowMillis()
        // A whistle source's item whose blob is still owed a delete keeps its row, as a clear does:
        // the row carries the debt, and a fetch report or the blob delete finds it there
        val indebted = messageIds.distinct().chunked(ID_CHUNK).flatMap { messageDao.getIdsHoldingBlobDebt(conversationId, it, now) }.toSet()
        val rows = rowsOf(conversationId, messageIds).filter { it.type != MessageType.SYSTEM.name }
        val kept = rows.count { it.id in indebted }
        val removable = rows.filter { it.id !in indebted }
        // A message of ours still being sent stops first: its uploads are cancelled with their blobs
        var removed = 0
        for (row in removable) {
            // ...and so is one waiting for its time, whose preparation runs ahead of it
            if (isOurs(row) && row.status in STOPPABLE_FROM && outgoingAttachments.hasItems(row.id) && outgoingAttachments.cancel(row.id)) removed++
        }

        val gone = Gone()
        transaction {
            val found = ArrayList<MessageEntity>()
            for (stale in removable) {
                // Gone already: cancelled just now, or removed by another path
                val row = messageDao.getMessageById(stale.id) ?: continue
                val items = attachmentDao.getAttachmentsForMessage(row.id)
                if (items.isNotEmpty()) gone.hadItems = true
                gone.files += items.flatMap(TransferStore::filesOf)
                gone.packed += row.id
                if (!isOurs(row) && row.status != MessageStatus.READ.name) gone.unreadIn += row.conversationId
                found += row
                removed++
            }
            MessageControlOps.removeRows(messageDao, found, now)
            messageDao.clampUnreadCount(conversationId)
        }
        afterCommit(gone)
        DeleteForMeResult(removed = removed, kept = kept)
    }

    override suspend fun deleteForEveryone(conversationId: String, messageIds: List<String>): Int = withContext(NonCancellable) {
        val ids = messageIds.distinct()
        if (ids.isEmpty()) return@withContext 0
        val entity = conversationDao.getConversationById(conversationId) ?: return@withContext 0
        val conversation = ConversationMapper.toDomainModel(entity)
        if (!takesDeleteForEveryone(conversation)) return@withContext 0
        val ourDid = ourDidIn(conversation) ?: return@withContext 0

        val rows = rowsOf(conversationId, ids)
        if (rows.size != ids.size || rows.any { !isEligible(it, ourDid) }) return@withContext 0

        // A message whose descriptor may not have left: cancelled with its blobs, and still owed to the
        // peers, since its descriptor may have reached them (a lost ACK, a fan-out part way). The
        // recipients are read first: cancelling takes the recipient rows with the message.
        val cancelled = HashMap<String, List<String>>()
        // A message still waiting for its time never left the device: it is cancelled, and nobody is told
        val cancelledWaiting = HashSet<String>()
        for (row in rows) {
            if (row.status == MessageStatus.SCHEDULED.name) {
                if (outgoingAttachments.hasItems(row.id) && outgoingAttachments.cancel(row.id)) cancelledWaiting += row.id
                continue
            }
            if (row.status !in CANCELLABLE_FROM || !outgoingAttachments.hasItems(row.id)) continue
            val owed = recipientsOf(conversation, row, ourDid)
            if (outgoingAttachments.cancel(row.id)) cancelled[row.id] = owed
        }

        val now = clock.nowMillis()
        val gone = Gone()
        var deleted = 0
        transaction {
            for (row in rows) {
                if (row.status == MessageStatus.SCHEDULED.name) {
                    if (row.id in cancelledWaiting || messageDao.deleteScheduled(row.id) > 0) deleted++
                    continue
                }
                // A cancelled message is gone with its blobs; the peers that may hold its descriptor are still owed the delete
                val cancelledFor = cancelled[row.id]
                if (cancelledFor != null) {
                    messageDao.deleteControlOutboxFor(row.wireSenderId, row.wireId)
                    gone.copies += row
                    gone.packed += row.id
                    for (recipient in cancelledFor) queue(conversationId, row, recipient, now)
                    deleted++
                    continue
                }
                val owed = recipientsOf(conversation, row, ourDid)
                if (!erase(row, now, gone)) continue
                gone.packed += row.id
                for (recipient in owed) queue(conversationId, row, recipient, now)
                deleted++
            }
            MessageControlOps.removeSyncCopies(messageDao, gone.copies)
        }
        afterCommit(gone)
        deleted
    }

    override suspend fun applyDeleteAllFrom(conversationId: String, authorDid: String): RemoteDeleteResult {
        val wireIds = messageDao.getWireIdsBy(conversationId, authorDid)
        if (wireIds.isEmpty()) return RemoteDeleteResult(erased = 0, tombstoned = 0)
        return applyDelete(conversationId, authorDid, wireIds)
    }

    override suspend fun hasQueuedControls(conversationId: String): Boolean = outboxDao.countFor(conversationId) > 0

    override suspend fun leftoversOf(conversationId: String): ConversationLeftovers {
        val row = conversationDao.getConversationById(conversationId)
        // Read while the row stands: once it is gone, nothing says which account uploaded the blobs
        val lane = when {
            row == null -> BlobsOf.Unknown
            row.type == ConversationType.WHISTLE.name -> BlobsOf.WhistleThread
            awaitsMailbox(conversationId) -> BlobsOf.Unknown
            else -> mailboxDidOf(conversationId)?.let { BlobsOf.Mailbox(it) } ?: BlobsOf.MainAccount
        }
        return ConversationLeftovers(blobIds = messageDao.getOwnBlobIds(conversationId).distinct(), hadUnread = (row?.unreadCount ?: 0) > 0, lane = lane)
    }

    override suspend fun clearLeftovers(conversationId: String, leftovers: ConversationLeftovers, withdrawNotifications: Boolean) = withContext(NonCancellable) {
        val gone = Gone()
        when (val lane = leftovers.lane) {
            BlobsOf.MainAccount -> gone.blobIds += leftovers.blobIds
            BlobsOf.WhistleThread -> gone.whistleBlobIds[conversationId] = leftovers.blobIds.toMutableList()
            is BlobsOf.Mailbox -> if (leftovers.blobIds.isNotEmpty()) gone.mailboxBlobIds[lane.did] = leftovers.blobIds
            // A blob nobody can say the account of is left to expire: asked of the wrong one, it would tie the two
            BlobsOf.Unknown -> Unit
        }
        if (withdrawNotifications && leftovers.hadUnread) gone.unreadIn += conversationId
        // Nothing of the conversation's rows is left to delete: the notifications and the blobs only
        withdrawNotifications(gone)
        deleteBlobsOf(gone)
    }

    /** The rows of [conversationId] with one of [messageIds], read in chunks that stay under SQLite's limit on bound variables. */
    private suspend fun rowsOf(conversationId: String, messageIds: List<String>): List<MessageEntity> = messageIds.distinct().chunked(ID_CHUNK).flatMap { messageDao.getMessagesByIds(conversationId, it) }

    /** What a transaction took away, for the work that follows its commit. */
    private class Gone {
        val files = ArrayList<String>()
        val blobIds = ArrayList<String>()

        /** The blobs of whistle threads, by thread: they are deleted by the whistle's own lane. */
        val whistleBlobIds = LinkedHashMap<String, MutableList<String>>()
        val mailboxBlobIds = HashMap<String, List<String>>()
        val packed = ArrayList<String>()

        /** The removed rows whose queued copies go before the commit, read once for them all. */
        val copies = ArrayList<MessageEntity>()

        /** The conversations that lost a received message nobody had read: a notification may still announce it. */
        val unreadIn = LinkedHashSet<String>()
        var hadItems = false
    }

    /**
     * Removes [row] and everything that points at it inside the caller's transaction and notes what
     * it held in [gone]: the row goes with its items, previews, recipients, thumbnail and
     * reactions by foreign key, its quotes lose their snippet, and a tombstone of its wire id stays so a
     * late edit, reaction or redelivery is dropped.
     *
     * @return false when the row was gone already, which changes nothing
     */
    private suspend fun erase(row: MessageEntity, now: Long, gone: Gone): Boolean {
        val items = attachmentDao.getAttachmentsForMessage(row.id)
        // Read while the rows stand: the items go with their message
        val blobIds = if (isOurs(row) && items.isNotEmpty()) attachmentDao.getDeletableBlobIds(row.id) else emptyList()
        if (messageDao.deleteMessageById(row.id) == 0) return false
        if (items.isNotEmpty()) gone.hadItems = true
        gone.files += items.flatMap(TransferStore::filesOf)
        if (blobIds.isNotEmpty()) {
            if (hasOwnBlobLane(row.conversationId)) gone.whistleBlobIds.getOrPut(row.conversationId) { ArrayList() } += blobIds else gone.blobIds += blobIds
        }
        MessageControlOps.writeTombstone(messageDao, row.conversationId, row.wireSenderId, row.wireId, now)
        messageDao.deletePendingOpsFor(row.wireSenderId, row.wireId)
        messageDao.deleteControlOutboxFor(row.wireSenderId, row.wireId)
        gone.copies += row
        MessageControlOps.rewriteQuotes(messageDao, row, null)
        conversationDao.touch(row.conversationId)
        if (!isOurs(row) && row.status != MessageStatus.READ.name) {
            conversationDao.decrementUnreadCount(row.conversationId)
            gone.unreadIn += row.conversationId
        }
        return true
    }

    /** What follows a commit: it runs to the end whatever happens to the caller. */
    private suspend fun afterCommit(gone: Gone) = withContext(NonCancellable) {
        withdrawNotifications(gone)
        try {
            deleteFiles(gone.files)
            if (gone.hadItems) clearDecrypted()
        } catch (e: Exception) {
            Logger.e(TAG, "Files of a deleted message were not all removed: ${e.javaClass.simpleName}")
        }
        // Best effort: the copy of a text is in Navia's store only while Navia is open
        for (id in gone.packed) {
            try {
                removePacked(id)
            } catch (e: Exception) {
                // Nothing to do: the copy is not there, or Navia is closed
            }
        }
        deleteBlobsOf(gone)
    }

    private suspend fun deleteBlobsOf(gone: Gone) {
        if (gone.blobIds.isEmpty() && gone.whistleBlobIds.isEmpty() && gone.mailboxBlobIds.isEmpty()) return
        try {
            // A blob left behind expires with the mediator's retention
            withTimeoutOrNull(BLOB_DELETE_TIMEOUT_MS) {
                if (gone.blobIds.isNotEmpty()) deleteBlobs(gone.blobIds)
                gone.whistleBlobIds.forEach { (conversationId, blobIds) -> deleteWhistleBlobs(conversationId, blobIds) }
                gone.mailboxBlobIds.forEach { (did, blobIds) -> deleteMailboxBlobs(did, blobIds) }
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Blobs of a deleted message were not deleted: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The notifications carry a fixed text and no message, so what is left to take back is the
     * announcement of a message that is gone: a kind's notification goes once no conversation of
     * that kind holds an unread message.
     */
    private suspend fun withdrawNotifications(gone: Gone) {
        if (gone.unreadIn.isEmpty()) return
        try {
            val whistleLost = gone.unreadIn.any { isWhistleThread(it) }
            val chatLost = gone.unreadIn.any { !isWhistleThread(it) }
            val kinds = mutableSetOf<NotificationKind>()
            if (whistleLost && conversationDao.countUnreadNotifying(whistle = true) == 0) kinds += NotificationKind.WHISTLE
            if (chatLost && conversationDao.countUnreadNotifying(whistle = false) == 0) kinds += NotificationKind.CHAT
            if (NotificationKind.CHAT in kinds) kinds += NotificationKind.MESSAGE
            if (kinds.isNotEmpty()) clearNotifications(kinds)
        } catch (e: Exception) {
            Logger.w(TAG, "Notifications of a deleted message were not updated: ${e.javaClass.simpleName}")
        }
    }

    /** Whether the blobs of [conversationId] go by their own lane: a whistle thread's and a mailbox chat's, never the main account's. */
    private suspend fun hasOwnBlobLane(conversationId: String): Boolean = isWhistleThread(conversationId) || mailboxDidOf.invoke(conversationId) != null || awaitsMailbox(conversationId)

    private suspend fun isWhistleThread(conversationId: String): Boolean = conversationDao.getConversationById(conversationId)?.type == ConversationType.WHISTLE.name

    /** Queues the delete of [row] for [recipient]: a message is erased once, so no row of this key is in flight. */
    private suspend fun queue(conversationId: String, row: MessageEntity, recipient: String, now: Long) {
        outboxDao.enqueue(
            MessageControlOutboxEntity(
                kind = ControlOutboxKind.DELETE.name,
                conversationId = conversationId,
                targetSenderDid = row.wireSenderId,
                targetWireId = row.wireId,
                recipientDid = recipient,
                queuedAt = now,
            ),
        )
    }

    /**
     * Who is owed the delete of [row]. A direct chat has its peer. A group owes the recipients the
     * message was sent to who are members now: a member who joined later never had it, and one who
     * left keeps their copy. A message still `SENDING` has no recipient rows until its send claims them, so
     * every current member is owed it.
     */
    private suspend fun recipientsOf(conversation: Conversation, row: MessageEntity, ourDid: String): List<String> = when (conversation.type) {
        ConversationType.GROUP -> {
            val members = devices.fanOut(groupMemberDao.getOtherMemberDids(conversation.id).filter { it != ourDid }).keys
            val sentTo = messageDao.getRecipients(row.id).map { it.recipientDid }.toSet()
            if (sentTo.isEmpty() && row.status == MessageStatus.SENDING.name) members.toList() else members.filter { it in sentTo }
        }
        else -> devices.fanOut(conversation.participants.filter { !it.isCurrentUser }.map { it.userId }.filter { it != ourDid }).keys.toList()
    }

    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupMemberDao.getOurGroupDid(conversation.id)
        else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    }

    private fun takesDeleteForEveryone(conversation: Conversation): Boolean = (conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP) &&
        conversation.status == ConversationStatus.ACTIVE

    /**
     * A message of ours under our current DID in the chat: after a group rejoin an older row sits
     * under the DID we had then, which the peers would refuse a delete from.
     */
    private fun isEligible(row: MessageEntity, ourDid: String): Boolean = row.wireSenderId == ourDid && MessageControlOps.isTargetable(row)

    /** Our own message has the id it travels under as its local id; a received one has a local id of its own. */
    private fun isOurs(row: MessageEntity): Boolean = row.wireId == row.id

    private companion object {
        const val TAG = "MESSAGE_DELETE"

        /** The Navia category a text message's packed copy is kept in, under the message id ([MessageRepositoryImpl]). */
        const val PACKED_CATEGORY = "messages"

        /** Ids per read, under SQLite's limit on bound variables. */
        const val ID_CHUNK = 500

        /** How long the blobs of a deleted message are given to be deleted on the mediator: past it they expire on their own. */
        const val BLOB_DELETE_TIMEOUT_MS = 10_000L

        /** The statuses of a message of ours whose descriptor may not have left: a delete cancels it. */
        val CANCELLABLE_FROM = listOf(MessageStatus.SENDING.name, MessageStatus.FAILED.name)

        /** [CANCELLABLE_FROM] and a message waiting for its time, whose preparation a delete stops and whose files and grants it releases. */
        val STOPPABLE_FROM = CANCELLABLE_FROM + MessageStatus.SCHEDULED.name
    }
}
