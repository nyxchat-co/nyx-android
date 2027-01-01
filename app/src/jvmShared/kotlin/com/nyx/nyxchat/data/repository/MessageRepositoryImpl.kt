package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.AttachmentDispatch
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.StaleAttachments
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.dao.byChat
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.devices.HistoryDebt
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.message.schedule.ScheduledMessageRepository
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationReaction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.model.SearchableMessage
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of MessageRepository with dual storage integration.
 *
 * Uses two storage layers:
 * 1. Room + SQLCipher: Fast local queries and offline access
 * 2. Navia: DIDComm message encryption/decryption and secure backup
 *
 * All messages are stored locally in encrypted Room database for performance,
 * while Navia handles the cryptographic operations for sending/receiving.
 *
 * A mute or unmute, a status change (a conversation turning ACTIVE), a delete and a PENDING
 * row's removal each ask the advertise writer to advertise our DID in that conversation again
 * ([MediatorAuthAdvertiser]).
 *
 * An attachment message (`docs/protocols/attachments.md`, "On the device") goes through the same path once its items are
 * uploaded ([dispatchUploaded]): the send queue, the wait for the socket and the group
 * fan-out, with the descriptor in place of the text, built from the uploaded items
 * ([OutgoingAttachments]), and in a group the protocol fallback for each member that cannot take it.
 * Its packed copies stay out of the Navia store. Until its items are uploaded, the transfer layer
 * owns the row: the stale sweep leaves it to it, a resend resumes it there, or, past its replay
 * window, sends it as a new message, and a message or conversation delete takes its files with it.
 *
 * A scheduled message ([ScheduledMessageRepository]) is a `SCHEDULED` row on this device and
 * nothing else: it is stored with no outbox row, no frame and no upload, and the send at its time
 * claims it to `SENDING` and then takes the path above, a text through [dispatch] and an
 * attachment message through the transfer layer.
 */
