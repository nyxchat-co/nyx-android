package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.gcall.GroupCallSecrets
import com.nyx.nyxchat.data.gcall.GroupRingSender
import com.nyx.nyxchat.data.gcall.GroupStartRings
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AccountAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.EditRules
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ContactConfirmCodec
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.ContactMergeCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.EmojiRules
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.PinFrame
import com.nyx.nyxchat.domain.control.ProfileAvatar
import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.control.ProfileName
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupCallEnd
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupRingKey
import com.nyx.nyxchat.domain.gcall.GroupRingKeyPlan
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.MentionsCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.TimerChange
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ControlOutboxRepository] over Room and the [ControlWire].
 *
 * ## One row, one owed state
 * A `TIMER` row is a dirty flag keyed by chat and recipient. [flush] builds the frame from the
 * chat's stored timer at that moment, under a fresh message id, so a lifetime changed twice while
 * a recipient was offline costs it one frame with the last value. The row goes only when the
 * mediator ACKed and `queued_at` is still what the pass read ([MessageControlOutboxDao.removeIfUnchanged]):
 * a change queued while the frame was in flight stays owed.
 *
 * A `CONFIRM` row owes the peer of a direct chat one `contact-confirm`; it is queued by
 * `ContactVerificationRepositoryImpl` with the proof in `payload`, and [flush] sends that proof as
 * it is stored. A chat that is no longer an active direct one, a recipient who is no longer its
 * peer and a payload that cannot be read end the row. A `MERGE` row owes the peer of a direct chat one
 * `contact-merge`, queued the same way with its body in `payload`.
 *
 * A `PROFILE_NAME` row says "recipient R is owed our current display name", from a direct chat or
 * from a group under our group DID, and a `GROUP_NAME` row "R is owed the name of this group",
 * which only its creator sends. Both are built from the account and the conversation when they go
 * out, and both end when the chat is blocked or its party changed. A `PROFILE_AVATAR` row owes the
 * peer of a direct chat our picture, or its removal when we have none or hide it from that contact,
 * and a `GROUP_AVATAR` row owes a member the group's picture, which only its creator sends; a
 * picture never goes to a group member as such, to a whistle, or from a group DID. A `GCALL_RING_KEY` row owes a member the key our group DID is rung with, as it is when it goes out.
 *
 * A `DELETE` row says "recipient R is owed the delete of this message of ours". Its frame lists the
 * ids of every row the recipient is owed in the chat, up to [MessageDeleteCodec.MAX_IDS] to a frame,
 * and the rows go after its ACK; one queued meanwhile for the same message stays ([MessageControlOutboxDao.removeIfUnchanged]).
 * A replayed delete is harmless: the receiver finds the message erased and changes nothing.
 *
 * A `chat-delete` row ([ChatDeleteOutboxEntity]) owes the peer of a direct chat we deleted for
 * everyone one request. It is kept in a table of its own, since the conversation, and with it every
 * row above, is gone when the frame is sent; the row holds the two DIDs the frame needs. The mediator
 * taking the frame and a refusal end it. A pair with no session yet keeps it: the sealer has asked
 * for a session reset, and a later pass can deliver. A row older than [MAX_AGE_MS] is dropped. Its frame goes first in a pass.
 *
 * A `REACTION` row says "recipient R is owed our reaction to this message as it stands" and an
 * `EDIT` row "R is owed the text this message of ours holds now", a `PIN` row "R is owed the pin
 * state this message holds now". [flush] reads the reaction row, or
 * the message, at that moment, so two taps or two edits while a recipient was offline cost it one
 * frame with the last value; a message that is gone, deleted or no longer ours under our DID in the
 * chat ends the row. Both are written with the local change in one transaction ([react],
 * [editMessage]), and nothing is packed before it commits.
 *
 * ## Bounded retries
 * A row gets [MAX_ATTEMPTS] sends per process. An attempt is spent when a send is made and given
 * back when the answer says nothing about the row (no Olm session yet, no connection), so a
 * recipient that never answers costs a bounded number of frames and the next process starts over.
 * A row older than [MAX_AGE_MS] is dropped: a peer offline for a month has long since moved on, and
 * the chat's next message carries the timer anyway. A name or picture row is the exception: it
 * waits as long as it takes for a frame to its recipient.
 *
 * ## One mailbox at a time
 * At Maximum a chat that speaks from a mailbox has its rows held ([MailboxHold]): a pass writes them only behind a user frame
 * of that chat ([releaseBehind]), when the person did something in it ([FlushCause]), which may dial its link, or when the
 * link comes up ([flushFrom]), and then only what was queued by then. A held link that is down holds its own chat only.
 *
 * ## Why it never sleeps
 * A mediator that rate-limits ends the pass. Waiting out its `retry_after` here would hold every
 * other row behind one, and the next connect or session-ready runs the pass again.
 */
