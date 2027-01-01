package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The rows the sender's transfer layer reads and writes (`docs/protocols/attachments.md`, "On the device"), in SQLCipher.
 *
 * Built only after the session check: the transfer layer reaches it through `dagger.Lazy`, so a job
 * in a process with no session opens no database.
 */
@Singleton
class TransferStore @Inject constructor(
    private val attachmentDao: AttachmentDao,
    private val messageDao: MessageDao,
    private val transaction: DatabaseTransactionRunner,
    private val mailboxChats: MailboxChats = NoMailboxChats,
    private val linked: LinkedAccount = NoLinkedAccount,
) {
    private class HeldSource {
        val mutex = Mutex()
        var holders = 0
    }

    /** The picked sources that preparations of this process hold or wait for; a source leaves with its last one. */
    private val heldSources = mutableMapOf<String, HeldSource>()

    /** Whether a preparation holds [source] or waits for it. */
    internal fun isHoldingSource(source: String): Boolean = synchronized(heldSources) { source in heldSources }

    /** Runs [block] once no other preparation holds the picked source [source]. */
    suspend fun <T> holdingSource(source: String, block: suspend () -> T): T {
        val held = synchronized(heldSources) { heldSources.getOrPut(source) { HeldSource() }.also { it.holders++ } }
        try {
            return held.mutex.withLock { block() }
        } finally {
            synchronized(heldSources) { if (--held.holders == 0) heldSources.remove(source) }
        }
    }

    /**
     * What is left to do for the `SENDING` messages, from [unfinished]. The note to self is counted
     * apart ([notes]): it is prepared and kept on this device, and needs no network. So is a
     * scheduled message's preparation ([scheduled]): it is prepared when it is scheduled and
     * uploaded only once its send moves it to `SENDING`.
     */
    class UnfinishedWork(
        /** Some item of a message with a recipient still has to be prepared. */
        val preparing: Boolean,
        /** Some item is prepared and still to upload, or some message has every item uploaded and its descriptor still to send. */
        val uploadable: Boolean,
        /** About how many bytes the uploads still to start or finish move. */
        val uploadBytes: Long,
        /** Some message with a recipient has work left: a job for it needs a network. */
        val sends: Boolean,
        /** Some message of the note to self has an item still to prepare or to keep. */
        val notes: Boolean,
        /** Some `SCHEDULED` message has an item still to prepare: it is prepared and kept, and needs no network. */
        val scheduled: Boolean = false,
        /** Some item is still to prepare or upload; false while only descriptors are unsent. */
        val itemsLeft: Boolean = true,
    )

    /**
     * The transfer queue of [lane]: the id of each `SENDING` message with an item to prepare, upload or send, oldest first;
     * only those of [conversationId] when it is given.
     */
    /** The messages of an act on several chats that wait for their turn, which no job takes before it. */
    private val held = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun hold(messageId: String) {
        held += messageId
    }

    fun isHeld(messageId: String): Boolean = messageId in held

    fun release(messageId: String) {
        held -= messageId
    }

    private suspend fun sendingItems(): List<AttachmentEntity> = attachmentDao.getItemsOfSendingMessages(OUTGOING_STATES).filterNot { it.messageId in held }

    suspend fun queue(lane: TransferLane = TransferLane.MAIN, conversationId: String? = null): List<String> = sendingItems().inConversation(conversationId).map { it.messageId }.distinct().filter { laneOf(it) == lane }

    /**
     * The scheduled messages with an item to prepare, oldest first. Only the preparation reads
     * them: no upload, grant or descriptor is ever made for a `SCHEDULED` message, so nothing of it
     * reaches the mediator or the blob store before its time.
     */
    suspend fun scheduledQueue(lane: TransferLane = TransferLane.MAIN, conversationId: String? = null): List<String> = attachmentDao.getItemsOfScheduledMessages(listOf(TransferState.PREPARING.name)).inConversation(conversationId).map { it.messageId }.distinct().filter { laneOf(it) == lane }

    /** The conversations of [lane] with a message in [queue] or [scheduledQueue]. */
    suspend fun queuedConversations(lane: TransferLane): Set<String> {
        val items = sendingItems() + attachmentDao.getItemsOfScheduledMessages(listOf(TransferState.PREPARING.name))
        return items.filter { laneOf(it.messageId) == lane }.map { it.conversationId }.toSet()
    }

    private fun List<AttachmentEntity>.inConversation(conversationId: String?) = if (conversationId == null) this else filter { it.conversationId == conversationId }

    /** [queue] of [lane] summed up, or null when nothing is left. */
    suspend fun unfinished(lane: TransferLane = TransferLane.MAIN): UnfinishedWork? {
        val all = sendingItems().filter { laneOf(it.messageId) == lane }
        val scheduled = scheduledQueue(lane).isNotEmpty()
        if (all.isEmpty() && !scheduled) return null
        val noteMessages = all.map { it.messageId }.distinct().filter { staysLocal(it) }.toSet()
        val items = all.filter { it.messageId !in noteMessages }
        val pending = items.filter { it.transferState != TransferState.UPLOADED.name }
        val toSend = items.groupBy { it.messageId }.values.any { message -> message.all { it.transferState == TransferState.UPLOADED.name } }
        return UnfinishedWork(
            preparing = pending.any { it.transferState == TransferState.PREPARING.name },
            uploadable = toSend || pending.any { it.transferState != TransferState.PREPARING.name },
            uploadBytes = pending.sumOf { item -> (NyxBlob.ciphertextSize(paddedSizeOf(item)) - item.transferredBytes).coerceAtLeast(0) },
            sends = items.isNotEmpty(),
            notes = noteMessages.isNotEmpty(),
            scheduled = scheduled,
            itemsLeft = pending.isNotEmpty(),
        )
    }

    suspend fun message(messageId: String): MessageEntity? = messageDao.getMessageById(messageId)

    /** The kind of conversation [messageId] is in, or null when the message or its conversation is gone, or the kind is unknown. */
    suspend fun conversationTypeOf(messageId: String): ConversationType? {
        val type = messageDao.getConversationTypeOfMessage(messageId) ?: return null
        return ConversationType.entries.firstOrNull { it.name == type }
    }

    /** Whether [messageId] is a note whose attachments stay on this device: the account has no other device to tell, or it is at Maximum. */
    suspend fun staysLocal(messageId: String): Boolean = conversationTypeOf(messageId) == ConversationType.NOTE_TO_SELF && !linked.sharesNoteAttachments()

    /** The lane [messageId] is in: its conversation's, which is the whistle lane for a whistle thread and for a chat on a mailbox ([MailboxChats]). */
    suspend fun laneOf(messageId: String): TransferLane {
        val lane = TransferLane.of(conversationTypeOf(messageId))
        if (lane != TransferLane.MAIN) return lane
        val conversationId = messageDao.getMessageById(messageId)?.conversationId ?: return lane
        return if (mailboxChats.isMailboxChat(conversationId)) TransferLane.WHISTLE else lane
    }

    /**
     * The items whose blob is still to delete on the mediator once a whistle gateway fetched it
     * (`peer_delete_state` `PENDING`), oldest message first.
     */
    suspend fun pendingBlobDeletes(): List<AttachmentEntity> = attachmentDao.getItemsInDeleteState(PeerDeleteState.PENDING.name)

    /** Records that [itemId]'s blob needs no more deleting, by compare-and-set from `PENDING`; true when it moved. */
    suspend fun blobDeleteDone(itemId: String): Boolean = attachmentDao.transitionDeleteState(itemId, PeerDeleteState.PENDING.name, PeerDeleteState.DONE.name) > 0

    suspend fun items(messageId: String): List<AttachmentEntity> = attachmentDao.getAttachmentsForMessage(messageId)

    /** The blobs of [messageId] the mediator may still be asked to drop. */
    suspend fun deletableBlobs(messageId: String): List<String> = attachmentDao.getDeletableBlobIds(messageId)

    suspend fun item(itemId: String): AttachmentEntity? = attachmentDao.getAttachment(itemId)

    /**
     * Writes [item] as it now is, by compare-and-set: only while its row is still in the state
     * [from], the one its writer last stored or read, and its message is still `SENDING`, or
     * `SCHEDULED` for the preparation that runs ahead of the send. So a
     * preparer or an uploader that is late never brings back an item that a permanent failure, a
     * cancel or a delete moved meanwhile.
     *
     * [preview], an image's thumbnail, is stored with the row in the same transaction.
     *
     * The row's `conversation_id` and `message_timestamp` stay as they are stored: they copy the
     * message's own, which a fold or a reschedule moves, so a writer's older read never restores them.
     *
     * @return false, writing nothing, when the row is gone or no longer the writer's
     */
    suspend fun update(item: AttachmentEntity, from: String, preview: AttachmentPreviewEntity? = null): Boolean = transaction { write(item, from, preview) }

    /**
     * Whether [messageId], one of ours, holds an object the account was granted in a chat this linked device has on a mailbox: queued
     * before that chat's blobs went by the mailbox. The mailbox names neither its target nor its blob.
     */
    suspend fun holdsAccountBlobs(messageId: String): Boolean = accountBlobs(messageId).isNotEmpty()

    /**
     * Takes each such item back to `PREPARING` from this device's own copy, to be encrypted under a fresh key and uploaded by the mailbox,
     * and leaves the old object to expire; true when one moved.
     */
    suspend fun encryptAccountBlobsAgain(messageId: String): Boolean {
        val theirs = accountBlobs(messageId)
        if (theirs.isEmpty()) return false
        return transaction {
            theirs.count { item ->
                val again = item.copy(
                    transferState = TransferState.PREPARING.name,
                    sourceUri = item.localFile,
                    localFile = null,
                    digest = null,
                    blobId = null,
                    uploadUrl = null,
                    uploadedAt = null,
                    transferredBytes = 0,
                )
                write(again, from = item.transferState, preview = null)
            } > 0
        }
    }

    private suspend fun accountBlobs(messageId: String): List<AttachmentEntity> {
        if (!linked.isLinkedDevice()) return emptyList()
        val granted = attachmentDao.getAttachmentsForMessage(messageId).filter { it.blobId != null && !UploadSession.byMailbox(it.uploadUrl) }
        val conversationId = granted.firstOrNull()?.conversationId ?: return emptyList()
        return if (mailboxChats.isMailboxChat(conversationId)) granted else emptyList()
    }

    private suspend fun write(item: AttachmentEntity, from: String, preview: AttachmentPreviewEntity?): Boolean {
        val row = attachmentDao.getAttachment(item.id) ?: return false
        if (row.transferState != from || messageDao.getMessageById(row.messageId)?.status !in WRITABLE_MESSAGE_STATES) return false
        if (attachmentDao.updateAttachment(item.copy(conversationId = row.conversationId, messageTimestamp = row.messageTimestamp)) == 0) return false
        preview?.let { attachmentDao.insertPreview(it) }
        return true
    }

    /**
     * Sets the file [itemId] is encrypted into, or takes it back, on its row as it now is, while it is `PREPARING`.
     * The rest of the row stays as stored: another preparation may have given it a copy to read ([encrypted]).
     */
    suspend fun nameFile(itemId: String, localFile: String?): Boolean = transaction {
        val row = attachmentDao.getAttachment(itemId) ?: return@transaction false
        write(row.copy(localFile = localFile), from = TransferState.PREPARING.name, preview = null)
    }

    /**
     * The other `PREPARING` items that are to read the picked source of [item], of the same kind and in chats with
     * people: one share sent to several chats. A copy of [item]'s ciphertext stands in for the source in each
     * ([encrypted]). None for a whistle thread's item, on either side: it is prepared to a geometry of its own.
     * [item]'s own message may be gone by now, deleted while it was prepared: the others still take their copy.
     */
    suspend fun sameSourceAs(item: AttachmentEntity): List<String> {
        val source = pickedSourceOf(item) ?: return emptyList()
        if (conversationTypeOf(item.messageId) == ConversationType.WHISTLE) return emptyList()
        return attachmentDao.getPreparingFrom(source, item.kind)
            .filter { it.id != item.id && conversationTypeOf(it.messageId).let { type -> type != null && type != ConversationType.WHISTLE } }
            .map { it.id }
    }

    /**
     * @property stored whether the item itself moved to `ENCRYPTED`
     * @property unused the files no row names now: copies no item took
     */
    class Encrypted(val stored: Boolean, val unused: List<String>)

    /**
     * [item] as its preparation from [source] left it, stored as [update] does from `PREPARING`, and in the same
     * transaction each of [copies], a copy of its file by the id of an item [sameSourceAs] named, takes the place of
     * [source] in that item: the copy's name, [item]'s key and padded size, which read it, what the preparation found
     * of the content, and [preview]. The copies are given whether or not [item] itself is still wanted, so a message
     * cancelled or deleted while it was prepared takes nothing from the others.
     */
    suspend fun encrypted(item: AttachmentEntity, source: String?, preview: AttachmentPreviewEntity?, copies: Map<String, String>): Encrypted = transaction {
        val stored = write(item, from = TransferState.PREPARING.name, preview = preview)
        val unused = copies.filterNot { (id, copy) ->
            val row = attachmentDao.getAttachment(id)?.takeIf { it.sourceUri == source } ?: return@filterNot false
            val pointed = row.copy(
                mediaType = item.mediaType,
                size = item.size,
                paddedSize = item.paddedSize,
                width = item.width,
                height = item.height,
                durationMs = item.durationMs,
                blobKey = item.blobKey?.copyOf(),
                sourceUri = copy,
            )
            write(pointed, from = TransferState.PREPARING.name, preview = preview?.copy(attachmentId = id))
        }.values
        Encrypted(stored, unused.toList())
    }

    /**
     * A permanent failure: the message moves `SENDING → FAILED` by compare-and-set,
     * and then its items still on their way move to `FAILED`, in one transaction. A scheduled
     * message, whose preparation failed, moves `SCHEDULED → FAILED` the same way, with a time no later
     * than now and the schedule it had, which keeps the outbox from sending it ahead of its time
     * ([MessageDao.failScheduled]). A message a receipt, a cancel or
     * another failure moved first is left as it is.
     *
     * @return whether the message moved
     */
    suspend fun failMessage(messageId: String): Boolean = transaction {
        val sending = messageDao.transitionStatus(messageId, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name) > 0
        val scheduled = !sending && messageDao.failScheduled(messageId, System.currentTimeMillis()) > 0
        // A scheduled message's time came down to now: its items copy it, as they do on a claim or a reschedule
        if (scheduled) messageDao.getMessageById(messageId)?.let { messageDao.updateItemsMessageTimestamp(messageId, it.timestamp) }
        val moved = sending || scheduled
        if (moved) attachmentDao.transitionItems(messageId, IN_TRANSFER_STATES, TransferState.FAILED.name)
        moved
    }

    /**
     * Keeps [messageId], a message of the note-to-self conversation, as it is on this device
     * (`docs/protocols/attachments.md`, "On the device"): once every item is `ENCRYPTED`, its own file
     * written, the items move `ENCRYPTED → AVAILABLE` and the message `SENDING → SENT`, in one
     * transaction, by compare-and-set. Nothing is uploaded: the items never get a blob id, a grant
     * or an upload target, and no descriptor is built.
     *
     * Refuses any message that is not in a note-to-self conversation, so a message that has a
     * recipient can never be settled without being sent.
     *
     * @return whether the message moved; false, writing nothing, for another kind of message, an
     *   item still to prepare, or a message another writer moved first
     */
    suspend fun keepLocal(messageId: String): Boolean {
        // A conversation keeps its type for life, so it is read before the transaction opens
        if (!staysLocal(messageId)) return false
        return transaction { keepPreparedItems(messageId) }
    }

    private suspend fun keepPreparedItems(messageId: String): Boolean {
        val items = attachmentDao.getAttachmentsForMessage(messageId)
        if (items.isEmpty() || items.any { it.transferState != TransferState.ENCRYPTED.name }) return false
        val moved = messageDao.transitionStatus(messageId, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name) > 0
        if (moved) attachmentDao.transitionItems(messageId, listOf(TransferState.ENCRYPTED.name), TransferState.AVAILABLE.name)
        return moved
    }

    /**
     * Takes back the `FAILED` items of [messageId], a message a resend just claimed from `FAILED`,
     * to the first step each still needs.
     *
     * @return the items as they now are, or an empty list when the message has none
     */
    suspend fun resumeItems(messageId: String): List<AttachmentEntity> = transaction {
        attachmentDao.getAttachmentsForMessage(messageId).map { item ->
            if (item.transferState != TransferState.FAILED.name) return@map item
            item.copy(transferState = firstIncompleteStep(item).name).also { attachmentDao.updateAttachment(it) }
        }
    }

    /**
     * Deletes [messageId] with its items and previews (the foreign keys cascade).
     *
     * @return the file names its items referenced ([filesOf]), for deleting after the commit
     */
    suspend fun delete(messageId: String): List<String> = transaction {
        val files = attachmentDao.getAttachmentsForMessage(messageId).flatMap(::filesOf)
        messageDao.getMessageById(messageId)?.let { messageDao.deleteMessage(it) }
        files
    }

    /**
     * Shows [messageId], a `FAILED` message past its replay window, as expired before sending
     *: its items move to [TransferState.EXPIRED_BEFORE_SENDING], in one transaction, only
     * while the message is still `FAILED`.
     *
     * @return whether an item moved
     */
    suspend fun markExpired(messageId: String): Boolean = transaction {
        if (messageDao.getMessageById(messageId)?.status != MessageStatus.FAILED.name) return@transaction false
        attachmentDao.transitionItems(messageId, REPLAYABLE_STATES, TransferState.EXPIRED_BEFORE_SENDING.name) > 0
    }

    /**
     * [markExpired] for every `FAILED` message with a blob uploaded at or before [uploadedBefore]
     * by the local clock. Received items and the messages still sending are left alone.
     *
     * @return how many messages it marked
     */
    suspend fun markExpiredUploadedBefore(uploadedBefore: Long): Int = attachmentDao.getFailedMessagesUploadedBefore(uploadedBefore, REPLAYABLE_STATES).count { markExpired(it) }

    /**
     * A resend claimed [messageId] back to `SENDING`, and a blob of it is past its replay window
     *: the message moves `SENDING → FAILED` by compare-and-set, and its items to
     * [TransferState.EXPIRED_BEFORE_SENDING], in one transaction.
     *
     * @return whether the message moved
     */
    suspend fun failExpired(messageId: String): Boolean = transaction {
        val moved = messageDao.transitionStatus(messageId, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name) > 0
        if (moved) attachmentDao.transitionItems(messageId, REPLAYABLE_STATES, TransferState.EXPIRED_BEFORE_SENDING.name)
        moved
    }

    /** What [replace] stored: the new message, and the files the old one named that no row names any more. */
    class Replacement(
        val messageId: String,
        /** For deleting after the commit. */
        val leftoverFiles: List<String>,
    )

    /**
     * Puts a new message in place of [messageId], a `FAILED` message past its replay window
     *, in one transaction and only while it is still `FAILED`: the new
     * message has a new id, the local clock's [timestamp] and `SENDING`; for each item of
     * [sources] (an item of the old message and what its new item is prepared from) a new item
     * with a new id, its kind, type, name, size and preview, `PREPARING` from that source, and
     * nothing of the old upload or digest. An item prepared from this device's own copy
     * ([AttachmentFileStore.isLocalFileName]) keeps the copy's key and padded size, which read it,
     * until it is encrypted under a fresh key. The old message then goes, with its rows, so a
     * second resend of it finds nothing to send.
     *
     * @return the new message, or null, storing nothing, when [messageId] is gone or no longer `FAILED`
     */
    suspend fun replace(messageId: String, sources: List<Pair<AttachmentEntity, String>>, timestamp: Long): Replacement? = transaction {
        val original = messageDao.getMessageById(messageId)?.takeIf { it.status == MessageStatus.FAILED.name } ?: return@transaction null
        val replacementId = UUID.randomUUID().toString()
        // The wire id moves with the id: the copy would keep the old one, which the old row still
        // holds under the same sender, and the replacement goes out under its own
        messageDao.insertMessage(original.copy(id = replacementId, wireId = replacementId, timestamp = timestamp, status = MessageStatus.SENDING.name))
        val copies = sources.map { (item, source) ->
            val ownCopy = AttachmentFileStore.isLocalFileName(source)
            AttachmentEntity(
                id = UUID.randomUUID().toString(),
                messageId = replacementId,
                conversationId = original.conversationId,
                messageTimestamp = timestamp,
                itemIndex = item.itemIndex,
                kind = item.kind,
                mediaType = item.mediaType,
                filename = item.filename,
                size = item.size,
                paddedSize = if (ownCopy) item.paddedSize else 0,
                width = item.width,
                height = item.height,
                durationMs = item.durationMs,
                blobKey = item.blobKey.takeIf { ownCopy },
                sourceUri = source,
                transferState = TransferState.PREPARING.name,
            )
        }
        attachmentDao.insertAttachments(copies)
        sources.zip(copies).forEach { (old, copy) ->
            attachmentDao.getPreview(old.first.id)?.let { attachmentDao.insertPreview(it.copy(attachmentId = copy.id)) }
        }
        messageDao.deleteMessage(original)
        Replacement(replacementId, leftoverFiles = sources.flatMap { (item, source) -> filesOf(item) - source })
    }

    /** An item that is not prepared yet has no padded size; its source's size stands in. */
    private fun paddedSizeOf(item: AttachmentEntity): Long = if (item.paddedSize > 0) {
        item.paddedSize
    } else {
        BlobBuckets.pad(item.size).coerceAtMost(NyxBlob.MAX_PADDED_SIZE)
    }

    companion object {
        /**
         * The step a `FAILED` item of a resend goes back to, from what its row holds: an upload
         * that finished goes back to `UPLOADED`, one with a session to `UPLOADING`, a complete
         * ciphertext to `ENCRYPTED`, and anything else to `PREPARING`. An item still to encrypt
         * again from this device's own copy ([replace]) holds the copy's key but no digest, so it
         * goes back to `PREPARING`, and the old ciphertext never goes out under the old key.
         */
        fun firstIncompleteStep(item: AttachmentEntity): TransferState = when {
            item.blobId != null && item.uploadedAt != null -> TransferState.UPLOADED
            item.blobId != null && item.uploadUrl != null -> TransferState.UPLOADING
            item.localFile != null && item.blobKey != null && item.digest != null -> TransferState.ENCRYPTED
            else -> TransferState.PREPARING
        }

        /**
         * The files under `attachments/` [item] names: its own, and the copy it is encrypted again
         * from until it is encrypted ([AttachmentFileStore.isLocalFileName]).
         */
        fun filesOf(item: AttachmentEntity): List<String> = listOfNotNull(item.localFile, item.sourceUri?.takeIf(AttachmentFileStore::isLocalFileName))

        /**
         * The picked source [item] is still to be encrypted from, a URI rather than this device's
         * own copy ([filesOf]); null once it is encrypted, which clears the source.
         */
        fun pickedSourceOf(item: AttachmentEntity): String? = item.sourceUri?.takeUnless(AttachmentFileStore::isLocalFileName)

        /** The statuses a message may have while its items are prepared: sending now, or scheduled for later. */
        private val WRITABLE_MESSAGE_STATES = listOf(MessageStatus.SENDING.name, MessageStatus.SCHEDULED.name)

        /** The states of a `FAILED` message's items that a replay can still take: what [markExpired] moves. */
        private val REPLAYABLE_STATES = listOf(TransferState.FAILED.name, TransferState.UPLOADED.name)

        /** The states of an item on its way out, done or not. */
        val OUTGOING_STATES = listOf(
            TransferState.PREPARING.name,
            TransferState.ENCRYPTED.name,
            TransferState.UPLOADING.name,
            TransferState.UPLOADED.name,
        )

        /** The states the transfer layer still owns: `failStaleSendingMessages` leaves these alone. */
        val IN_TRANSFER_STATES = listOf(
            TransferState.PREPARING.name,
            TransferState.ENCRYPTED.name,
            TransferState.UPLOADING.name,
        )
    }
}