@Singleton
class MessageRepositoryImpl internal constructor(
    internal val messageDao: MessageDao,
    internal val conversationDao: ConversationDao,
    internal val groupMemberDao: GroupMemberDao,
    internal val groupInviteDao: GroupInviteDao,
    internal val groupRosterOutboxDao: GroupRosterOutboxDao,
    internal val contactDao: ContactDao,
    internal val naviaManager: NaviaManager,
    internal val webSocketRepository: com.nyx.nyxchat.domain.repository.WebSocketRepository,
    internal val groupRepository: GroupRepository,
    internal val transaction: DatabaseTransactionRunner,
    internal val mediatorAuthAdvertiser: MediatorAuthAdvertiser,
    internal val outgoingAttachments: OutgoingAttachments,
    internal val whistleWire: WhistleWire,
    internal val chatDeleteOutboxDao: ChatDeleteOutboxDao,
    internal val clock: () -> Long,
    internal val pay: PayFunding = PayFunding.None,
    internal val receiveDids: ReceiveDidFactory = ReceiveDidFactory.None,
    internal val receipts: DeliveredReceiptQueue = DeliveredReceiptQueue.None,
    internal val followers: dagger.Lazy<PeerFrameFollower> = dagger.Lazy { PeerFrameFollower.None },
    internal val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    internal val devices: PeerDevices = PeerDevices.None,
    internal val inFlight: SendsInFlight = SendsInFlight(),
    internal val mailboxes: MailboxHold = MailboxHold.None,
    private val history: dagger.Lazy<HistoryDebt> = dagger.Lazy { HistoryDebt.None },
    internal val introductions: dagger.Lazy<Introductions>? = null,
) : MessageRepository,
    AttachmentDispatch,
    ScheduledMessageRepository {

    @Inject
    constructor(
        messageDao: MessageDao,
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
        groupInviteDao: GroupInviteDao,
        groupRosterOutboxDao: GroupRosterOutboxDao,
        contactDao: ContactDao,
        naviaManager: NaviaManager,
        webSocketRepository: com.nyx.nyxchat.domain.repository.WebSocketRepository,
        groupRepository: GroupRepository,
        transaction: DatabaseTransactionRunner,
        mediatorAuthAdvertiser: MediatorAuthAdvertiser,
        outgoingAttachments: OutgoingAttachments,
        whistleWire: WhistleWire,
        chatDeleteOutboxDao: ChatDeleteOutboxDao,
        pay: PayFunding = PayFunding.None,
        receiveDids: ReceiveDidFactory = ReceiveDidFactory.None,
        receipts: DeliveredReceiptQueue = DeliveredReceiptQueue.None,
        followers: dagger.Lazy<PeerFrameFollower> = dagger.Lazy { PeerFrameFollower.None },
        sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
        devices: PeerDevices = PeerDevices.None,
        inFlight: SendsInFlight = SendsInFlight(),
        mailboxes: MailboxHold = MailboxHold.None,
        history: dagger.Lazy<HistoryDebt> = dagger.Lazy { HistoryDebt.None },
        introductions: dagger.Lazy<Introductions>? = null,
    ) : this(
        messageDao, conversationDao, groupMemberDao, groupInviteDao, groupRosterOutboxDao, contactDao, naviaManager,
        webSocketRepository, groupRepository, transaction, mediatorAuthAdvertiser, outgoingAttachments, whistleWire, chatDeleteOutboxDao, { System.currentTimeMillis() }, pay, receiveDids, receipts,
        followers, sync, devices, inFlight, mailboxes, history, introductions,
    )

    companion object {
        internal const val TAG = "CHAT_MESSAGE_FLOW"

        // Stays under SQLite's limit on bound variables in one statement
        private const val EXISTING_IDS_CHUNK = 500

        // Messages read from the database at a time by a text search
        private const val SEARCH_PAGE_SIZE = 500

        // The longest single wait before the wall clock is read again by [expiryTicks]
        private const val EXPIRY_WAKE_SLICE_MS = 30_000L

        internal const val FIELD_ID = "id"
        internal const val FIELD_TYPE = "type"
        internal const val FIELD_FROM = "from"
        internal const val FIELD_TO = "to"
        internal const val FIELD_BODY = "body"
        internal const val FIELD_IDS = "ids"

        // The one status a send attempt settles from: every attempt starts by writing SENDING.
        internal val SETTLE_FROM = listOf(MessageStatus.SENDING.name)

        // The one status a resend claims a row from. The outbox exists for FAILED rows; a row in
        // any other status is either on the wire already or confirmed by its recipient.
        private val RESEND_FROM = listOf(MessageStatus.FAILED.name)

        // The statuses a whistle's queue is claimed from: the first message is stored SENDING when
        // the whistle opens, and the stale sweep may have moved it, or a later one, to FAILED.
        internal val FLUSH_FROM = listOf(MessageStatus.SENDING.name, MessageStatus.FAILED.name)

        // A receipt may land before the send path settles, so SENDING is as deliverable as SENT.
        // This is the whole set in a group: one member's receipt says nothing about the others,
        // so a FAILED group row stays for the outbox to replay to the members whose copy failed.
        internal val DELIVERABLE_FROM = listOf(MessageStatus.SENDING.name, MessageStatus.SENT.name)

        // Direct and whistle conversations have one recipient, so their receipt also settles
        // FAILED: an attempt can be marked failed after its frame left (a send cancelled between
        // the socket write and the settle, or a row recovered after a process death), and the
        // receipt proves the only recipient stored it.
        internal val DELIVERABLE_FROM_SINGLE_RECIPIENT = DELIVERABLE_FROM + MessageStatus.FAILED.name

        // The statuses of a group message that reached somebody: a replay goes to its FAILED
        // recipients only, and the message keeps its status (`docs/protocols/groups.md`, "Reliability").
        internal val REPLAY_TO_FAILED_RECIPIENTS_OF = setOf(MessageStatus.SENT.name, MessageStatus.DELIVERED.name)

        // The one status a recipient row's send result moves it from: the attempt wrote SENDING.
        internal val RECIPIENT_SETTLE_FROM = listOf(MessageRecipientStatus.SENDING.name)

        // The one status a replay claims a recipient row from.
        internal val RECIPIENT_RESEND_FROM = listOf(MessageRecipientStatus.FAILED.name)

        // A receipt from a recipient proves their copy arrived, so it moves the row from any status
        // short of DELIVERED, FAILED included.
        private val RECIPIENT_DELIVERABLE_FROM = listOf(
            MessageRecipientStatus.SENDING.name,
            MessageRecipientStatus.SENT.name,
            MessageRecipientStatus.FAILED.name,
        )
    }

    /**
     * Messages this process is actively sending right now, with the number of attempts holding
     * each one.
     *
     * [failStaleSendingMessages] uses it to tell a row we are working on from one abandoned by a
     * process death. It matters because a resend keeps the message's original timestamp, so an
     * in-flight replay of yesterday's message looks stale the instant it starts — and settling it
     * would hand the outbox a message that is still on the wire. Every attempt registers here
     * before its row enters `SENDING` (see [tracked]), so the sweep sees each `SENDING` row this
     * process wrote as in flight from its very first moment.
     *
     * A count rather than a set: an attempt that registers and then finds the row already claimed
     * backs out, and its exit leaves the registration of the attempt that is still sending intact.
     */

    /**
     * One send queue per conversation, so a conversation's messages leave in the order they were
     * sent.
     *
     * A recipient orders messages by arrival (the envelope carries no send time), so the order
     * frames leave in is the order the conversation reads in. Sends that wait out a reconnect all
     * wake on the same `isConnected` emission, and the pack and backup after that are Navia FFI
     * calls that finish in any order, so without a queue the socket writes land in whatever order
     * those calls complete. [Mutex] is fair, first come first served, so the queue keeps call
     * order. Keyed by conversation so a group fan-out never holds up another chat.
     *
     * One small lock for each conversation this process has sent into, kept for the life of the
     * process.
     */
    private val sendQueues = ConcurrentHashMap<String, Mutex>()

    /**
     * The messages whose first send is running now ([sendToConversation]). Only these are held
     * `SENDING` when the socket is down ([holdOrFail]); a replay of a `FAILED` row that finds the
     * socket down goes back to `FAILED`, as it always did.
     */
    private val firstSends: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * The messages a first send left `SENDING` because the socket stayed down, by id: a dimmed
     * bubble the person wrote offline. [heldOfflineMessages] hands them to the outbox, which replays
     * them from `SENDING` ([resendHeld]) when a connection authenticates. Held in memory only: after
     * a process death the first sweep of the process settles the same rows whatever their age.
     */
    private val heldOffline = ConcurrentHashMap<String, HeldSend>()

    /**
     * What a send does when the socket stays down. A first send stays `SENDING`, the dimmed bubble
     * of a message written offline, and [heldOfflineMessages] gives it to the outbox when a connection
     * authenticates, so it goes out by itself in the order it was written. A replay was `FAILED`
     * already and goes back to it.
     */
    internal suspend fun holdOrFail(message: Message): Message {
        if (message.id !in firstSends) return markFailed(message)
        // The socket came back as the wait ended: a hold made now could miss the connection's
        // sweep. The outbox takes a `FAILED` row by itself, unless an older held message of the
        // conversation is still to be replayed: this one goes out behind it, in the sweep's last read.
        if (webSocketRepository.isConnected.value && !holdsOlderHeldMessage(message)) return markFailed(message)
        heldOffline[message.id] = HeldSend(message.conversationId, message.timestamp)
        Logger.i(TAG, "Socket down - message held for the connection")
        return message
    }

    /** Whether this phone is what keeps [messageId] from leaving: no connection, or an app the mediator refuses. */
    internal fun isHeldHere(messageId: String): Boolean = heldOffline.containsKey(messageId) ||
        (inFlight.holds(messageId) && !webSocketRepository.isConnected.value) ||
        webSocketRepository.updateRequired.value != null

    /** Whether [message]'s conversation holds a message written before it that [holdOrFail] left `SENDING`. */
    internal fun holdsOlderHeldMessage(message: Message): Boolean = heldOffline.any { (id, held) ->
        id != message.id && held.conversationId == message.conversationId && held.timestamp < message.timestamp
    }

    /** Serialises [getOrCreateNoteToSelf], whose lookup and insert are one step. */
    private val noteToSelfMutex = Mutex()

    // The conversations the user can open; a PENDING DIRECT one is the connection still waiting for its accept
    override fun getConversations(): Flow<List<Conversation>> = withLastMessages(conversationDao.getActiveConversations().endOnLock())

    override fun getConversationsIncludingHidden(): Flow<List<Conversation>> = withLastMessages(conversationDao.getActiveConversationsIncludingHidden().endOnLock())

    override fun getHiddenConversations(): Flow<List<Conversation>> = withLastMessages(conversationDao.observeHiddenConversations().endOnLock())

    /** What the newest message and reaction of each conversation are, read once per change of the rows. */
    private class LastEvents(
        val entities: List<ConversationEntity>,
        val messages: Map<String, Message>,
        val reactions: Map<String, ConversationReaction>,
    )

    /**
     * Emits at once, and again each time a message runs out of time, so that a preview of a message that
     * the chat hides (its row stays until the sweep takes it) is read anew when its time comes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun expiryTicks(): Flow<Unit> = messageDao.observeNextClock().endOnLock().distinctUntilChanged().flatMapLatest {
        flow {
            emit(Unit)
            while (true) {
                val next = messageDao.getNextClockAfter(clock()) ?: break
                while (clock() < next) delay(minOf(next - clock(), EXPIRY_WAKE_SLICE_MS))
                emit(Unit)
            }
        }
    }

    /** Each row as a domain model with its latest message. */
    private fun withLastMessages(rows: Flow<List<ConversationEntity>>): Flow<List<Conversation>> {
        // The per-conversation reads run when the rows change, not when only a call or a nickname does
        val events = combine(rows, expiryTicks()) { conversationEntities, _ -> conversationEntities }.map { conversationEntities ->
            val lastMessages = mutableMapOf<String, Message>()
            val lastReactions = mutableMapOf<String, ConversationReaction>()
            conversationEntities.forEach { entity ->
                val lastMessage = messageDao.getLatestMessageForConversation(entity.id)
                if (lastMessage != null) {
                    val message = MessageMapper.toDomainModel(lastMessage)
                    lastMessages[entity.id] = message
                    val reaction = messageDao.getLatestReaction(entity.id)
                    val emoji = reaction?.emoji
                    if (reaction != null && emoji != null) {
                        ConversationReaction(reaction.reactorDid, emoji, reaction.at).ifNewerThan(message)?.let { lastReactions[entity.id] = it }
                    }
                }
            }
            LastEvents(conversationEntities, lastMessages, lastReactions)
        }.endOnLock()
        val latestCalls = conversationDao.observeLatestCalls().endOnLock().distinctUntilChanged()
        val memberNicknames = conversationDao.observeMemberContacts().map { it.nicknames() }.distinctUntilChanged()
        return combine(events, conversationDao.observeLocals().endOnLock(), memberNicknames, latestCalls) { last, locals, members, callRows ->
            // Groups carry no calls and a hidden chat leaks none into its row
            val callable = last.entities.filter { it.type == ConversationType.DIRECT.name && !it.isHidden }.map { it.id }.toSet()
            val lastCalls = callRows
                .filter { it.conversationId in callable }
                .mapNotNull { row -> ConversationMapper.callOf(row)?.ifNewerThan(last.messages[row.conversationId], last.reactions[row.conversationId])?.let { row.conversationId to it } }
                .toMap()
            ConversationMapper.toDomainModels(last.entities, last.messages, last.reactions, locals.byChat(), lastCalls)
                .map { if (it.type == ConversationType.GROUP) it.copy(memberNicknames = members) else it }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getMessageWindow(conversationId: String, limit: Flow<Int>): Flow<MessageWindow> = limit.distinctUntilChanged().flatMapLatest { size ->
        // One row more than asked for tells whether older messages exist, without a count query
        messageDao.getMessagesWithAttachmentsForConversationWindow(conversationId, size + 1).endOnLock().map { rows ->
            val hasOlder = rows.size > size
            // The rows are newest first, so the extra one is the last; the screen wants oldest first
            MessageWindow(MessageMapper.toDomainModelsWithAttachments(rows.take(size).asReversed()).map { asShown(it) }, hasOlder)
        }.endOnLock().distinctUntilChanged()
    }

    override fun getMessageHoldingAttachment(conversationId: String, attachmentId: String): Flow<Message?> = messageDao.getMessageHoldingAttachment(conversationId, attachmentId).endOnLock().map { row ->
        row?.let { MessageMapper.toDomainModelsWithAttachments(listOf(it)).firstOrNull() }
    }

    override suspend fun getSearchablePage(conversationId: String, afterTimestamp: Long, afterId: String, limit: Int): List<SearchableMessage> = messageDao.getSearchablePage(conversationId, afterTimestamp, afterId, limit).map { SearchableMessage(it.id, it.content, it.timestamp) }

    override suspend fun resolveQuoted(conversationId: String, refs: Collection<MessageRef>): Map<MessageRef, String> {
        val wanted = refs.toSet()
        if (wanted.isEmpty()) return emptyMap()
        val found = HashMap<MessageRef, String>()
        wanted.map { it.wireId }.distinct().chunked(EXISTING_IDS_CHUNK).forEach { chunk ->
            messageDao.resolveWireIds(conversationId, chunk).forEach { row ->
                val ref = MessageRef(row.senderId, row.wireId)
                if (ref in wanted) found[ref] = row.id
            }
        }
        return found
    }

    override suspend fun positionOf(conversationId: String, messageId: String): Int? = messageDao.positionOf(conversationId, messageId)

    override suspend fun firstUnreadId(conversationId: String, currentUserDid: String): String? = messageDao.firstUnreadId(conversationId, currentUserDid)

    override suspend fun getMessage(messageId: String): Message? {
        val messageEntity = messageDao.getMessageById(messageId)
        return messageEntity?.let { MessageMapper.toDomainModel(it) }
    }

    override suspend fun findMessage(senderDid: String, wireId: String): Message? = messageDao.findBySenderAndWireId(senderDid, wireId)?.let { MessageMapper.toDomainModel(it) }

    override suspend fun sendMessage(message: Message): Message {
        if (isNoteToSelf(message.conversationId)) return keepNote(message)
        return sendToConversation(message)
    }

    /** Whether [conversationId] is a note-to-self conversation, by its stored type. */
    internal suspend fun isNoteToSelf(conversationId: String): Boolean = conversationDao.getConversationById(conversationId)?.type == ConversationType.NOTE_TO_SELF.name

    private suspend fun sendToConversation(message: Message): Message = tracked(message.id) { firstSend(storeSending(message)) }

    override suspend fun storeForSending(messages: List<Message>): List<Message> {
        val stored = transaction { messages.map { if (isNoteToSelf(it.conversationId)) storeNote(it) else storeSending(it) } }
        // A note's copy for our other devices leaves once every row is written
        stored.filter { it.status == MessageStatus.SENT }.forEach { note ->
            try {
                syncNote(note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Every row is written: a throw now would have the caller write them all again. The type only.
                Logger.w(TAG, "A note's copy was not queued: ${e.javaClass.simpleName}")
            }
        }
        return stored
    }

    override suspend fun sendStored(messageId: String): Message? = tracked(messageId) { holders ->
        val row = messageDao.getMessageById(messageId) ?: return@tracked null
        val message = MessageMapper.toDomainModel(row)
        // A retry or another send holds it, or it left SENDING: nothing of ours to do
        if (holders > 1 || message.status != MessageStatus.SENDING) return@tracked message
        firstSend(message)
    }

    /** Writes [message] `SENDING` and moves its conversation up. */
    private suspend fun storeSending(message: Message): Message {
        // Store message locally with SENDING status, under the lifetime the chat has now: its clock
        // starts when the mediator takes it
        val messageWithSendingStatus = message.copy(status = MessageStatus.SENDING, ttlSecs = message.ttlSecs ?: MessageControlOps.lifetimeOf(conversationDao.getConversationById(message.conversationId)))
        storeMessage(messageWithSendingStatus, received = false)

        conversationDao.updateTimestamp(message.conversationId, message.timestamp, clock())
        return messageWithSendingStatus
    }

    /** The first send of [message], a row written `SENDING`; called inside [tracked]. */
    private suspend fun firstSend(message: Message): Message {
        // A whistle that is still PENDING has the opener DID as its only recipient, and nothing but
        // the open is ever packed to it. The row stays queued as it is and goes out after the
        // accept ([flushWhistleQueue]).
        if (isPendingWhistle(message.conversationId)) {
            Logger.i(TAG, "Message queued: the whistle is still pending")
            return message
        }

        firstSends += message.id
        return try {
            dispatch(message)
        } finally {
            firstSends -= message.id
        }
    }

    /**
     * The row, the conversation's timestamp and its unread count in one transaction: the inbound
     * journal replays a frame whose first run died part way, and a replay that finds the row takes
     * the message as handled, so the row must never be there without the bump that goes with it.
     * The (sender, wire id) check is in the same transaction as the insert, so two frames that
     * carry one message cannot both write it.
     */
    override suspend fun saveIncomingMessage(message: Message): IncomingStore = storeIncoming(message, null)

    override suspend fun saveIncomingMessage(message: Message, timer: ChatTimer): IncomingStore = storeIncoming(message, timer)

    override suspend fun saveSentCopy(message: Message, timer: ChatTimer?, sentAt: Long?): IncomingStore = storeIncoming(message, timer, ours = true, sentAt = sentAt)

    override suspend fun isTombstoned(senderDid: String, wireId: String): Boolean = messageDao.isTombstoned(senderDid, wireId, clock())

    /**
     * Replays a message that is already in the database, under its existing id.
     *
     * Only the status moves: the row keeps its id, content and timestamp, and the conversation
     * timestamp is left alone so a replayed backlog does not reshuffle the chat list.
     *
     * The row re-enters `SENDING` by compare-and-set from `FAILED`, so this method alone keeps a
     * `SENT` or `DELIVERED` message from going back on the wire: a row in any status other than
     * `FAILED` comes back exactly as stored and nothing is sent. A group message that has
     * recipient rows goes only to its `FAILED` recipients who are still members (see
     * [sendToGroup]); a `SENT` or `DELIVERED` one with such recipients is
     * [resendToFailedRecipients]' business.
     *
     * An attachment message resumes from its first incomplete step (`docs/protocols/attachments.md`, "On the device",
     * "Resend"): with every item uploaded and fresh, its descriptor goes now, the way a text goes,
     * and in a group under the same id; with an item still to prepare or upload, it comes back
     * `SENDING`, handed to a transfer job. One whose blob is past its replay window is not
     * claimed: its items are marked expired before sending, and a new message with a new id, new
     * items, a new upload and a new key takes its place ([resendAsNew]); that new message is what
     * this returns, and the old one is gone, so a second resend of it returns null. A window that
     * runs out between that check and the claim puts the message back to `FAILED`.
     *
     * A message in a CLOSED conversation (a closed whistle, a group we left) comes back exactly as
     * stored, before anything is claimed, prepared or uploaded: [route] would refuse it anyway, but
     * only after an attachment's upload, or after a new message took the place of one past its
     * replay window.
     */
    override suspend fun resendMessage(messageId: String, byUser: Boolean): Message? = withContext(NoRateLimitHold()) { resend(messageId, RESEND_FROM, byUser = byUser) }

    override suspend fun flushWhistleQueue(
        conversationId: String,
        includeFailed: Boolean,
    ) = sendWhistleQueue(conversationId, includeFailed)

    override suspend fun flushGroupQueue(groupId: String) = sendGroupQueue(groupId)

    override suspend fun flushMailboxQueue(conversationId: String, ourDid: String) = sendMailboxQueue(conversationId, ourDid)

    override suspend fun flushAwaitingSession(ourDid: String, peerDid: String) = sendAwaitingSession(ourDid, peerDid)

    override suspend fun resendUndelivered(
        ourDid: String,
        peerDid: String,
        haveUntil: Long?,
    ) = resendAfterSessionChange(ourDid, peerDid, haveUntil)

    override suspend fun pairsAwaitingSession(): List<Pair<String, String>> = awaitingSessionPairs()

    /**
     * The row is `SENDING` long before this runs, and nothing claims it from another status, so
     * it registers in [inFlight] before it reads the row and sends nothing while another attempt
     * holds it: a resend's dispatch of the same descriptor, from the outbox or a user's Retry,
     * sends it once.
     */
    override suspend fun dispatchUploaded(messageId: String): Message? = tracked(messageId) { holders ->
        if (holders > 1) return@tracked getMessage(messageId)
        val existing = messageDao.getMessageById(messageId) ?: return@tracked null
        val message = MessageMapper.toDomainModel(existing)
        if (message.status != MessageStatus.SENDING) return@tracked message
        dispatch(message, Payload.ATTACHMENTS)
    }

    override suspend fun awaitsPeer(messageId: String): Boolean = messageDao.getMessageById(messageId)?.let { awaitsSession(it) || awaitsFirstMember(it) } == true

    override suspend fun storeScheduled(message: Message): Message = keepScheduled(message)

    override suspend fun sendScheduled(messageId: String, at: Long): Message? = sendDueScheduled(messageId, at)

    override suspend fun dueMessages(now: Long): List<Message> = MessageMapper.toDomainModels(messageDao.getDueScheduled(now))

    override fun observeNextScheduledAt(): Flow<Long?> = messageDao.observeNextScheduledAt().endOnLock()

    override suspend fun reschedule(messageId: String, at: Long): Boolean = moveScheduled(messageId, at)

    /**
     * A link preview stays only while its link is in the new text, as in the composer; its
     * thumbnail goes with it otherwise. The row's `edited_at` is untouched: the message was never
     * sent, so there is no earlier text to mark.
     */
    override suspend fun editText(messageId: String, text: String): Boolean = transaction {
        val row = messageDao.getMessageById(messageId)?.takeIf { it.status == MessageStatus.SCHEDULED.name } ?: return@transaction false
        val preview = LinkPreviewCodec.decodeStored(row.linkPreview)?.takeIf { text.contains(it.url) }
        val changed = messageDao.updateScheduledText(messageId, text, preview?.let(LinkPreviewCodec::encodeStored)) > 0
        if (changed && preview == null) messageDao.deleteThumb(messageId)
        changed
    }

    override suspend fun cancel(messageId: String): Boolean = cancelScheduled(messageId)

    override suspend fun resendToFailedRecipients(messageId: String, byUser: Boolean): Boolean? = resendFailedRecipients(messageId, byUser)

    override fun observeFailedMessageIds(): Flow<Set<String>> = messageDao.observeFailedMessageIds().endOnLock().map { it.toSet() }

    override suspend fun getFailedMessages(): List<Message> = failedMessages()

    /**
     * Settles rows this process can no longer account for.
     *
     * Skips anything still in flight, so a slow send in progress is never handed to the outbox
     * underneath itself. Each row moves by compare-and-set from `SENDING`, so a row a receipt
     * moved to `DELIVERED` after the query read it stays delivered and is left out of the count.
     *
     * It settles nothing while the mediator refuses this build (`WebSocketRepository.updateRequired`):
     * a `SENDING` row is then waiting for the update, not stranded.
     *
     * A group message's recipient rows still in `SENDING` go `FAILED` with it, and so do the ones
     * a process death left in `SENDING` under a message that is `SENT` already, from a fan-out or
     * a replay to failed recipients that never finished. Those are not counted.
     *
     * An attachment message with an item still `PREPARING`, `ENCRYPTED` or `UPLOADING` is the
     * transfer layer's and is skipped, except one with a `PREPARING` item whose source grant is
     * gone: it fails with its items (`docs/protocols/attachments.md`, "On the device").
     */
    override suspend fun failStaleSendingMessages(olderThan: Long): Int = failStale(olderThan, link = null)

    override suspend fun failStaleSendingMessagesOf(link: String, olderThan: Long): Int = failStale(olderThan, link)

    private suspend fun failStale(olderThan: Long, link: String?): Int {
        // While the mediator refuses this build nothing could be sent, so a SENDING row is queued,
        // not stranded: it waits for the update, and the sweep that follows it settles the rest
        if (webSocketRepository.updateRequired.value != null) return 0
        val stranded = messageDao.getStaleSendingMessages(olderThan)
        var settled = 0
        for (entity in stranded) {
            if (link != null && !mailboxes.takes(entity.senderId, link)) continue
            // Checked as each row comes up rather than once for all: a transfer's descriptor
            // dispatch takes a row that was SENDING already, so it can start while this runs
            if (inFlight.holds(entity.id)) continue
            // Queued for the accept, or for the whistle's link, with no retry to wait for: it stays
            // SENDING (Tor may take as long as it likes, and the chat says why)
            if (isLiveWhistle(entity.conversationId)) continue
            // Waiting for an Olm session: it stays SENDING and goes out when one exists
            if (awaitsSession(entity)) continue
            // Waiting for the first invitee to join: it stays SENDING and goes out when one does
            if (awaitsFirstMember(entity)) continue
            settled += when (outgoingAttachments.staleState(entity.id)) {
                StaleAttachments.IN_TRANSFER -> 0
                StaleAttachments.SOURCE_LOST -> if (outgoingAttachments.failForLostSource(entity.id)) 1 else 0
                // From a held DID it is queued for that DID's link, not stranded; a closed whistle thread has none
                StaleAttachments.NONE -> if (mailboxes.holds(entity.senderId) && !isWhistleThread(entity.conversationId)) {
                    0
                } else {
                    messageDao.transitionStatus(entity.id, SETTLE_FROM, MessageStatus.FAILED.name).also { moved ->
                        if (moved > 0) messageDao.failSendingRecipients(entity.id, clock())
                    }
                }
            }
        }
        for (messageId in messageDao.getMessagesWithStaleSendingRecipients(olderThan)) {
            // A row claimed since the query is newer than the bound, so the statement leaves it
            if (inFlight.holds(messageId)) continue
            if (link != null && messageDao.getMessageById(messageId)?.let { mailboxes.takes(it.senderId, link) } != true) continue
            messageDao.failStaleSendingRecipients(messageId, before = olderThan, now = clock())
        }
        if (settled > 0) {
            // A count only: conversation ids and bodies are the metadata this app protects.
            Logger.w(TAG, "Recovered $settled message(s) stranded in SENDING")
        }
        return settled
    }

    /**
     * Runs [block] with [messageId] recorded as in flight for its whole duration, and hands it how
     * many attempts hold the message, this one included.
     *
     * Callers put every write that moves the row into `SENDING` inside [block], so the
     * registration is in place before the row can ever look stale to [failStaleSendingMessages].
     */
    internal suspend fun <T> tracked(messageId: String, block: suspend (holders: Int) -> T): T {
        val holders = inFlight.enter(messageId)
        return try {
            block(holders)
        } finally {
            inFlight.leave(messageId)
        }
    }

    /**
     * Routes a `SENDING` message down the 1:1 or the group path and settles it as SENT or FAILED
     * — or returns it `DELIVERED` when a receipt reached the row first (see [settle]).
     *
     * Shared by the first send and by every resend, so a replayed message travels the exact same
     * envelope and fan-out code as the original attempt.
     *
     * Each attempt runs in its conversation's send queue ([sendQueues]) from the socket wait to
     * the settle. The settle happens before the queue moves on, so the next send in the
     * conversation sees this row's final status when it checks for an older failed message
     * ([readyForWire]).
     *
     * [payload] says what goes on the wire: the text in `content`, or the descriptor of the
     * message's uploaded items.
     */
    internal suspend fun dispatch(message: Message, payload: Payload = Payload.TEXT, toFailedRecipients: Boolean = false): Message {
        // Read on arrival, before the queue: a send that arrives while the socket is down counts
        // as one that waited, even when the socket is back by the time its turn comes.
        val arrivedOffline = !webSocketRepository.isConnected.value
        val queue = sendQueues.computeIfAbsent(message.conversationId) { Mutex() }

        try {
            queue.lock()
        } catch (e: CancellationException) {
            // Cancelled while an earlier send in this conversation still held the queue. The lock
            // is not held here: Mutex.lock gives it back when cancellation beats its return.
            withContext(NonCancellable) { markFailedUnlessQueuedForLink(message) }
            throw e
        }

        return try {
            route(message, arrivedOffline, payload, toFailedRecipients)
        } catch (e: CancellationException) {
            // The row is already SENDING and this coroutine is going away, so nothing else will
            // settle it — a chat closed mid-send, or a reconnect cancelling the outbox sweep.
            // NonCancellable because a plain suspend call inside a cancelled coroutine is cancelled
            // too, which is exactly how a row gets stranded in SENDING in the first place.
            // A whistle's row is the exception: it is queued for the link, and a cancelled send
            // (a chat closed, a link that dropped under the wait for its answer) refused nothing.
            withContext(NonCancellable) { markFailedUnlessQueuedForLink(message) }
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Exception during message send: ${e.javaClass.simpleName}")
            markFailed(message)
        } finally {
            queue.unlock()
        }
    }

    override suspend fun heldOfflineMessages(): List<Message> {
        val held = ArrayList<Message>()
        for (id in heldOffline.keys.toList()) {
            // Another attempt is sending it right now
            if (inFlight.holds(id)) continue
            val row = messageDao.getMessageById(id)
            if (row == null || row.status != MessageStatus.SENDING.name) {
                // Cancelled, deleted or settled by a receipt since: nothing to replay
                heldOffline.remove(id)
                continue
            }
            held += MessageMapper.toDomainModel(row)
        }
        return held.sortedBy { it.timestamp }
    }

    override suspend fun resendHeld(messageId: String): Message? {
        heldOffline.remove(messageId)
        return withContext(NoRateLimitHold()) { resend(messageId, FLUSH_FROM, skipIfHeld = true) }
    }

    override suspend fun failHeld(messageId: String) {
        tracked<Unit>(messageId) { holders ->
            // Another attempt is sending it right now, and settles it
            if (holders > 1 || heldOffline.remove(messageId) == null) return@tracked
            val row = messageDao.getMessageById(messageId) ?: return@tracked
            markFailed(MessageMapper.toDomainModel(row))
        }
    }

    override suspend fun sendDeliveredReceipt(
        conversationId: String,
        senderDid: String,
        ids: List<String>,
    ) = sendReceipt(conversationId, senderDid, ids)

    /**
     * Stores a packed copy in Navia for backup/sync. Never fails the send.
     */
    internal suspend fun backUpPackedMessage(messageId: String, packedMessage: String) {
        try {
            naviaManager.insert(
                category = "messages",
                key = messageId,
                value = packedMessage,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to back up message locally")
        }
    }

    override suspend fun markDelivered(messageId: String): Boolean = settleDelivered(messageId)

    /**
     * Moves the row of [recipientDid] for [messageId] to `DELIVERED` by compare-and-set, from
     * `SENDING`, `SENT` or `FAILED`: the receipt proves that recipient holds the message, so the
     * outbox owes them nothing more. A message without rows, sent before v11, moves nothing.
     */
    override suspend fun markRecipientDelivered(messageId: String, recipientDid: String): Boolean = messageDao.transitionRecipientStatus(
        messageId = messageId,
        recipientDid = recipientDid,
        from = RECIPIENT_DELIVERABLE_FROM,
        to = MessageRecipientStatus.DELIVERED.name,
        now = clock(),
    ) > 0

    override suspend fun markMessagesAsRead(conversationId: String, messageIds: List<String>) {
        if (history.get().isOwed()) return markReadBeforeTheHistory(conversationId, messageIds)
        messageIds.forEach { messageId ->
            messageDao.updateMessageStatus(messageId, MessageStatus.READ.name)
        }
        refreshUnreadCount(conversationId)
    }

    /** The count holds messages that are still to come, and those stay unread by it: it only loses the ones read now. */
    private suspend fun markReadBeforeTheHistory(conversationId: String, messageIds: List<String>) = transaction {
        val ownId = currentUserIdOf(conversationId)
        val read = messageIds.mapNotNull { messageDao.getMessageById(it) }.filter { it.senderId != ownId && it.status != MessageStatus.READ.name }
        read.forEach { messageDao.updateMessageStatus(it.id, MessageStatus.READ.name) }
        if (read.isNotEmpty()) conversationDao.lowerUnread(conversationId, read.size)
    }

    override suspend fun markConversationAsRead(conversationId: String) {
        // Opening or reading a chat that was marked unread by hand clears that mark too
        conversationDao.setMarkedUnread(listOf(conversationId), false)
        // Without our id nothing tells our messages from theirs, and ours (sending, failed) must not turn read
        val ownId = currentUserIdOf(conversationId)
        if (ownId.isBlank()) return
        messageDao.markIncomingAsRead(conversationId, ownId)
        refreshUnreadCount(conversationId)
    }

    override suspend fun markConversationsRead(conversationIds: List<String>) {
        if (conversationIds.isEmpty()) return
        transaction { conversationIds.forEach { markConversationAsRead(it) } }
    }

    override suspend fun setConversationsPinned(conversationIds: List<String>, pinned: Boolean) {
        if (conversationIds.isEmpty()) return
        transaction { conversationIds.chunked(EXISTING_IDS_CHUNK).forEach { conversationDao.setPinned(it, pinned) } }
    }

    override suspend fun setConversationsMuted(conversationIds: List<String>, mutedUntil: Long?) {
        if (conversationIds.isEmpty()) return
        val before = conversationIds.associateWith { conversationDao.getConversationById(it)?.mutedUntil }
        transaction { conversationIds.chunked(EXISTING_IDS_CHUNK).forEach { conversationDao.setMutedUntil(it, mutedUntil) } }
        // After the commit, as setConversationMuted does for one
        conversationIds.filter { changesAlwaysMute(before[it], mutedUntil) }.forEach { readvertiseOurDidIn(it) }
    }

    override suspend fun setConversationsArchived(conversationIds: List<String>, archived: Boolean) {
        if (conversationIds.isEmpty()) return
        transaction { conversationIds.chunked(EXISTING_IDS_CHUNK).forEach { conversationDao.setArchived(it, archived) } }
    }

    override suspend fun setConversationDraft(conversationId: String, text: String?, replyToId: String?) {
        conversationDao.setDraft(conversationId, text, replyToId.takeIf { text != null }, clock().takeIf { text != null })
    }

    override suspend fun setConversationsMarkedUnread(conversationIds: List<String>, unread: Boolean) {
        if (conversationIds.isEmpty()) return
        transaction { conversationIds.chunked(EXISTING_IDS_CHUNK).forEach { conversationDao.setMarkedUnread(it, unread) } }
    }

    override suspend fun setConversationsHidden(conversationIds: List<String>, hidden: Boolean) {
        if (conversationIds.isEmpty()) return
        transaction { conversationIds.chunked(EXISTING_IDS_CHUNK).forEach { conversationDao.setHidden(it, hidden) } }
    }

    private suspend fun currentUserIdOf(conversationId: String): String {
        val conversationEntity = conversationDao.getConversationById(conversationId) ?: return ""
        return ConversationMapper.toDomainModel(conversationEntity).participants.firstOrNull { it.isCurrentUser }?.userId ?: ""
    }

    override suspend fun searchMessages(query: String): List<Message> {
        // Matched here, not in SQL: SQLite folds the case of ASCII letters only, so "šta" would
        // never find "Šta", and its LIKE reads "%" and "_" as wildcards. Scanned a page at a time,
        // newest first, so a long history is never held whole.
        val found = mutableListOf<MessageEntity>()
        val matches = SearchText.matcherFor(query)
        var beforeTimestamp = Long.MAX_VALUE
        var beforeId = ""
        while (true) {
            val page = messageDao.getSearchPage(beforeTimestamp, beforeId, SEARCH_PAGE_SIZE)
            found += page.filter { matches(it.content) }
            val last = page.lastOrNull() ?: break
            if (page.size < SEARCH_PAGE_SIZE) break
            beforeTimestamp = last.timestamp
            beforeId = last.id
        }
        return MessageMapper.toDomainModels(found)
    }

    override suspend fun createConversation(conversation: Conversation): Conversation {
        val conversationEntity = ConversationMapper.toEntity(conversation)
        conversationDao.insertConversation(conversationEntity)
        return conversation
    }

    /** Re-advertises our DID in the conversation as it then stands, like [updateConversationStatusWithLock]. */
    override suspend fun updateConversationStatus(
        conversationId: String,
        status: ConversationStatus,
    ) {
        conversationDao.updateStatus(conversationId, status.name)
        readvertiseOurDidIn(conversationId)
    }

    /**
     * A status change that wins its compare-and-set asks for our DID in the conversation to be
     * advertised again, as it is now: a scanner's or an inviter's PENDING DIRECT row turning ACTIVE
     * moves its DID from class `connection` to `chat` (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    override suspend fun updateConversationStatusWithLock(
        conversationId: String,
        expectedStatus: ConversationStatus,
        newStatus: ConversationStatus,
    ): Boolean {
        val rowsUpdated = conversationDao.updateStatusIfMatches(
            conversationId = conversationId,
            expectedStatus = expectedStatus.name,
            newStatus = newStatus.name,
        )
        if (rowsUpdated > 0) readvertiseOurDidIn(conversationId)
        return rowsUpdated > 0
    }

    override suspend fun getConversationById(conversationId: String): Conversation? {
        val entity = conversationDao.getConversationById(conversationId)
        return entity?.let {
            val lastMessage = messageDao.getLatestMessageForConversation(it.id)
            ConversationMapper.toDomainModel(it, lastMessage?.let { msg -> MessageMapper.toDomainModel(msg) }, conversationDao.localOf(it.id))
        }
    }

    /**
     * Looks for the note and creates it when there is none, in one transaction behind a mutex, so
     * two first opens cannot make two of them.
     */
    override suspend fun getOrCreateNoteToSelf(): Conversation = noteToSelfMutex.withLock {
        val id = transaction {
            conversationDao.getNoteToSelf()?.id ?: UUID.randomUUID().toString().also { created ->
                conversationDao.insertConversationIfAbsent(ConversationMapper.toEntity(Conversation.noteToSelf(created, clock())))
            }
        }
        checkNotNull(getConversationById(id)) { "Note to self is missing after it was created" }
    }

    override suspend fun findConversationByParticipantDid(participantDid: String): Conversation? {
        // Pairwise conversations only: DIRECT, plus an accepted WHISTLE, whose organisation
        // participant is by then a per-thread DID that behaves exactly like a pairwise one.
        // The SQL can only pattern match the serialized participant JSON, which also carries
        // peer-supplied display names, so every candidate is re-checked against `userId` exactly.
        // A row that is not PENDING wins: a PENDING DIRECT row left over for a peer whose other
        // row went ACTIVE is hidden, and filing the peer's messages in it would strand them there.
        val matching = conversationDao.findPeerConversationCandidates(participantDid)
            .filter { ConversationMapper.hasParticipant(it, participantDid) }
        val entity = matching.firstOrNull { it.status != ConversationStatus.PENDING.name } ?: matching.firstOrNull()
        return entity?.let {
            val lastMessage = messageDao.getLatestMessageForConversation(it.id)
            ConversationMapper.toDomainModel(it, lastMessage?.let { msg -> MessageMapper.toDomainModel(msg) }, conversationDao.localOf(it.id))
        }
    }

    override suspend fun findPendingDirectConversations(
        peerDid: String,
    ): List<Conversation> = pendingDirectWith(peerDid)

    override suspend fun deleteConversation(conversationId: String, forEveryone: Boolean) = eraseConversation(conversationId, forEveryone)

    override suspend fun removePendingDirectConversation(
        conversationId: String,
        moveMessagesTo: String,
    ): Boolean = mergePendingDirect(conversationId, moveMessagesTo)

    override suspend fun removeEmptyPendingDirect(conversationId: String): Boolean = dropEmptyPendingDirect(conversationId)

    override suspend fun foldDirectConversation(conversationId: String, keptId: String): Boolean = foldDirect(conversationId, keptId)

    override suspend fun setConversationMuted(
        conversationId: String,
        mutedUntil: Long?,
    ) = muteConversation(conversationId, mutedUntil)

    override suspend fun setConversationBlocked(conversationId: String, blocked: Boolean) {
        conversationDao.setBlocked(conversationId, blocked)
        readvertiseOurDidIn(conversationId)
    }

    override fun observeUnreadCount(): Flow<Int> = conversationDao.observeUnreadCount().endOnLock()
}