@Singleton
class ControlOutboxRepositoryImpl internal constructor(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val outboxDao: MessageControlOutboxDao,
    private val groupMemberDao: GroupMemberDao,
    private val accountDao: AccountDao,
    private val avatarDao: AvatarDao,
    private val chatDeletes: ChatDeleteOutboxDao,
    private val ringKeys: GroupRingKeyDao,
    private val transaction: DatabaseTransactionRunner,
    private val wire: ControlWire,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    private val receipts: DeliveredReceiptQueue = DeliveredReceiptQueue.None,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    private val devices: PeerDevices = PeerDevices.None,
    private val removePacked: suspend (String) -> Unit,
    private val rings: dagger.Lazy<GroupStartRings> = dagger.Lazy { GroupStartRings.None },
    private val mailboxes: MailboxHold = MailboxHold.None,
    /** Whether a frame from our DID to a recipient waits for a session, which packing it would ask for. */
    private val awaits: suspend (from: String, to: String) -> Boolean = { _, _ -> false },
    /** Draws the times of our ring keys. */
    private val draw: (LongRange) -> Long = { it.random() },
    private val clock: () -> Long,
) : ControlOutboxRepository {

    @Inject
    constructor(
        conversationDao: ConversationDao,
        messageDao: MessageDao,
        outboxDao: MessageControlOutboxDao,
        groupMemberDao: GroupMemberDao,
        accountDao: AccountDao,
        avatarDao: AvatarDao,
        chatDeletes: ChatDeleteOutboxDao,
        ringKeys: GroupRingKeyDao,
        transaction: DatabaseTransactionRunner,
        wire: ControlWire,
        @ApplicationScope scope: CoroutineScope,
        receipts: DeliveredReceiptQueue,
        naviaManager: Lazy<NaviaManager>,
        clock: StorageClock,
        sync: Lazy<SentSync>,
        devices: PeerDevices,
        rings: Lazy<GroupRingSender>,
        mailboxes: MailboxHold,
    ) : this(
        conversationDao,
        messageDao,
        outboxDao,
        groupMemberDao,
        accountDao,
        avatarDao,
        chatDeletes,
        ringKeys,
        transaction,
        wire,
        scope,
        receipts,
        sync = sync,
        removePacked = { id -> naviaManager.get().removeIfOpen(MessageControlOps.PACKED_CATEGORY, id) },
        clock = clock::nowMillis,
        devices = devices,
        rings = { rings.get() },
        mailboxes = mailboxes,
        awaits = { from, to -> naviaManager.get().awaitsRatchetSession(from, to) },
    )

    private val passLock = Mutex()

    /** Set by each [flush] and cleared as a pass starts: a request that came in during a pass makes it run again. */
    private val requested = AtomicBoolean(false)

    /** Set by [releaseBehind] and by an ACKed frame: a pass of the released recipients' quiet rows is due. */
    private val releaseRequested = AtomicBoolean(false)

    /**
     * Recipients a frame has just gone to, each with the generation of its latest release: their
     * quiet rows may go in the next pass. A pass takes what is here when it starts and gives back
     * only the generations it took, so a release that came in during the pass stays.
     */
    private val released = ConcurrentHashMap<String, Long>()
    private val generation = AtomicLong()

    /** Recipients a user frame has just gone to, as [released] holds them: every held row of their chats may go behind it. */
    private val framed = ConcurrentHashMap<String, Long>()

    /** Our DIDs the person has just done something from, until a full pass takes them: their held rows may dial. */
    private val caused = ConcurrentHashMap<String, Long>()

    /** [keyOf] the quiet rows owed at once (a handshake profile, a new member's group-info, a session reset's profile): they stay here until ACKed, refused or moot. */
    private val immediate: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** [keyOf] the `devices` rows [releaseDevicesOf] has marked as owed at once for the length of its pass, apart from [immediate] so that it takes back its own alone. */
    private val announcing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When the mediator took the start of a call, by call and recipient ([startKey]), for [GroupCallRules.END_AT_ONCE_MS]. */
    private val startsTaken = ConcurrentHashMap<String, Long>()

    /** The calls started since the app started. A start row of any other is of a call this phone is no longer in. */
    private val startedHere: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sends spent per row in this process, keyed by [keyOf]. */
    private val attempts = ConcurrentHashMap<String, Int>()

    /** The revision of each group's name and picture our other devices were last told of. One lost with the process is told again, and changes nothing there. */
    private val told = ConcurrentHashMap<String, Long>()

    /** The devices a `chat-delete` has reached while the row waits for the others; a restart forgets it, and a repeat is harmless. */
    private val chatDeletesDelivered: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override suspend fun setChatTimer(conversationId: String, secs: Int): TimerChange {
        if (secs != 0 && secs !in ChatTimerCodec.MIN_SECS..ChatTimerCodec.MAX_SECS) return TimerChange.REFUSED
        return transaction {
            val entity = conversationDao.getConversationById(conversationId) ?: return@transaction TimerChange.REFUSED
            val conversation = ConversationMapper.toDomainModel(entity)
            val party = ControlParty.of(conversation, groupMemberDao, devices) ?: return@transaction TimerChange.REFUSED
            if (conversation.disappearSecs == secs) return@transaction TimerChange.UNCHANGED
            val nextRev = conversation.disappearRev + 1
            if (nextRev > ChatTimerCodec.MAX_REV) return@transaction TimerChange.REFUSED
            val moved = conversationDao.updateDisappear(conversationId, secs, nextRev, conversation.disappearSecs, conversation.disappearRev)
            if (moved == 0) return@transaction TimerChange.REFUSED

            val now = clock()
            messageDao.insertNewMessage(MessageControlOps.systemLine(conversationId, SystemLineCodec.timerContent(secs, party.ourDid), now))
            for (recipient in party.recipients) queue(ControlOutboxKind.TIMER, conversationId, "", "", recipient, now)
            TimerChange.CHANGED
        }
    }

    override suspend fun owePeerTimer(ourDid: String, peerDid: String) {
        transaction {
            val now = clock()
            for (entity in conversationDao.findAnyConversationCandidates(peerDid)) {
                if (entity.disappearRev <= 0) continue
                val conversation = ConversationMapper.toDomainModel(entity)
                if (conversation.type != ConversationType.DIRECT) continue
                val party = ControlParty.of(conversation, groupMemberDao, devices) ?: continue
                if (party.ourDid != ourDid || peerDid !in party.recipients) continue
                queue(ControlOutboxKind.TIMER, conversation.id, "", "", peerDid, now)
            }
        }
    }

    override suspend fun oweCopy(conversationId: String, deviceDid: String, envelope: String) {
        val id = runCatching { JSONObject(envelope).optString("id") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        queue(ControlOutboxKind.COPY, conversationId, "", id, deviceDid, clock(), envelope)
    }

    override suspend fun displayName(): String? = accountDao.get()?.displayName

    override suspend fun setDisplayName(name: String): Boolean = withContext(NonCancellable) {
        transaction {
            val account = accountDao.get()
            if (account?.displayName == name) return@transaction true
            val rev = nextProfileRev(account?.nameRev ?: 0) ?: return@transaction false
            writeOwnName(name, rev)

            val now = clock()
            for (entity in conversationDao.getConversationsByType(ConversationType.DIRECT.name) + conversationDao.getConversationsByType(ConversationType.GROUP.name)) {
                if (entity.blocked) continue
                val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: continue
                for (recipient in party.recipients) queue(ControlOutboxKind.PROFILE_NAME, entity.id, "", "", recipient, now)
            }
            true
        }
    }

    override suspend fun takeDisplayName(name: String, rev: Long?): Boolean = withContext(NonCancellable) {
        transaction {
            val account = accountDao.get() ?: return@transaction false
            val held = Revisions.held(account.nameRev, clock())
            if (rev != null && rev < held) return@transaction false
            writeOwnName(name, rev?.let { maxOf(it, held) })
            true
        }
    }

    override suspend fun takeAvatar(jpeg: ByteArray?, rev: Long) = withContext(NonCancellable) {
        transaction {
            if (jpeg == null) avatarDao.deleteOwn() else avatarDao.putOwn(AccountAvatarEntity(jpeg = jpeg))
            accountDao.setAvatarRev(maxOf(Revisions.held(accountDao.get()?.avatarRev ?: 0, clock()), rev))
        }
    }

    /** Our name, its revision when there is one, and the rows that show us in the groups we are in. */
    private suspend fun writeOwnName(name: String, rev: Long?) {
        accountDao.setDisplayName(name)
        rev?.let { accountDao.setNameRev(it) }
        // A roster lets its sender rename themselves with no revision, so a stale self row would revert the name at every member
        groupMemberDao.setOurName(name)
        for (groupId in groupMemberDao.getOurGroups()) {
            val group = conversationDao.getConversationById(groupId) ?: continue
            MessageControlOps.renameParticipant(conversationDao, group, groupMemberDao.getOurGroupDid(groupId) ?: continue, name)
        }
    }

    override suspend fun renameGroup(groupId: String, name: String): Boolean = withContext(NonCancellable) {
        val clean = DisplayNameSanitizer.sanitize(name)
        if (clean.isBlank()) return@withContext false
        val queued = mutableListOf<String>()
        val renamed = transaction {
            queued.clear()
            val entity = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
            val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction false
            if (!weCreated(groupId) || entity.displayName == clean) return@transaction false
            val rev = nextProfileRev(entity.nameRev) ?: return@transaction false

            val now = clock()
            conversationDao.setGroupName(groupId, clean, rev)
            messageDao.insertNewMessage(MessageControlOps.systemLine(groupId, SystemLineCodec.groupNameContent(party.ourDid, clean), now))
            for (recipient in party.recipients) queued += queue(ControlOutboxKind.GROUP_NAME, groupId, "", "", recipient, now)
            true
        }
        // The creator's own change shows a line in every member's chat, so it goes at once and not behind the next frame
        if (renamed) immediate += queued
        renamed
    }

    override suspend fun owePeerProfile(conversationId: String, handshake: Boolean) {
        val queued = transaction {
            val entity = conversationDao.getConversationById(conversationId) ?: return@transaction emptyList()
            if (entity.type != ConversationType.DIRECT.name || entity.blocked) return@transaction emptyList()
            val account = accountDao.get() ?: return@transaction emptyList()
            val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction emptyList()
            val now = clock()
            val keys = mutableListOf<String>()
            for (recipient in party.recipients) {
                if (account.nameRev > 0) keys += queue(ControlOutboxKind.PROFILE_NAME, conversationId, "", "", recipient, now)
                if (account.avatarRev > 0) keys += queue(ControlOutboxKind.PROFILE_AVATAR, conversationId, "", "", recipient, now)
            }
            keys
        }
        if (handshake) immediate += queued
    }

    override suspend fun owePeerProfile(ourDid: String, peerDid: String) {
        immediate += owePeerProfileRows(ourDid, peerDid)
    }

    private suspend fun owePeerProfileRows(ourDid: String, peerDid: String): List<String> = transaction {
        val keys = mutableListOf<String>()
        val account = accountDao.get()
        val nameRev = account?.nameRev ?: 0
        val avatarRev = account?.avatarRev ?: 0
        val now = clock()
        for (entity in conversationDao.findAnyConversationCandidates(peerDid)) {
            val conversation = ConversationMapper.toDomainModel(entity)
            if (conversation.blocked) continue
            val party = ControlParty.of(conversation, groupMemberDao, devices) ?: continue
            if (party.ourDid != ourDid || peerDid !in party.recipients) continue
            if (nameRev > 0) keys += queue(ControlOutboxKind.PROFILE_NAME, conversation.id, "", "", peerDid, now)
            if (conversation.type == ConversationType.DIRECT && avatarRev > 0) keys += queue(ControlOutboxKind.PROFILE_AVATAR, conversation.id, "", "", peerDid, now)
            if (conversation.type == ConversationType.GROUP && weCreated(conversation.id)) {
                if (conversation.nameRev > 0) keys += queue(ControlOutboxKind.GROUP_NAME, conversation.id, "", "", peerDid, now)
                if (conversation.avatarRev > 0) keys += queue(ControlOutboxKind.GROUP_AVATAR, conversation.id, "", "", peerDid, now)
            }
        }
        keys
    }

    override suspend fun oweGroupInfo(groupId: String, memberDids: List<String>) {
        transaction {
            val entity = conversationDao.getConversationById(groupId) ?: return@transaction
            if (!weCreated(groupId)) return@transaction
            val now = clock()
            for (did in memberDids) {
                if (entity.nameRev > 0) queue(ControlOutboxKind.GROUP_NAME, groupId, "", "", did, now)
                if (entity.avatarRev > 0) queue(ControlOutboxKind.GROUP_AVATAR, groupId, "", "", did, now)
            }
        }
    }

    override suspend fun sendGroupInfoNow(groupId: String, memberDids: List<String>) {
        for (row in outboxDao.getAll()) {
            if (row.conversationId == groupId && row.recipientDid in memberDids && (row.kind == ControlOutboxKind.GROUP_NAME.name || row.kind == ControlOutboxKind.GROUP_AVATAR.name)) immediate += keyOf(row)
        }
    }

    override suspend fun startGroupCall(start: GroupCallStart): Boolean = withContext(NonCancellable) {
        transaction {
            val entity = conversationDao.getConversationById(start.groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
            val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction false
            startedHere += start.callId
            val body = GroupCallCodec.startBody(start).toString()
            val now = clock()
            for (recipient in party.recipients) queue(ControlOutboxKind.GCALL_START, start.groupId, "", start.callId, recipient, now, body)
            true
        }
    }

    override suspend fun groupStartLeft(callId: String): Boolean {
        // A flush asked for while a pass ran returned without one of its own
        passLock.withLock { }
        drain()
        return passLock.withLock {
            // A row that was tried and stays was sent with no answer: the mediator may have it
            startsTaken.keys.any { it.startsWith("$callId|") } ||
                outboxDao.getAll().any { it.kind == ControlOutboxKind.GCALL_START.name && it.targetWireId == callId && (attempts[keyOf(it)] ?: 0) > 0 }
        }
    }

    override suspend fun endGroupCall(groupId: String, callId: String) {
        withContext(NonCancellable) {
            transaction {
                val entity = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction
                val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction
                val unsent = outboxDao.getAll().filter { it.kind == ControlOutboxKind.GCALL_START.name && it.conversationId == groupId && it.targetWireId == callId }.associateBy { it.recipientDid }
                val now = clock()
                for (recipient in party.recipients) {
                    val start = unsent[recipient]
                    // Nobody who never heard of the call is told it ended; a start a pass has begun to send may have left
                    val heard = start == null || attempts.containsKey(keyOf(start))
                    if (start != null) drop(start)
                    if (heard) queue(ControlOutboxKind.GCALL_END, groupId, "", callId, recipient, now)
                }
            }
            rings.get().ended(callId)
        }
    }

    override suspend fun reconcileGroupRingKey(groupId: String, among: List<String>): Boolean = transaction {
        val entity = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
        val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction false
        // Our key is the one of the DID this install is rung under: on a linked device its own, not the root the chat names
        val seat = devices.ourDeviceDid(party.ourDid)
        val linked = seat != party.ourDid
        val (own, others) = ringKeys.rows(groupId).partition { it.did == seat }
        val now = clock()
        val ownN = own.firstOrNull()?.n ?: 0
        // A member may have filed a linked device's key under our root, and keeps the higher `n`
        val raise = !linked && takeRaise(groupId, among, now)
        val plan = GroupRingKeyPlan.of(
            held = own.any { it.key != null },
            ownN = ownN,
            // A linked device keeps, negated, when it owes a member the same key again; any other mark of its own is owed now
            sent = others.associate { row -> row.did to if (linked) row.sentN?.let { if (it < 0 && now < -it) ownN else 0L } else row.sentN },
            recipients = party.recipients,
            moved = others.map { it.did }.filterTo(HashSet()) { did -> groupMemberDao.currentDidOf(groupId, did).let { it != did && it in party.recipients } },
            members = groupMemberDao.getMemberCount(groupId),
            now = now,
            raise = raise,
            newKey = GroupCallSecrets::newSecret,
        )
        val renewed = plan.renewed
        if (renewed != null) {
            ringKeys.renew(groupId, seat, renewed, plan.n)
        } else if (plan.n != ownN) {
            ringKeys.renumber(groupId, seat, plan.n)
        }
        ringKeys.delete(groupId, plan.delete)
        for (recipient in plan.queue) {
            queue(ControlOutboxKind.GCALL_RING_KEY, groupId, "", "", recipient, now)
            ringKeys.markSent(groupId, recipient, if (linked) -(maxOf(now, plan.n) + draw(GroupCallRules.RING_KEY_AGAIN_MS)) else plan.n)
        }
        renewed != null
    }

    /**
     * Whether the `n` of our key in [groupId] is to be raised now, on a main device. Each group has a time of its own, and the
     * account raises one group a day at most: of those of [among] that are due, the one that has waited longest. The others draw a
     * new time and keep their place.
     */
    private suspend fun takeRaise(groupId: String, among: List<String>, now: Long): Boolean {
        if (!isRaised(groupId)) return false
        val due = raiseDue(groupId, now)
        if (due != null && now < due) return false
        if (due == null) {
            ringKeys.setRaiseDue(groupId, now + draw(GroupCallRules.RING_KEY_FIRST_RAISE_MS))
            return false
        }
        // It stays due until the day is over
        val last = ringKeys.lastRaise()
        if (last != null && now - last in 0 until GroupCallRules.RING_KEY_RAISE_GAP_MS) return false
        val since = waitingSince(groupId, due, now)
        val others = among.filter { it != groupId && isRaised(it) }.mapNotNull { other ->
            raiseDue(other, now)?.takeIf { it <= now }?.let { other to waitingSince(other, it, now) }
        }
        // That one takes it in this pass, and draws for the rest
        if (others.any { it.second < since }) return false
        ringKeys.setRaiseDue(groupId, now + draw(GroupCallRules.RING_KEY_RAISE_MS))
        ringKeys.dropRaiseWaiting(groupId)
        ringKeys.setLastRaise(now)
        for ((other, waited) in others) {
            ringKeys.setRaiseDue(other, now + draw(GroupCallRules.RING_KEY_RAISE_MS))
            ringKeys.setRaiseWaiting(other, waited)
        }
        return true
    }

    /** Whether the `n` of our key in [groupId] is raised from time to time: a group that rings, under a root a linked device was listed under. */
    private suspend fun isRaised(groupId: String): Boolean {
        val entity = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return false
        val root = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices)?.ourDid ?: return false
        return groupMemberDao.getMemberCount(groupId) <= GroupCallRules.RING_MAX_MEMBERS && ringKeys.hadDevices(root)
    }

    /** The time drawn for [groupId], or null where none is: one further ahead than any draw was made by a clock since set back. */
    private suspend fun raiseDue(groupId: String, now: Long): Long? = ringKeys.raiseDue(groupId)?.takeIf { it - now <= GroupCallRules.RING_KEY_RAISE_MS.last }

    /** When [groupId], due since [due], first missed a raise it was due for. */
    private suspend fun waitingSince(groupId: String, due: Long, now: Long): Long = ringKeys.raiseWaiting(groupId)?.takeIf { it <= now } ?: due

    override suspend fun setAvatar(jpeg: ByteArray?): Boolean = withContext(NonCancellable) {
        transaction {
            val current = avatarDao.own()
            if (current == null && jpeg == null) return@transaction true
            if (current != null && jpeg != null && current.contentEquals(jpeg)) return@transaction true
            val rev = nextProfileRev(accountDao.get()?.avatarRev ?: 0) ?: return@transaction false
            if (jpeg == null) avatarDao.deleteOwn() else avatarDao.putOwn(AccountAvatarEntity(jpeg = jpeg))
            accountDao.setAvatarRev(rev)

            val now = clock()
            for (entity in conversationDao.getConversationsByType(ConversationType.DIRECT.name)) {
                if (entity.blocked || !entity.shareAvatar) continue
                val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: continue
                for (recipient in party.recipients) queue(ControlOutboxKind.PROFILE_AVATAR, entity.id, "", "", recipient, now)
            }
            true
        }
    }

    override suspend fun setShareAvatar(conversationId: String, share: Boolean): Boolean = withContext(NonCancellable) {
        transaction {
            val entity = conversationDao.getConversationById(conversationId)?.takeIf { it.type == ConversationType.DIRECT.name } ?: return@transaction false
            if (entity.shareAvatar == share) return@transaction true
            conversationDao.setShareAvatar(conversationId, share)
            if (avatarDao.own() == null) return@transaction true
            // The contact holds the picture under the old revision, so the change goes out under a new one
            val rev = nextProfileRev(accountDao.get()?.avatarRev ?: 0) ?: return@transaction false
            accountDao.setAvatarRev(rev)
            val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction true
            if (!entity.blocked) for (recipient in party.recipients) queue(ControlOutboxKind.PROFILE_AVATAR, conversationId, "", "", recipient, clock())
            true
        }
    }

    override suspend fun setGroupAvatar(groupId: String, jpeg: ByteArray?): Boolean = withContext(NonCancellable) {
        val queued = mutableListOf<String>()
        val changed = transaction {
            queued.clear()
            val entity = conversationDao.getConversationById(groupId)?.takeIf { it.type == ConversationType.GROUP.name } ?: return@transaction false
            val party = ControlParty.of(ConversationMapper.toDomainModel(entity), groupMemberDao, devices) ?: return@transaction false
            if (!weCreated(groupId)) return@transaction false
            val current = avatarDao.of(groupId)
            if (current == null && jpeg == null) return@transaction false
            if (current != null && jpeg != null && current.contentEquals(jpeg)) return@transaction false
            val rev = nextProfileRev(entity.avatarRev) ?: return@transaction false

            val now = clock()
            if (jpeg == null) avatarDao.delete(groupId) else avatarDao.put(ConversationAvatarEntity(groupId, jpeg))
            conversationDao.setAvatarState(groupId, rev, jpeg != null)
            messageDao.insertNewMessage(MessageControlOps.systemLine(groupId, SystemLineCodec.groupPictureContent(party.ourDid), now))
            for (recipient in party.recipients) queued += queue(ControlOutboxKind.GROUP_AVATAR, groupId, "", "", recipient, now)
            true
        }
        if (changed) immediate += queued
        changed
    }

    /** Whether our own row in [groupId] records its own group DID as the creator's. */
    private suspend fun weCreated(groupId: String): Boolean = groupMemberDao.getSelfMember(groupId)?.let { it.adminDid == it.groupDid } == true

    override suspend fun react(messageId: String, emoji: String): ReactionOutcome = withContext(NonCancellable) {
        if (!EmojiRules.isValid(emoji)) return@withContext ReactionOutcome.REFUSED
        transaction {
            val target = messageDao.getMessageById(messageId) ?: return@transaction ReactionOutcome.REFUSED
            val conversation = conversationDao.getConversationById(target.conversationId)?.let(ConversationMapper::toDomainModel)
                ?: return@transaction ReactionOutcome.REFUSED
            if (!ReactionRules.canReact(MessageMapper.toDomainModel(target), conversation)) return@transaction ReactionOutcome.REFUSED
            val party = ControlParty.of(conversation, groupMemberDao, devices) ?: return@transaction ReactionOutcome.REFUSED

            val current = messageDao.getReaction(target.id, party.ourDid)
            val next = ReactionRules.after(current?.emoji, emoji)
            val now = clock()
            // Strictly above our last counter on this message, so the newest tap wins at the receiver
            val at = maxOf(now, (current?.at ?: 0L) + 1)
            // A removal keeps the row with a null emoji: it is what the frame is built from
            messageDao.upsertReaction(MessageReactionEntity(target.id, party.ourDid, next, at))
            conversationDao.touch(target.conversationId)
            for (recipient in party.recipients) queue(ControlOutboxKind.REACTION, target.conversationId, target.wireSenderId, target.wireId, recipient, now)
            if (next == null) ReactionOutcome.REMOVED else ReactionOutcome.SET
        }
    }

    override suspend fun setPin(messageId: String, duration: PinDuration?): Boolean = withContext(NonCancellable) {
        transaction {
            val target = messageDao.getMessageById(messageId) ?: return@transaction false
            val conversation = conversationDao.getConversationById(target.conversationId)?.let(ConversationMapper::toDomainModel)
                ?: return@transaction false
            if (duration == null && target.pinnedUntil == null) return@transaction false
            if (!PinRules.takesPins(conversation)) return@transaction false
            // One of ours that waits for the other side reads as sent, and the peer keeps a pin that comes before its message
            val shown = MessageMapper.toDomainModel(target).let { if (it.status == MessageStatus.SENDING) it.copy(status = MessageStatus.SENT) else it }
            if (duration != null && !PinRules.canPin(shown, conversation)) return@transaction false
            val party = ControlParty.of(conversation, groupMemberDao, devices) ?: return@transaction false

            val now = clock()
            // Strictly above the last counter on this message, ours or a peer's, so the newest tap wins at the receiver
            val at = maxOf(now, (target.pinnedAt ?: 0L) + 1)
            val until = if (duration == null || duration == PinDuration.FOREVER) 0L else now + duration.millis
            val frame = PinFrame(target.wireId, target.wireSenderId, duration != null, until, at)
            if (!MessageControlOps.applyPin(messageDao, target, party.ourDid, frame, now)) return@transaction false
            for (recipient in party.recipients) queue(ControlOutboxKind.PIN, target.conversationId, target.wireSenderId, target.wireId, recipient, now)
            true
        }
    }

    override suspend fun editMessage(messageId: String, text: String, linkPreview: LinkPreview?, mentions: List<Mention>): EditOutcome = withContext(NonCancellable) {
        val clean = MessageText.withoutNul(text)
        if (!MessageText.hasText(clean) || MessageText.isOverChatBudget(clean)) return@withContext EditOutcome.INVALID
        var packedCopy: String? = null
        val outcome = transaction {
            val row = messageDao.getMessageById(messageId) ?: return@transaction EditOutcome.REFUSED
            val conversation = conversationDao.getConversationById(row.conversationId)?.let(ConversationMapper::toDomainModel)
                ?: return@transaction EditOutcome.REFUSED
            val party = ControlParty.of(conversation, groupMemberDao, devices) ?: return@transaction EditOutcome.REFUSED
            // Ours under the DID we have in the chat now: after a rejoin an older row sits under the DID we left from, which the peers would refuse
            val isOurs = row.wireSenderId == party.ourDid && row.wireId == row.id
            if (!EditRules.canEdit(MessageMapper.toDomainModel(row), conversation, isOurs)) return@transaction EditOutcome.REFUSED
            if (clean == row.content) return@transaction EditOutcome.UNCHANGED

            // A preview read back from the database has no picture in hand: it is in its own table
            val preview = linkPreview?.takeIf { clean.contains(it.url) }?.let { held ->
                if (held.thumb == null && held.hasThumb) held.copy(thumb = messageDao.thumbOf(row.id)) else held
            }
            val now = clock()
            // Strictly above the last edit, so the newest edit wins at the receiver
            val at = maxOf(now, (row.editedAt ?: 0L) + 1)
            val inGroup = conversation.type == ConversationType.GROUP
            val frame = MessageEditFrame(row.wireId, at, clean, preview, if (inGroup) MentionsCodec.checked(mentions, clean) else emptyList())
            if (!MessageControlOps.applyEdit(messageDao, row, party.ourDid, frame, inGroup)) {
                return@transaction EditOutcome.REFUSED
            }
            for (recipient in editRecipients(conversation, row, party)) {
                queue(ControlOutboxKind.EDIT, row.conversationId, row.wireSenderId, row.wireId, recipient, now)
            }
            packedCopy = row.id
            EditOutcome.EDITED
        }
        // Best effort, and not the transaction's: the old text is in Navia's store only while Navia is open
        packedCopy?.let { id ->
            try {
                removePacked(id)
            } catch (e: Exception) {
                // Nothing to do: the copy is not there, or Navia is closed
            }
        }
        outcome
    }

    /**
     * Who is owed the edit of [row]. A direct chat has its peer. A group owes the recipients the
     * message was sent to who are members now: a member who joined later never had it, and one who
     * left keeps their copy. A message still `SENDING` has no recipient rows until its send claims
     * them, so every current member is owed it (its retry carries the new text anyway).
     */
    private suspend fun editRecipients(conversation: Conversation, row: MessageEntity, party: ControlParty): List<String> {
        if (conversation.type != ConversationType.GROUP) return party.recipients
        val sentTo = messageDao.getRecipients(row.id).map { it.recipientDid }.toSet()
        return if (sentTo.isEmpty() && row.status == MessageStatus.SENDING.name) party.recipients else party.recipients.filter { it in sentTo }
    }

    override fun releaseBehind(recipientDid: String) {
        framed[recipientDid] = generation.incrementAndGet()
        release(recipientDid)
        scope.launch { drain() }
    }

    private fun release(recipientDid: String) {
        released[recipientDid] = generation.incrementAndGet()
        releaseRequested.set(true)
    }

    override suspend fun flush(cause: FlushCause?): ControlFlushSummary {
        if (cause != null) ourDidOf(cause)?.let { caused[it] = generation.incrementAndGet() }
        requested.set(true)
        return drain()
    }

    /** Our DID in the chat [cause] is about, or null when there is none to send from. */
    private suspend fun ourDidOf(cause: FlushCause): String? = when (cause) {
        is FlushCause.Chat -> partyOf(cause.conversationId)?.ourDid
        is FlushCause.Message -> messageDao.getMessageById(cause.messageId)?.let { partyOf(it.conversationId)?.ourDid }
        is FlushCause.ChatDeleted -> cause.ourDid
    }

    private suspend fun partyOf(conversationId: String): ControlParty? {
        val chat = conversationDao.getConversationById(conversationId) ?: return null
        return ControlParty.of(ConversationMapper.toDomainModel(chat), groupMemberDao, devices)
    }

    override suspend fun flushFrom(ourDid: String, queuedBy: Long): ControlFlushSummary = passFrom(ourDid, queuedBy, peerDid = null)

    // A DID on the main connection is the ordinary pass's
    override suspend fun flushSession(ourDid: String, peerDid: String): ControlFlushSummary = if (mailboxes.holds(ourDid)) {
        passFrom(ourDid, queuedBy = Long.MAX_VALUE, peerDid = peerDid)
    } else {
        ControlFlushSummary(sent = 0, dropped = 0, owed = 0)
    }

    /** A pass for what was owed from [ourDid] by [queuedBy], to [peerDid] only when it is given. */
    private suspend fun passFrom(ourDid: String, queuedBy: Long, peerDid: String?): ControlFlushSummary {
        val summary = passLock.withLock {
            val owed = outboxDao.getAll().filter { peerDid == null || it.recipientDid == peerDid }
            val rows = owed.groupBy { it.conversationId }.filterKeys { speaksFrom(it, ourDid) }.values.flatten()
            val deletes = chatDeletes.getAll().filter { (peerDid == null || it.peerDid == peerDid) && mailboxes.takes(it.ourDid, ourDid) }
            runPass(clock(), rows, released.keys.toSet(), deletes, Turn(up = ourDid, queuedBy = queuedBy))
        }
        // The quiet rows behind what just went, and a request that found this pass running
        drain()
        return summary
    }

    private suspend fun speaksFrom(conversationId: String, ourDid: String): Boolean = partyOf(conversationId)?.let { mailboxes.takes(it.ourDid, ourDid) } == true

    override suspend fun releaseDevices(conversationId: String, recipient: String) {
        immediate += keyOf(ControlOutboxKind.DEVICES.name, conversationId, "", "", recipient)
        flush()
    }

    override suspend fun releaseDevicesOf(conversationId: String): List<String> {
        suspend fun queued() = outboxDao.getAll().filter { it.kind == ControlOutboxKind.DEVICES.name && it.conversationId == conversationId }
        // Waits for a pass that runs, which would leave the answer below to guess what it does
        passLock.withLock {
            // A row with no session is not packed: the sealer would ask for one, which wakes a contact each time this is called
            val rows = queued().filterNot { row -> frameFor(row)?.let { awaits(it.from, row.recipientDid) } == true }
            val marked = rows.map(::keyOf).toSet()
            announcing += marked
            // Not left marked, however the pass ends: a later one would send a row alone, with nobody waiting for it any more
            try {
                runPass(clock(), rows, emptySet(), emptyList(), Turn())
            } finally {
                announcing -= marked
            }
        }
        // A request that found this pass running
        drain()
        val owed = queued()
        return owed.map { it.recipientDid }.distinct()
    }

    /**
     * Runs the passes asked for. A request that finds a pass running is not lost: the pass works
     * from the rows it read at its start, so the request is left in [requested] or [releaseRequested]
     * and the pass that holds the lock runs again.
     */
    private suspend fun drain(): ControlFlushSummary {
        var sent = 0
        var dropped = 0
        var owed = 0
        while (requested.get() || releaseRequested.get()) {
            if (!passLock.tryLock()) break
            try {
                val full = requested.getAndSet(false)
                // A full pass takes the released recipients' quiet rows with it
                val releasing = releaseRequested.getAndSet(false)
                if (!full && !releasing) continue
                val pass = runPass(full)
                sent += pass.sent
                dropped += pass.dropped
                if (full) owed = pass.owed
            } finally {
                passLock.unlock()
            }
        }
        return ControlFlushSummary(sent = sent, dropped = dropped, owed = owed)
    }

    private suspend fun runPass(full: Boolean): ControlFlushSummary {
        val now = clock()
        // Before the rows are read: a release that lands after this stays for the next pass
        val open = released.toMap()
        val behind = framed.toMap()
        val dialled = if (full) caused.toMap() else emptyMap()
        val rows = outboxDao.getAll()
        try {
            val turn = Turn(dialled = dialled.keys, framed = behind.keys)
            return if (full) runPass(now, rows, open.keys, chatDeletes.getAll(), turn) else runReleasePass(now, rows, open.keys, turn)
        } finally {
            for ((did, gen) in open) released.remove(did, gen)
            for ((did, gen) in behind) framed.remove(did, gen)
            for ((did, gen) in dialled) caused.remove(did, gen)
        }
    }

    /**
     * A pass for what goes behind a frame: the quiet rows of the [open] recipients, and every held row of a chat a user frame
     * of which has just gone. No other row is read, so no frame leaves for anyone else.
     */
    private suspend fun runReleasePass(now: Long, rows: List<MessageControlOutboxEntity>, open: Set<String>, turn: Turn): ControlFlushSummary {
        val admission = admissionOf(rows, emptyList(), turn)
        val behind = rows.filter { (it.kind in QUIET_KINDS && it.recipientDid in open) || admission.isBehind(it) }
        return runPass(now, behind, open, emptyList(), turn)
    }

    /** What made a pass, for the rows it may write out of a held mailbox of ours. */
    private class Turn(
        /** Our DIDs the person just did something from. */
        val dialled: Set<String> = emptySet(),
        /** The recipients a user frame just went to. */
        val framed: Set<String> = emptySet(),
        /** The mailbox whose link just came up, and when. */
        val up: String? = null,
        val queuedBy: Long = 0,
    )

    /** Which rows of one pass [turn] may write: all of those that go on the main connection, and of the held ones what it names. */
    private class Admission(
        private val turn: Turn,
        private val parties: Map<String, ControlParty?>,
        /** Our DIDs among the rows that are held. */
        val held: Set<String>,
        /** Those of them written from the mailbox whose link came up. */
        private val up: Set<String>,
    ) {
        private val behind = parties.values.filterNotNull().filter { party -> party.ourDid in held && party.recipients.any { it in turn.framed } }.mapTo(HashSet()) { it.ourDid }

        fun isBehind(row: MessageControlOutboxEntity): Boolean = parties[row.conversationId]?.ourDid in behind

        /** A row of a chat with no party goes: it is dropped without a frame. A quiet row of an [open] recipient goes behind the frame that opened it. */
        fun takes(row: MessageControlOutboxEntity, open: Set<String>): Boolean {
            val ourDid = parties[row.conversationId]?.ourDid ?: return true
            return (row.kind in QUIET_KINDS && row.recipientDid in open) || takes(ourDid, row.queuedAt)
        }

        fun takes(ourDid: String, queuedAt: Long): Boolean = ourDid !in held || ourDid in turn.dialled || ourDid in behind || (ourDid in up && queuedAt <= turn.queuedBy)
    }

    private suspend fun admissionOf(rows: List<MessageControlOutboxEntity>, chatDeleteRows: List<ChatDeleteOutboxEntity>, turn: Turn): Admission {
        val parties = HashMap<String, ControlParty?>()
        for (conversationId in rows.mapTo(HashSet()) { it.conversationId }) parties[conversationId] = partyOf(conversationId)
        val ours = parties.values.mapNotNullTo(HashSet()) { it?.ourDid } + chatDeleteRows.map { it.ourDid }
        val held = HashSet<String>()
        for (did in ours) if (mailboxes.holds(did)) held += did
        val up = turn.up?.let { link -> held.filterTo(HashSet()) { mailboxes.takes(it, link) } }.orEmpty()
        return Admission(turn, parties, held, up)
    }

    private fun summarise(tally: Tally): ControlFlushSummary {
        if (tally.dropped > 0 || tally.sent > 0) Logger.d(TAG, "Control outbox pass: sent=${tally.sent} dropped=${tally.dropped} owed=${tally.owed}")
        return ControlFlushSummary(sent = tally.sent, dropped = tally.dropped, owed = tally.owed.coerceAtLeast(0))
    }

    // What a pass may send is what its own rules admit, whoever happens to run it
    private suspend fun runPass(now: Long, rows: List<MessageControlOutboxEntity>, open: Set<String>, chatDeleteRows: List<ChatDeleteOutboxEntity>, turn: Turn): ControlFlushSummary = withContext(MailboxReach.Unbound) {
        val admission = admissionOf(rows, chatDeleteRows, turn)
        val tally = Tally(
            owed = rows.count { it.kind in OWED_KINDS } + chatDeleteRows.size,
            quiet = rows.filter { it.kind in QUIET_KINDS }.map { it.recipientDid }.toSet(),
            mailboxes = admission.held,
            dialled = turn.dialled,
        )

        // A deleted chat's request first: nothing else for that chat is owed once it is gone
        for (row in chatDeleteRows.filter { admission.takes(it.ourDid, it.queuedAt) }) {
            if (!flushChatDelete(row, now, tally)) break
        }

        // Deletes next: a message deleted for everyone should reach the peer before a lifetime change does
        val deletes = rows.filter { it.kind == ControlOutboxKind.DELETE.name && admission.takes(it, open) }.groupBy { it.conversationId to it.recipientDid }
        if (!tally.held) {
            for ((group, owedRows) in deletes) {
                if (!flushDeletes(group.first, group.second, owedRows, now, tally)) break
            }
        }
        if (!tally.held) {
            // An edit before a reaction before a lifetime: what a person wrote matters more than what they added to it
            val (due, waiting) = rows.filter { it.kind in SINGLE_FRAME_KINDS }.partition { admission.takes(it, open) && (it.kind !in QUIET_KINDS || it.recipientDid in open || keyOf(it) in immediate || keyOf(it) in announcing || it.removal == RemovalTelling.AT_ONCE || endsFreshStart(it, now)) }
            for (row in due.sortedBy { SINGLE_FRAME_KINDS.indexOf(it.kind) }) {
                if (!flushRow(row, now, tally)) break
            }
            // A waiting row nobody can be sent any more (a chat gone, a member who left) goes without a frame
            for (row in waiting) {
                if (frameFor(row) == null) {
                    tally.dropped += drop(row)
                    tally.done(row)
                }
            }
        }
        return@withContext summarise(tally)
    }

    /**
     * Sends the `chat-delete` of [row], from the DID it holds to the DID it holds: no conversation
     * is read, none is left.
     *
     * @return false when the pass is to end: the mediator holds sends back
     */
    private suspend fun flushChatDelete(row: ChatDeleteOutboxEntity, now: Long, tally: Tally): Boolean {
        // The peer's devices at this pass: the chat is gone, the device table of its root is not
        val recipients = devices.fanOut(listOf(row.peerDid)).keys
        if (now - row.queuedAt > MAX_AGE_MS) {
            recipients.forEach { attempts.remove(chatDeleteKey(row, it)) }
            tally.dropped += chatDeletes.remove(row.ourDid, row.peerDid)
            tally.owed--
            return true
        }
        var owed = false
        for (to in recipients) {
            val key = chatDeleteKey(row, to)
            if (key in chatDeletesDelivered) continue
            val spent = attempts[key] ?: 0
            if (spent >= MAX_ATTEMPTS || to in tally.unpaid || row.ourDid in tally.down) {
                owed = true
                continue
            }
            attempts[key] = spent + 1
            val frame = Frame(ChatDeleteCodec.frameOf(row.ourDid, to), row.ourDid)
            when (send(frame, to, key, spent, tally)) {
                WireResult.ACKED -> {
                    attempts.remove(key)
                    chatDeletesDelivered += key
                    tally.sent++
                    openBehind(to, tally)
                }
                // A refusal does not change on repeating
                WireResult.REFUSED -> attempts.remove(key)
                // The sealer has just asked for a session reset for this pair, so a later pass can deliver
                WireResult.NO_SESSION -> {
                    attempts[key] = spent
                    owed = true
                }
                WireResult.UNCONFIRMED -> owed = true
                WireResult.UNPAID -> {
                    attempts[key] = spent
                    tally.unpaid += to
                    owed = true
                }
                WireResult.HELD -> {
                    attempts[key] = spent
                    return tally.blocked(row.ourDid)
                }
            }
        }
        if (!owed) {
            recipients.forEach { chatDeletesDelivered.remove(chatDeleteKey(row, it)) }
            chatDeletes.remove(row.ourDid, row.peerDid)
            tally.owed--
        }
        return true
    }

    private fun chatDeleteKey(row: ChatDeleteOutboxEntity, to: String) = "CHAT_DELETE|${row.ourDid}|${row.peerDid}|$to"

    /**
     * Sends one `EDIT`, `REACTION`, `PIN`, `TIMER`, `CONFIRM`, `PROFILE_NAME` or `GROUP_NAME` [row].
     *
     * @return false when the pass is to end: the mediator holds sends back
     */
    private suspend fun flushRow(row: MessageControlOutboxEntity, now: Long, tally: Tally): Boolean {
        if ((row.kind !in QUIET_KINDS || row.kind in GCALL_KINDS) && now - row.queuedAt > maxAgeOf(row.kind)) {
            tally.dropped += drop(row)
            tally.done(row)
            return true
        }
        val key = keyOf(row)
        val spent = attempts[key] ?: 0
        if (spent >= MAX_ATTEMPTS || row.recipientDid in tally.unpaid) return true

        val frame = frameFor(row)
        if (frame == null) {
            tally.dropped += drop(row)
            tally.done(row)
            return true
        }

        if (frame.from in tally.down) return true
        attempts[key] = spent + 1
        // The pass read its rows before an end could drop this start: one that is gone stays unsent
        if (row.kind == ControlOutboxKind.GCALL_START.name && outboxDao.queuedAt(row.kind, row.conversationId, row.targetSenderDid, row.targetWireId, row.recipientDid) != row.queuedAt) {
            attempts.remove(key)
            return true
        }
        val result = send(frame, row.recipientDid, key, spent, tally)
        when (result) {
            WireResult.ACKED -> {
                attempts.remove(key)
                immediate.remove(key)
                // A change queued while the frame was in flight moved queued_at on: the row stays owed
                if (remove(row) > 0) tally.done(row)
                tally.sent++
                if (row.kind !in QUIET_KINDS) frameWent(row.conversationId, row.recipientDid, tally)
                if (row.kind in SYNCED_KINDS && isNews(row, frame)) sync.get().sent(row.conversationId, frame.envelope, now)
                if (row.kind == ControlOutboxKind.GCALL_START.name) {
                    startsTaken.values.removeIf { now - it >= GroupCallRules.END_AT_ONCE_MS }
                    startsTaken[startKey(row)] = clock()
                    rings.get().started(row.conversationId, row.targetWireId, frame.from, row.recipientDid, row.queuedAt)
                }
            }
            WireResult.REFUSED -> {
                attempts.remove(key)
                // Else the member would count as sent and never be owed the key again
                if (row.kind == ControlOutboxKind.GCALL_RING_KEY.name) ringKeys.markUnsent(row.conversationId, row.recipientDid)
                tally.dropped += drop(row)
                tally.done(row)
            }
            WireResult.NO_SESSION -> attempts[key] = spent
            WireResult.UNCONFIRMED -> Unit
            WireResult.UNPAID -> {
                attempts[key] = spent
                tally.unpaid += row.recipientDid
            }
            WireResult.HELD -> {
                attempts[key] = spent
                return tally.blocked(frame.from)
            }
        }
        return true
    }

    /**
     * Whether [row] ends a call whose start its recipient's queue took less than [GroupCallRules.END_AT_ONCE_MS] ago. It leaves by itself
     * then, to stop the ring: the start has just woken that member, so the end brings no wake of its own.
     */
    private fun endsFreshStart(row: MessageControlOutboxEntity, now: Long): Boolean = row.kind == ControlOutboxKind.GCALL_END.name && startsTaken[startKey(row)]?.let { now - it < GroupCallRules.END_AT_ONCE_MS } == true

    private fun startKey(row: MessageControlOutboxEntity) = "${row.targetWireId}|${row.recipientDid}"

    /** False for a name or picture of the group our other devices were told of already, behind another member's frame. */
    private fun isNews(row: MessageControlOutboxEntity, frame: Frame): Boolean = frame.rev == null || told.put("${row.kind}|${row.conversationId}", frame.rev) != frame.rev

    /**
     * Sends the `DELETE` rows [owedRows] that [recipient] is owed in [conversationId], at most
     * [MessageDeleteCodec.MAX_IDS] ids to a frame, built from the rows as they are now: the ids a
     * row names are the only thing a frame holds, so a row has nothing to go stale.
     *
     * A row goes when the mediator ACKed its frame and its `queued_at` is what this pass read; one
     * for a recipient that is no longer owed it (a member who left, a chat that is closed, a row
     * for an id we no longer send as) or older than [MAX_AGE_MS] is dropped. The attempts a recipient
     * gets per process are counted for the recipient, not for a frame, since a frame is rebuilt from
     * the rows that are left.
     *
     * @return false when the pass is to end: the mediator holds sends back
     */
    private suspend fun flushDeletes(conversationId: String, recipient: String, owedRows: List<MessageControlOutboxEntity>, now: Long, tally: Tally): Boolean {
        val key = "$conversationId|$recipient|${ControlOutboxKind.DELETE.name}"
        val fresh = owedRows.filter { row ->
            val stale = now - row.queuedAt > MAX_AGE_MS
            if (stale) {
                tally.dropped += drop(row, key)
                tally.owed--
            }
            !stale
        }
        if (fresh.isEmpty()) return true
        val spent = attempts[key] ?: 0
        if (spent >= MAX_ATTEMPTS || recipient in tally.unpaid) return true

        val entity = conversationDao.getConversationById(conversationId)
        val party = entity?.let { ControlParty.of(ConversationMapper.toDomainModel(it), groupMemberDao, devices) }
        val sendable = if (party == null || recipient !in party.recipients) emptyList() else fresh.filter { it.targetSenderDid == party.ourDid }
        for (row in fresh - sendable.toSet()) {
            tally.dropped += drop(row, key)
            tally.owed--
        }
        if (party == null || sendable.isEmpty() || party.ourDid in tally.down) return true

        // Oldest first, so a message is told about in the order it was deleted in
        for (chunk in sendable.sortedBy { it.queuedAt }.chunked(MessageDeleteCodec.MAX_IDS)) {
            val spentNow = attempts[key] ?: 0
            if (spentNow >= MAX_ATTEMPTS) return true
            attempts[key] = spentNow + 1
            val envelope = MessageDeleteCodec.frameOf(chunk.map { it.targetWireId }, party.ourDid, recipient)
            when (send(Frame(envelope, party.ourDid), recipient, key, spentNow, tally)) {
                WireResult.ACKED -> {
                    attempts.remove(key)
                    for (row in chunk) if (remove(row) > 0) tally.owed--
                    tally.sent++
                    frameWent(conversationId, recipient, tally)
                    sync.get().sent(conversationId, envelope, now)
                }
                WireResult.REFUSED -> {
                    attempts.remove(key)
                    for (row in chunk) tally.dropped += drop(row, key)
                    tally.owed -= chunk.size
                }
                WireResult.NO_SESSION -> {
                    attempts[key] = spentNow
                    return true
                }
                WireResult.UNCONFIRMED -> return true
                WireResult.UNPAID -> {
                    attempts[key] = spentNow
                    tally.unpaid += recipient
                    return true
                }
                WireResult.HELD -> {
                    attempts[key] = spentNow
                    return tally.blocked(party.ourDid)
                }
            }
        }
        return true
    }

    /**
     * A waking frame of [conversationId] has just gone to [recipient]: the receipts owed to it go behind
     * it, and the quiet rows this pass read for it may go behind it too, in a pass of their own.
     */
    private fun frameWent(conversationId: String, recipient: String, tally: Tally) {
        receipts.releaseBehind(conversationId, recipient)
        openBehind(recipient, tally)
    }

    /** [recipient] has just been sent a frame that can wake it: the quiet rows this pass read for it may go behind it, in the next pass. */
    private fun openBehind(recipient: String, tally: Tally) {
        if (recipient !in tally.quiet) return
        release(recipient)
    }

    /** Sends [frame] to [to]; a send that never ended (a cancellation) spends nothing of the budget under [key], which stood at [spent]. */
    /** From a held mailbox the link is dialled only for what the person did there. */
    private suspend fun send(frame: Frame, to: String, key: String, spent: Int, tally: Tally): WireResult = try {
        wire.send(frame.envelope, frame.from, to, dial = frame.from !in tally.mailboxes || frame.from in tally.dialled)
    } catch (e: CancellationException) {
        attempts[key] = spent
        throw e
    }

    /** The frame [row] owes now; null when the row has become moot. */
    private suspend fun frameFor(row: MessageControlOutboxEntity): Frame? {
        val entity = conversationDao.getConversationById(row.conversationId) ?: return null
        val conversation = ConversationMapper.toDomainModel(entity)
        val party = ControlParty.of(conversation, groupMemberDao, devices) ?: return null
        if (row.recipientDid !in party.recipients) return null
        return when (row.kind) {
            ControlOutboxKind.CONFIRM.name -> confirmFrameFor(row, conversation, party)
            ControlOutboxKind.MERGE.name -> mergeFrameFor(row, conversation, party)
            ControlOutboxKind.REACTION.name -> reactionFrameFor(row, conversation, party)
            ControlOutboxKind.PIN.name -> pinFrameFor(row, conversation, party)
            ControlOutboxKind.EDIT.name -> editFrameFor(row, conversation, party)
            ControlOutboxKind.PROFILE_NAME.name -> profileFrameFor(row, conversation, party)
            ControlOutboxKind.GROUP_NAME.name -> groupInfoFrameFor(row, conversation, party)
            ControlOutboxKind.PROFILE_AVATAR.name -> profileAvatarFrameFor(row, conversation, party)
            ControlOutboxKind.GROUP_AVATAR.name -> groupAvatarFrameFor(row, conversation, party)
            ControlOutboxKind.GCALL_START.name -> gcallStartFrameFor(row, conversation, party)
            ControlOutboxKind.GCALL_END.name -> {
                if (conversation.type != ConversationType.GROUP) return null
                Frame(GroupCallCodec.endFrameOf(GroupCallEnd(conversation.id, row.targetWireId), party.ourDid, row.recipientDid), party.ourDid)
            }
            ControlOutboxKind.GCALL_RING_KEY.name -> ringKeyFrameFor(row, conversation, party)
            ControlOutboxKind.DEVICES.name -> row.payload?.let { Frame(DeviceFrames.frameOf(DeviceFrames.TYPE_DEVICES, it, party.ourDid, row.recipientDid), party.ourDid) }
            ControlOutboxKind.SPARE.name -> row.payload?.let { Frame(DeviceFrames.frameOf(DeviceFrames.TYPE_SPARE, it, party.ourDid, row.recipientDid), party.ourDid) }
            ControlOutboxKind.COPY.name -> row.payload?.let { Frame(it, party.ourDid) }
            ControlOutboxKind.TIMER.name -> {
                // A chat whose lifetime was never set has nothing to tell
                if (conversation.disappearRev <= 0) return null
                val timer = ChatTimer(conversation.disappearSecs, conversation.disappearRev)
                Frame(ChatTimerCodec.frameOf(timer, party.ourDid, row.recipientDid), party.ourDid)
            }
            else -> null
        }
    }

    /**
     * The `reaction` [row] owes, from our reaction row on its message as it is now: the emoji we
     * hold, or a removal. Null when the message is gone, was deleted, is in another chat, or we hold
     * no row on it.
     */
    private suspend fun reactionFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        val target = messageDao.findBySenderAndWireId(row.targetSenderDid, row.targetWireId) ?: return null
        if (target.conversationId != conversation.id || !MessageControlOps.isTargetable(target)) return null
        val reaction = messageDao.getReaction(target.id, party.ourDid) ?: return null
        return Frame(ReactionCodec.frameOf(target.wireId, target.wireSenderId, reaction.emoji, reaction.at, party.ourDid, row.recipientDid), party.ourDid)
    }

    /**
     * The `pin` [row] owes, from the message as it is now: pinned until its end, or not pinned, with
     * the counter of the last pin frame it took. Null when the message is gone, deleted, view-once,
     * in another chat, or has taken no pin frame.
     */
    private suspend fun pinFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        val target = messageDao.findBySenderAndWireId(row.targetSenderDid, row.targetWireId) ?: return null
        if (target.conversationId != conversation.id || !MessageControlOps.isTargetable(target) || target.viewOnce) return null
        val at = target.pinnedAt ?: return null
        val until = target.pinnedUntil
        return Frame(PinCodec.frameOf(target.wireId, target.wireSenderId, until != null, until ?: 0L, at, party.ourDid, row.recipientDid), party.ourDid)
    }

    /**
     * The `message-edit` [row] owes, from the message as it is now: its text, its preview and the
     * counter of its last edit. Null when the message is gone, deleted, view-once, in another chat,
     * no longer ours under our DID in the chat, or was never edited.
     */
    private suspend fun editFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        val target = messageDao.findBySenderAndWireId(row.targetSenderDid, row.targetWireId) ?: return null
        if (target.conversationId != conversation.id || !MessageControlOps.isTargetable(target) || target.viewOnce) return null
        if (target.wireSenderId != party.ourDid) return null
        val at = target.editedAt ?: return null
        // The row keeps the preview without its picture, which is in its own table
        val stored = LinkPreviewCodec.decodeStored(target.linkPreview)
        val preview = stored?.let { if (it.hasThumb) it.copy(thumb = messageDao.thumbOf(target.id)) else it }
        val mentions = MentionsCodec.decodeStored(target.mentions, target.content)
        return Frame(MessageEditCodec.frameOf(target.wireId, at, target.content, preview, mentions, party.ourDid, row.recipientDid), party.ourDid)
    }

    /** The `profile` [row] owes, from our account as it is now; null when the chat is blocked or we have not renamed ourselves. */
    private suspend fun profileFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.blocked) return null
        val account = accountDao.get() ?: return null
        val name = account.displayName?.takeIf { account.nameRev > 0 } ?: return null
        return Frame(ProfileCodec.profileFrameOf(ProfileName(account.nameRev, name), null, party.ourDid, row.recipientDid), party.ourDid)
    }

    /** The `group-info` [row] owes, from the group as it is now; null unless we created it and its name was ever set. */
    private suspend fun groupInfoFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        val name = conversation.name?.takeIf { conversation.type == ConversationType.GROUP && conversation.nameRev > 0 && weCreated(conversation.id) } ?: return null
        return Frame(ProfileCodec.groupInfoFrameOf(conversation.id, ProfileName(conversation.nameRev, name), null, party.ourDid, row.recipientDid), party.ourDid, conversation.nameRev)
    }

    /**
     * The `profile` [row] owes about our picture, from our account as it is now: the picture, or its
     * removal when we have none or hide it from this contact. Null when the chat is not a direct,
     * unblocked one or we never set a picture.
     */
    private suspend fun profileAvatarFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.type != ConversationType.DIRECT || conversation.blocked) return null
        val rev = accountDao.get()?.avatarRev?.takeIf { it > 0 } ?: return null
        val jpeg = if (conversation.shareAvatar) avatarDao.own() else null
        return Frame(ProfileCodec.profileFrameOf(null, ProfileAvatar(rev, jpeg), party.ourDid, row.recipientDid), party.ourDid)
    }

    /** The `group-info` [row] owes about the group's picture, or its removal; null unless we created the group and its picture was ever set. */
    private suspend fun groupAvatarFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.type != ConversationType.GROUP || conversation.avatarRev <= 0 || !weCreated(conversation.id)) return null
        return Frame(ProfileCodec.groupInfoFrameOf(conversation.id, null, ProfileAvatar(conversation.avatarRev, avatarDao.of(conversation.id)), party.ourDid, row.recipientDid), party.ourDid, conversation.avatarRev)
    }

    /** The `gcall-start` [row] owes, from the body stored with it: only a group has one, and only with a body that reads. */
    private fun gcallStartFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.type != ConversationType.GROUP) return null
        val start = row.payload?.let { GroupCallCodec.parseStart(runCatching { JSONObject(it) }.getOrNull()) } ?: return null
        if (start.groupId != conversation.id || start.callId !in startedHere) return null
        return Frame(GroupCallCodec.startFrameOf(start, party.ourDid, row.recipientDid), party.ourDid)
    }

    /** The `gcall-ring-key` [row] owes, with our key in the group as it is now; null when we have none. */
    private suspend fun ringKeyFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        val seat = devices.ourDeviceDid(party.ourDid)
        val own = ringKeys.rows(conversation.id).firstOrNull { it.did == seat }
        val ringKey = GroupRingKey(conversation.id, own?.key ?: return null, own.n ?: return null)
        val type = if (seat == party.ourDid) DidCommTypes.GCALL_RING_KEY else DidCommTypes.GCALL_RING_KEY_DEVICE
        return Frame(GroupCallCodec.ringKeyFrameOf(ringKey, party.ourDid, row.recipientDid, type = type), party.ourDid)
    }

    /** The `contact-confirm` [row] owes: only a direct chat has one, and only with a proof that reads. */
    private fun confirmFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.type != ConversationType.DIRECT) return null
        val proof = row.payload?.let { Base64Url.decode(it, ContactFingerprint.PROOF_BYTES) } ?: return null
        return Frame(ContactConfirmCodec.frameOf(proof, party.ourDid, row.recipientDid), party.ourDid)
    }

    /**
     * Queues [recipient] for the [kind] row of [conversationId] and the message [targetSenderDid]
     * sent as [targetWireId] (both empty for the chat's timer), strictly later than any row it
     * replaces, so an ACK in flight cannot remove the new one. The row gets its send budget back.
     */
    private suspend fun queue(kind: ControlOutboxKind, conversationId: String, targetSenderDid: String, targetWireId: String, recipient: String, now: Long, payload: String? = null): String {
        val existing = outboxDao.queuedAt(kind.name, conversationId, targetSenderDid, targetWireId, recipient)
        val at = if (existing == null) now else maxOf(now, existing + 1)
        outboxDao.enqueue(
            MessageControlOutboxEntity(
                kind = kind.name,
                conversationId = conversationId,
                targetSenderDid = targetSenderDid,
                targetWireId = targetWireId,
                recipientDid = recipient,
                queuedAt = at,
                payload = payload,
            ),
        )
        val key = keyOf(kind.name, conversationId, targetSenderDid, targetWireId, recipient)
        attempts.remove(key)
        return key
    }

    private suspend fun remove(row: MessageControlOutboxEntity): Int = outboxDao.removeIfUnchanged(
        row.kind,
        row.conversationId,
        row.targetSenderDid,
        row.targetWireId,
        row.recipientDid,
        row.queuedAt,
    )

    private suspend fun drop(row: MessageControlOutboxEntity, key: String = keyOf(row)): Int {
        attempts.remove(key)
        immediate.remove(keyOf(row))
        return remove(row)
    }

    private fun keyOf(row: MessageControlOutboxEntity) = keyOf(row.kind, row.conversationId, row.targetSenderDid, row.targetWireId, row.recipientDid)

    private fun keyOf(kind: String, conversationId: String, targetSenderDid: String, targetWireId: String, recipient: String) = "$kind|$conversationId|$targetSenderDid|$targetWireId|$recipient"

    /** The `contact-merge` [row] owes: only a direct chat has one, and only with a body that reads. */
    private fun mergeFrameFor(row: MessageControlOutboxEntity, conversation: Conversation, party: ControlParty): Frame? {
        if (conversation.type != ConversationType.DIRECT) return null
        val merge = row.payload?.let { ContactMergeCodec.parse(runCatching { JSONObject(it) }.getOrNull()) } ?: return null
        return Frame(ContactMergeCodec.frameOf(merge, party.ourDid, row.recipientDid), party.ourDid)
    }

    /** [rev] is the revision of a `group-info`, which every member gets in a frame of their own. */
    private class Frame(val envelope: String, val from: String, val rev: Long? = null)

    /** What one pass has done so far; [held] ends it. */
    private class Tally(var owed: Int, val quiet: Set<String>, val mailboxes: Set<String>, val dialled: Set<String>) {
        var sent = 0
        var dropped = 0
        var held = false

        /** The recipients nobody pays for: asked once in a pass, and their other rows wait without a frame. */
        val unpaid = mutableSetOf<String>()

        /** Held mailboxes of ours whose link is down: the rest they owe waits, without a frame. */
        val down = mutableSetOf<String>()

        /** A frame from [ourDid] was held. False when the pass is to end; a held mailbox holds its own chat only. */
        fun blocked(ourDid: String): Boolean {
            if (ourDid in mailboxes) {
                down.add(ourDid)
                return true
            }
            held = true
            return false
        }

        /** [row] is gone from the outbox. */
        fun done(row: MessageControlOutboxEntity) {
            if (row.kind in OWED_KINDS) owed--
        }
    }

    /** The revision of a change made here to a name or picture held under [stored]. */
    private fun nextProfileRev(stored: Long): Long? {
        val now = clock()
        return ProfileCodec.nextRev(Revisions.held(stored, now), now)
    }

    companion object {
        private const val TAG = "CONTROL_OUTBOX"

        /** The kinds a pass sends and so counts as owed; a ring key waits for as long as its member is sent nothing else, and keeps no pass owed. */
        private val OWED_KINDS = setOf(
            ControlOutboxKind.TIMER.name,
            ControlOutboxKind.CONFIRM.name,
            ControlOutboxKind.MERGE.name,
            ControlOutboxKind.DELETE.name,
            ControlOutboxKind.EDIT.name,
            ControlOutboxKind.REACTION.name,
            ControlOutboxKind.PIN.name,
            ControlOutboxKind.PROFILE_NAME.name,
            ControlOutboxKind.GROUP_NAME.name,
            ControlOutboxKind.PROFILE_AVATAR.name,
            ControlOutboxKind.GROUP_AVATAR.name,
            ControlOutboxKind.GCALL_START.name,
            ControlOutboxKind.GCALL_END.name,
            ControlOutboxKind.DEVICES.name,
            ControlOutboxKind.SPARE.name,
            ControlOutboxKind.COPY.name,
        )

        /** The frames of the user's own actions that the other devices of the account are told of once the first one is ACKed. */
        private val SYNCED_KINDS = setOf(
            ControlOutboxKind.EDIT.name,
            ControlOutboxKind.REACTION.name,
            ControlOutboxKind.PIN.name,
            ControlOutboxKind.TIMER.name,
            ControlOutboxKind.GROUP_NAME.name,
            ControlOutboxKind.GROUP_AVATAR.name,
            ControlOutboxKind.GCALL_START.name,
        )

        /** The group-call frames: a call's room lives 12 hours, so they are owed no longer than that. */
        private val GCALL_KINDS = setOf(ControlOutboxKind.GCALL_START.name, ControlOutboxKind.GCALL_END.name)

        private fun maxAgeOf(kind: String) = if (kind in GCALL_KINDS) GroupCallRules.ROOM_LIFETIME_MS else MAX_AGE_MS

        /** The kinds that never leave before another frame to the same DID has, so a change of name or picture, a ring key, a device list or a spare bundle wakes nobody. */
        private val QUIET_KINDS = setOf(
            ControlOutboxKind.PROFILE_NAME.name,
            ControlOutboxKind.PROFILE_AVATAR.name,
            ControlOutboxKind.GROUP_NAME.name,
            ControlOutboxKind.GROUP_AVATAR.name,
            ControlOutboxKind.GCALL_END.name,
            ControlOutboxKind.GCALL_RING_KEY.name,
            ControlOutboxKind.DEVICES.name,
            ControlOutboxKind.SPARE.name,
        )

        /** The kinds one row sends one frame for, in the order a pass sends them (a `DELETE` row batches and goes first). */
        private val SINGLE_FRAME_KINDS = listOf(
            ControlOutboxKind.GCALL_START.name,
            ControlOutboxKind.EDIT.name,
            ControlOutboxKind.REACTION.name,
            ControlOutboxKind.PIN.name,
            ControlOutboxKind.TIMER.name,
            ControlOutboxKind.CONFIRM.name,
            ControlOutboxKind.MERGE.name,
            ControlOutboxKind.PROFILE_NAME.name,
            ControlOutboxKind.GROUP_NAME.name,
            ControlOutboxKind.PROFILE_AVATAR.name,
            ControlOutboxKind.GROUP_AVATAR.name,
            ControlOutboxKind.GCALL_END.name,
            ControlOutboxKind.GCALL_RING_KEY.name,
            ControlOutboxKind.DEVICES.name,
            ControlOutboxKind.SPARE.name,
            ControlOutboxKind.COPY.name,
        )

        /** Sends a row gets per process before a pass leaves it alone. */
        const val MAX_ATTEMPTS = 5

        /** How long a row stays owed: 31 days. */
        const val MAX_AGE_MS = 31L * 24 * 60 * 60 * 1000
    }
}
