package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.data.whistle.MailboxState
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.devices.RelinkHold
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.rebind.ChatMove
import com.nyx.nyxchat.domain.rebind.ChatMoves
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.rebind.LeaveRoute
import com.nyx.nyxchat.domain.rebind.RebindLists
import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * The moving half of `navia/1.0/did-rebind` (`docs/protocols/mailboxes.md`): a direct chat on a main DID `O`
 * gets a mailbox `N`, and the contact is told inside the chat's own ratchet session, through `N`'s socket,
 * so the main account sends nothing and the mediator sees only that `N` forwarded a sealed frame.
 *
 * Until the contact answers on `N` (a session to `N` exists), the chat stays on `O`. Then the chat's own DID,
 * our messages, tombstones, reactions and quotes move to `N`, and `O` is closed 2 to 5 days later, at a time
 * drawn once. A rebind that is not answered for 14 days is sent again, and the chat is then a quiet one ([RebindProgress.quiet]).
 *
 * Below the maximum level the same frame goes the other way: a chat on a mailbox `M` gets a fresh main DID `D`, the rebind is
 * packed from `M` and still written on `M`'s link, and `M` is closed 2 to 5 days after the contact answered on `D`. The row of
 * `M` carries that move in `moves_to`, and a row has `replaces` or `moves_to`, never both. A rebind that is not answered is never
 * given up before [ABANDON_AFTER_MS], the time the mediator keeps a queued frame.
 */
@Singleton
class DidRebindSender @Inject constructor(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val naviaRepository: NaviaRepository,
    private val naviaManager: NaviaManager,
    private val receiveDids: ReceiveDidFactory,
    private val registry: MailboxRegistry,
    private val links: MailboxLinks,
    private val mediatorOrigin: MediatorOriginConfig,
    private val advertiser: MediatorAuthAdvertiser,
    private val settleMainSocket: dagger.Lazy<MainSocketSettler>,
    private val pay: PayFunding,
    private val routing: MediatorRoutingRepository,
    private val invites: InviteRepository,
    private val chatDeleteOutbox: ChatDeleteOutboxDao,
    private val groupLeaveOutbox: GroupLeaveOutboxDao,
    private val groupRemoveOutbox: GroupRemoveOutboxDao,
    private val groupMemberDao: GroupMemberDao,
    private val transaction: DatabaseTransactionRunner,
    private val rosterLock: RosterLock,
    private val groups: dagger.Lazy<GroupRepository>,
    private val devices: PeerDevices = PeerDevices.None,
    private val lists: RebindLists = RebindLists.None,
    private val account: LinkedDevices = LinkedDevices.Single,
    private val deviceDids: DeviceReceiveDids = DeviceReceiveDids.None,
    private val engagedCall: EngagedCallHook = NoEngagedCallHook(),
    private val backup: BackupOutdated = BackupOutdated.None,
    private val relink: dagger.Lazy<RelinkHold> = dagger.Lazy { RelinkHold { false } },
) : RebindProgressSource,
    GroupMoveLeave,
    ChatMoves {
    internal var clock: () -> Long = System::currentTimeMillis
    internal var random: Random = Random.Default

    /** The earliest the next mailbox close may leave, and when the last pass ran; in memory only, they pace the closes of one run. */
    private var nextCloseAt = 0L
    private var lastPassAt: Long? = null

    /** The DIDs of rebinds that [start] has made and not yet marked sent: [settle] leaves them alone. */
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Starts the move of one chat that has none yet, forward at the maximum level and back below it; false when there is none, or a call is on, or it could not be started. */
    suspend fun moveNext(): Boolean = starting.withLock {
        // Only the main device moves chats: a linked device speaks as device DIDs, and a `did-rebind` from it would carry the wrong list and key
        if (!account.isMain() || engagedCall.isCallEngaged.value) return@withLock false
        // A move takes the list of the linked devices with it: not while one is on the way out, or the person has yet to say
        if (relink.get().holdsMoves()) return@withLock false
        val back = !receiveDids.usesMailboxes()
        val next = (if (back) unmovedBack() else unmoved()).shuffled(random).firstOrNull() ?: return@withLock false
        start(next, back)
    }

    /** One start at a time: the schedule and the move after a restore both call [moveNext]. */
    private val starting = Mutex()

    /** The chats and the groups that still wait for their move onto a mailbox. */
    suspend fun unmoved(): List<Conversation> {
        val onMailbox = registry.all().mapNotNull { it.conversation }.toSet()
        return movableChats().filter { it.id !in onMailbox && it.ownDid()?.let { did -> !registry.isMailbox(did) } == true }
    }

    /** The chats and the groups on a mailbox that is free of a move, which wait for their move back to the main account. A whistle is never one of them. */
    suspend fun unmovedBack(): List<Conversation> {
        if (!registry.hasAny()) return emptyList()
        val free = registry.all()
            .filter { it.state == MailboxState.ACTIVE.name && it.replaces == null && it.movesTo == null }
            .mapNotNull { row -> row.conversation?.let { it to row.did } }
            .toMap()
        return movableChats().filter { free[it.id] != null && free[it.id] == it.ownDid() }
    }

    /** How many chats wait for the move the level asks for. */
    suspend fun waiting(): Int = if (receiveDids.usesMailboxes()) unmoved().size else unmovedBack().size

    /** The active direct chats and the groups we are still in: a group the user is no longer in has no own member row and is left out. */
    private suspend fun movableChats(): List<Conversation> {
        val groups = conversationDao.getConversationsByType(ConversationType.GROUP.name)
            .map { ConversationMapper.toDomainModel(it) }
            .filter { it.status == ConversationStatus.ACTIVE && groupMemberDao.getSelfMember(it.id) != null }
        return conversationDao.getActiveDirectConversations().map { ConversationMapper.toDomainModel(it) } + groups
    }

    /**
     * A hidden chat is not counted: "0 of 5" beside a list of 3 would show that hidden chats exist. It moves with the rest all the same.
     * At the maximum level [RebindProgress.moved] counts the chats on a mailbox, below it the chats that are not.
     * A linked device moves no chat ([moveNext]), so it has no progress to show: its mailboxes are those of its own DIDs.
     */
    override suspend fun progress(): RebindProgress {
        if (!account.isMain()) return RebindProgress(0, 0)
        val active = conversationDao.getActiveDirectConversations().map { ConversationMapper.toDomainModel(it) }.filterNot { it.isHidden }
        val back = !receiveDids.usesMailboxes()
        val onMailbox = if (registry.hasAny()) active.filter { conversation -> conversation.ownDid()?.let { registry.isMailbox(it) } == true } else emptyList()
        val left = (if (back) onMailbox else active - onMailbox.toSet()).map { it.id }.toSet()
        val quiet = registry.quietMoves() intersect left
        val waiting = registry.rebinding().count { (it.movesTo != null) == back && it.conversation in left - quiet && it.rebindSentAt != 0L && it.confirmedAt == 0L }
        return RebindProgress(active.size - left.size, active.size, waiting, back, quiet.size)
    }

    /** Our move of [conversationId] whose rebind went out and has no answer yet. */
    private suspend fun unansweredRow(conversationId: String): MailboxEntity? = registry.rebinding().firstOrNull { it.conversation == conversationId && it.rebindSentAt != 0L && it.confirmedAt == 0L }

    override suspend fun <T> holdingMoves(block: suspend () -> T): T = starting.withLock { block() }

    override suspend fun unanswered(conversationId: String): ChatMove? = unansweredRow(conversationId)?.move()?.let { ChatMove(it.old, it.new) }

    override suspend fun giveUp(conversationId: String) {
        val move = unansweredRow(conversationId)?.move() ?: return
        undo(move)
        Logger.i(TAG, "A chat move crossed the contact's and was given up")
    }

    /**
     * One move of a chat as the rebind needs it: the chat leaves [old] for [new], and the rebind is written on the link of [link], always a
     * mailbox of ours. Forward that is the new mailbox, back it is the old one, so nothing packed from a mailbox leaves on the main socket.
     */
    private class Move(val link: String, val old: String, val new: String, val back: Boolean)

    private fun MailboxEntity.move(): Move? = when {
        replaces != null -> Move(did, replaces, did, back = false)
        movesTo != null -> Move(did, did, movesTo, back = true)
        else -> null
    }

    /**
     * Records that the rebind of [move] went out. Back, D's `in` mark is funded only now: a rebind that never left, or an attempt that
     * is tried again every few minutes, spends no token. A failed fund leaves D parked, as for any DID without a token.
     *
     * The first send puts every backup out of date. A [resend] changes nothing about that.
     */
    private suspend fun markSent(move: Move, at: Long, group: Boolean, resend: Boolean = false) {
        if (!resend) backup.mark()
        if (!move.back) return registry.markRebindSent(move.new, move.old, at)
        registry.markBackSent(move.link, at)
        try {
            pay.fund(emptyList(), MarkKind.IN, move.new, group)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The main DID of a chat move back was not funded (${e.javaClass.simpleName})")
        }
    }

    /** Takes back a move that did not happen: forward the new mailbox is closed again, back the new main DID is closed and its keys go. The chat stays where it was. */
    private suspend fun undo(move: Move) {
        if (move.back) {
            registry.clearMoveBack(move.link)
            advertiser.advertiseClosing(move.new)
            lists.dropped(move.new)
            pay.forget(listOf(move.new))
            try {
                naviaManager.removeDidKeysIfOpen(move.new)
            } catch (e: NaviaClosedException) {
                Logger.w(TAG, "The keys of a main DID that was not moved to were not removed: Navia is closed")
            }
        } else {
            registry.clearRebind(move.new)
            receiveDids.discard(move.new)
            lists.dropped(move.new)
        }
    }

    /** Makes the end of a move that [conversation] has not got: forward a mailbox that replaces [old]; back a main DID that the mailbox [old] names. Null when it could not be made. */
    private suspend fun open(conversation: Conversation, old: String, back: Boolean): Move? {
        val endpoint = mediatorOrigin.origin ?: return null
        return try {
            if (back) {
                openBack(conversation, old, endpoint)
            } else {
                val new = receiveDids.create(endpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID), conversation.id, replaces = old)
                Move(new, old, new, back = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A DID for a chat move could not be made (${e.javaClass.simpleName})")
            null
        }
    }

    /**
     * The main DID the mailbox [mailbox] moves back to: made with Navia and not through the receive-DID factory, which decides by the level at
     * the time of the call. It is recorded on the mailbox before anything is sent, and the main socket is up for its advertise. Its `in`
     * mark is funded by [markSent], once the rebind is out.
     */
    private suspend fun openBack(conversation: Conversation, mailbox: String, endpoint: String): Move? {
        val new = naviaManager.generateDid(endpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID))
        if (!registry.startMoveBack(mailbox, new)) {
            naviaManager.removeDidKeysIfOpen(new)
            return null
        }
        val move = Move(mailbox, mailbox, new, back = true)
        try {
            settleMainSocket.get().bringUp()
        } catch (e: Exception) {
            withContext(NonCancellable) { undo(move) }
            throw e
        }
        return move
    }

    /** The DID [move] ends on is advertised on the main socket, with the attributes of the chat, before any frame names it; always true for a move forward. */
    private suspend fun announced(move: Move): Boolean = !move.back || advertiser.advertise(move.new, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)) is Result.Success

    /**
     * Runs [block] on the move [open] made. A move back dials the link of the mailbox first, so a mailbox that cannot be reached makes no DID
     * and spends nothing, and its row counts as in flight from before it is written, so a pass does not take it for a leftover.
     */
    private suspend fun moving(conversation: Conversation, old: String, back: Boolean, block: suspend (Move) -> Boolean): Boolean {
        if (back && !links.dial(old)) return false
        if (back) inFlight += old
        var made: Move? = null
        try {
            val move = open(conversation, old, back) ?: return false
            made = move
            inFlight += move.link
            return block(move)
        } finally {
            made?.let { inFlight -= it.link }
            if (back) inFlight -= old
        }
    }

    /** A rebind that left, or whose fate is unknown, is a sent one; only one that did not leave takes the move back. */
    private suspend fun sentOrUndone(move: Move, left: Boolean, group: Boolean): Boolean {
        if (left) {
            markSent(move, clock(), group)
            return true
        }
        // Not a rebind any more: the row only waits for its close
        undo(move)
        return false
    }

    private suspend fun start(conversation: Conversation, back: Boolean): Boolean {
        if (conversation.type == ConversationType.GROUP) return startGroup(conversation, back)
        val old = conversation.ownDid() ?: return false
        // Read again: the contact's own move may have been applied since the chat was picked
        val peer = conversationDao.getConversationById(conversation.id)?.let { ConversationMapper.toDomainModel(it) }?.peerDid() ?: return false
        return moving(conversation, old, back) { move -> sentOrUndone(move, sendToContact(conversation.id, move, peer), group = false) }
    }

    /**
     * Sends the rebind of a chat and notes whether its contact follows: not when the mediator refused the frame, nor when this is a [resend] of
     * one that had no answer. Such a chat is tried on and on, but it leaves the strip above the chat list ([RebindProgress.inStrip]).
     */
    private suspend fun sendToContact(conversationId: String, move: Move, peer: String, resend: Boolean = false): Boolean {
        val delivery = send(move, peer)
        if (resend || delivery != Delivery.Unsent) registry.setQuietMove(conversationId, resend || delivery == Delivery.Refused)
        return delivery.left
    }

    /** [send] after [announced], for a rebind to one peer. */
    private suspend fun send(move: Move, peer: String, devicesToo: Boolean = false): Delivery = if (announced(move)) deliver(move, peer, devicesToo) else Delivery.Unsent

    /** What became of a frame: [Taken] or [Refused] by the mediator, [Unknown] when it was written and no answer came, [Unsent] when it did not leave or has to wait. */
    private enum class Delivery {
        Taken,
        Unknown,
        Refused,
        Unsent,
        ;

        /** The frame may be on the mediator: it counts as sent, and the resend and the abandon of a sent rebind take over. */
        val left get() = this == Taken || this == Unknown
    }

    /**
     * Packs the `did-rebind` from the old DID to [peer] and writes it on the link of [move]. A group member's
     * linked devices are told at once when [devicesToo]; a chat's are told once the contact answered ([confirm]), since a move given up
     * after a crossing would leave a device on a mailbox that is gone.
     */
    private suspend fun deliver(move: Move, peer: String, devicesToo: Boolean): Delivery {
        val envelope = rebindEnvelope(move.old, peer, move.new) ?: return Delivery.Unsent
        val frame = (naviaRepository.packRouted(envelope, move.old, peer) as? Result.Success)?.data ?: return Delivery.Unsent
        val delivery = when (val answer = links.sendVia(move.link, frame)) {
            is AckResult.Acked -> Delivery.Taken
            is AckResult.TimedOut, is AckResult.Failed -> Delivery.Unknown
            is AckResult.Nacked -> if (answer.code in NOT_NOW) Delivery.Unsent else Delivery.Refused
            is AckResult.NotConnected -> Delivery.Unsent
        }
        if (delivery.left && devicesToo) tellDevices(move, peer, envelope)
        return delivery
    }

    private suspend fun rebindEnvelope(old: String, peer: String, new: String): String? {
        val bundle = (naviaRepository.mintRatchetBundle(new) as? Result.Success)?.data ?: return null
        return JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("type", DidCommTypes.DID_REBIND)
            .put("from", old)
            .put("to", JSONArray().put(peer))
            .put("body", JSONObject().put("did", new).put("rk", bundle.encoded()).also { body -> lists.listFor(old, new)?.let { body.put("devices", Base64Url.encode(it)) } })
            .toString()
    }

    /** The linked devices of [peer] hold their own sessions with the old DID: each one that has one is told as well, and no `init` asks for the rest. */
    private suspend fun tellDevices(move: Move, peer: String, envelope: String) {
        for (device in devices.linkedOf(peer)) {
            if (naviaManager.awaitsRatchetSession(move.old, device)) continue
            val copy = (naviaRepository.packRouted(envelope, move.old, device) as? Result.Success)?.data ?: continue
            links.sendVia(move.link, copy)
        }
    }

    /** Starts the move of one group; the rebind goes to every current member over its own session. */
    private suspend fun startGroup(group: Conversation, back: Boolean): Boolean {
        val old = group.ownDid() ?: return false
        return moving(group, old, back) { move ->
            val members = groupMemberDao.getOtherMemberDids(group.id)
            // One full attempt that a member took is the send: the others are tried again by [retryUnanswered], never all of them at once
            sentOrUndone(move, sendGroup(move, members) > 0 || members.isEmpty(), group = true)
        }
    }

    /** Sends the `did-rebind` of [move] to each of [members], from the old DID's sessions, on the link of [move]; returns how many the mediator took. */
    private suspend fun sendGroup(move: Move, members: List<String>): Int = if (announced(move)) members.count { deliver(move, it, devicesToo = true).left } else 0

    /**
     * One group row of [settle]. The group moves as soon as the rebinds went out: a member who applied one has dropped the session with the
     * old DID, so whatever still left from it would be unreadable there, for as long as the slowest member takes. From then on the old DID
     * only receives. Frames to a member who has no session on the new DID yet wait for it, as for any member without one. The old DID is
     * closed hours after the move, once nothing is owed from it and every member has a session on the new one, or after [HOLD_OLD_MS].
     */
    private suspend fun settleGroup(row: MailboxEntity, move: Move, group: Conversation, now: Long, wanted: Boolean, mayWrite: () -> Boolean) {
        val ours = groupMemberDao.getSelfMember(group.id)
        if (row.confirmedAt == 0L && (ours == null || ours.groupDid != move.old || group.status != ConversationStatus.ACTIVE)) {
            // We left or were removed before the move: the group is no longer ours to move. A leave queued from the new DID goes out first
            if (groupLeaveOutbox.hasQueuedFrom(move.new) || groupRemoveOutbox.hasQueuedFrom(move.new)) {
                groupLeaveOutbox.dropQueuedBefore(move.new, now - HOLD_OLD_MS)
                return
            }
            undo(move)
            return
        }
        val members = groupMemberDao.getOtherMemberDids(group.id)
        when {
            row.rebindSentAt == 0L -> when {
                !wanted -> undo(move)
                leftoverUnstamped(row, now) -> registry.setCloseAt(move.link, now + LEFTOVER_AGE_MS)
                now >= row.oldCloseAt -> if (mayWrite() && (sendGroup(move, members) > 0 || members.isEmpty())) markSent(move, now, group = true)
            }
            row.confirmedAt == 0L -> confirmGroup(group, move, now)
            else -> {
                if (now - row.confirmedAt < HOLD_OLD_MS) {
                    retryUnanswered(row, move, members, now, mayWrite)
                } else {
                    groupLeaveOutbox.dropQueuedBefore(move.new, now - HOLD_OLD_MS)
                }
                if (now >= row.oldCloseAt && !owesFrames(move.old) && !heldForMembers(row, move, ours != null, members, now)) closeOld(move)
            }
        }
    }

    private class Retry(val failures: Int, val nextAt: Long)

    private val retries = ConcurrentHashMap<String, Retry>()
    private val owedResend: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * After the move, members who have no session on the new DID get the rebind again, each on a backoff that doubles up to a day, and
     * those whose session appeared are owed what we sent them from the old DID in between. A member who is only offline picks up the first
     * rebind from the mediator and ignores the later ones.
     */
    private suspend fun retryUnanswered(row: MailboxEntity, move: Move, members: List<String>, now: Long, mayWrite: () -> Boolean) {
        // Asked once a move, and only when a member of it is due
        val turn = lazy { mayWrite() }
        for (member in members) {
            val key = move.new + member
            if (!naviaManager.awaitsRatchetSession(move.new, member)) {
                retries.remove(key)
                if (owedResend.add(key)) naviaRepository.oweRatchetResend(move.new, member)
                continue
            }
            val retry = retries[key]
            if ((retry?.nextAt ?: (row.rebindSentAt + HOUR_MS)) - now in 1..DAY_MS || !turn.value) continue
            val failures = (retry?.failures ?: 0) + 1
            retries[key] = Retry(failures, now + (HOUR_MS shl failures.coerceAtMost(5)).coerceAtMost(DAY_MS))
            send(move, member, devicesToo = true)
        }
    }

    /** Whether the old DID stays open: a member who has no session with the new DID yet may still write to it, for up to [HOLD_OLD_MS]. */
    private suspend fun heldForMembers(row: MailboxEntity, move: Move, stillOurs: Boolean, members: List<String>, now: Long): Boolean = stillOurs && now - row.confirmedAt < HOLD_OLD_MS && members.any { naviaManager.awaitsRatchetSession(move.new, it) }

    /** The frames opened, by pair. */
    fun arrivals() = naviaManager.ratchetArrivals()

    private val reissued = ConcurrentHashMap<String, Long>()

    /**
     * A frame of [peerDid] arrived on [ourDid]. When [ourDid] is the new DID of a move still waiting for its answer, the contact answered
     * and the move is settled at once, not at the next pass. When it is the old DID of a group that moved, a member who still writes there
     * has not applied the rebind, so they get it again, once per arrival and not more than once a day.
     */
    suspend fun onArrival(ourDid: String, peerDid: String) {
        val rows = registry.rebinding()
        if (rows.any { it.confirmedAt == 0L && it.rebindSentAt != 0L && it.move()?.new == ourDid }) return settle(onArrival = true)
        val row = rows.firstOrNull { it.move()?.old == ourDid && it.confirmedAt != 0L && it.conversation != null } ?: return
        val move = row.move() ?: return
        val groupId = row.conversation ?: return
        val now = clock()
        if (now - row.confirmedAt >= HOLD_OLD_MS || peerDid !in groupMemberDao.getOtherMemberDids(groupId)) return
        if (!naviaManager.awaitsRatchetSession(move.new, peerDid)) return
        val last = reissued[ourDid + peerDid]
        if (last != null && now - last in 0 until DAY_MS) return
        reissued[ourDid + peerDid] = now
        // Minutes after the frame, so a frame that reaches the old DID does not show on the new one at once
        scope.launch {
            delay(spreadMs(REISSUE_MIN_MS, REISSUE_MAX_MS))
            unlessLocked(Unit) { send(move, peerDid, devicesToo = true) }
        }
    }

    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private suspend fun moveOf(groupId: String): Move? = registry.rebinding().firstOrNull { it.conversation == groupId }?.move()

    override suspend fun ownMoveEnds(groupId: String): List<String> = moveOf(groupId)?.let { listOf(it.old, it.new) } ?: emptyList()

    override suspend fun beforeLeave(groupId: String) {
        val move = moveOf(groupId) ?: return
        links.dial(move.link)
    }

    override suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>): Map<String, List<LeaveRoute>> {
        val move = moveOf(groupId) ?: return emptyMap()
        if (ourDid != move.old && ourDid != move.new) return emptyMap()
        val without = recipients.filter { naviaManager.awaitsRatchetSession(move.new, it) }.toSet()
        // The second DID's frames wait minutes behind the first's, so the two never leave together
        val delay = if (without.isEmpty()) 0L else spreadMs(LEAVE_GAP_MIN_MS, LEAVE_GAP_MAX_MS)
        return recipients.associateWith { member ->
            // A member with no session on the new DID may not have applied the move: they get the leave from the old DID too
            if (member in without) listOf(LeaveRoute(move.old), LeaveRoute(move.new, delay)) else listOf(LeaveRoute(move.new))
        }
    }

    /** Moves the group onto [new]: our own member row, what we sent, what is queued and the marks, in one transaction. */
    private suspend fun confirmGroup(group: Conversation, move: Move, now: Long) {
        val (old, new) = move.old to move.new
        rosterLock.mutex.withLock {
            transaction {
                val members = groupMemberDao.getOtherMemberDids(group.id)
                groupMemberDao.moveDid(group.id, old, new, now)
                messageDao.rebindSender(group.id, old, new)
                lists.moved(old, new)
                groupRemoveOutbox.reown(group.id, old, new)
                rebuildGroupParticipants(conversationDao, groupMemberDao, group.id, old, new)
                // The marks on each member renew on the new DID's socket from now on: the mailbox's link forward, the main socket back
                for (member in members) pay.moveMarks(member, old, if (move.back) null else new)
                for (member in members) {
                    if (!naviaManager.awaitsRatchetSession(new, member)) naviaRepository.oweRatchetResend(new, member)
                }
                registry.markRebindConfirmed(move.link, now, now + random.nextLong(GROUP_CLOSE_MIN_MS, GROUP_CLOSE_MAX_MS + 1))
            }
        }
        // Sends, so not inside the write above, which every other writer waits for
        lists.afterMoved()
        // Outside the lock, which it takes itself: an admin who left may have named the new DID before our row had it
        groups.get().settleAdmin(group.id)
        settleMainSocket.get()()
        Logger.i(TAG, if (move.back) "A group moved back to the main account" else "A group moved to its mailbox")
    }

    /**
     * Moves each chat whose contact answered, sends again those that waited 14 days, closes the old DIDs that
     * are due, and closes the mailbox of a chat that was deleted a day ago. A move the level no longer asks for is
     * undone while it is unsent and left to its answer once it is sent (see [wanted]).
     */
    suspend fun settle(onArrival: Boolean = false) = settling.withLock {
        val now = clock()
        closeOrphans(now)
        val maximum = receiveDids.usesMailboxes()
        // In no order, so one move that cannot be written does not keep the others waiting behind it
        for (row in registry.rebinding().shuffled(random)) {
            val move = row.move() ?: continue
            val mayWrite = { takesTurn(now, maximum, onArrival) }
            if (row.did in inFlight) continue
            // A row still being made, or being closed, is not a rebind to act on; one stuck in the making is let go after a day, and a
            // move back whose mailbox closes under it (its chat was deleted) takes its main DID with it
            if (row.state != MailboxState.ACTIVE.name) {
                when {
                    row.state == MailboxState.PREPARING.name -> letGoWhenStuck(row, now)
                    row.state == MailboxState.CLOSING.name && move.back && row.confirmedAt == 0L -> undo(move)
                }
                continue
            }
            val conversation = row.conversation?.let { conversationDao.getConversationById(it) }?.let { ConversationMapper.toDomainModel(it) }
            val wanted = move.back != maximum
            if (conversation?.type == ConversationType.GROUP) {
                settleGroup(row, move, conversation, now, wanted, mayWrite)
                continue
            }
            val peer = conversation?.peerDid()
            if (conversation == null || peer == null) {
                // A confirmed move back lives on its main DID, which the delete of the chat owns: only the mailbox goes to the closer
                if (move.back && row.confirmedAt != 0L) closeOld(move) else undo(move)
                continue
            }
            when {
                // Made, but the process ended before the rebind was sent: only once it has been seen so for a while, so a rebind that is
                // being sent right now is not sent twice
                row.rebindSentAt == 0L -> when {
                    !wanted -> undo(move)
                    leftoverUnstamped(row, now) -> registry.setCloseAt(move.link, now + LEFTOVER_AGE_MS)
                    now >= row.oldCloseAt -> if (mayWrite() && sendToContact(conversation.id, move, peer)) markSent(move, now, group = false)
                }
                row.confirmedAt == 0L && !naviaManager.awaitsRatchetSession(move.new, peer) -> confirm(conversation, move, now, mayWrite)
                row.confirmedAt == 0L && wanted && now - row.rebindSentAt !in 0 until RESEND_AFTER_MS -> if (mayWrite() && sendToContact(conversation.id, move, peer, resend = true)) markSent(move, now, group = false, resend = true)
                row.confirmedAt == 0L && !wanted && now - row.rebindSentAt >= ABANDON_AFTER_MS -> undo(move)
                // A chat that moved to a mailbox while the level fell is moved back in its turn, so its old DID is not kept open for days
                // The old DID keeps its sessions until the contact's linked devices heard of the move, for so long
                row.confirmedAt != 0L && now - row.confirmedAt < HOLD_OLD_MS && registry.owesTell(conversation.id) -> if (mayWrite()) tellOwed(conversation.id, move, peer)
                row.confirmedAt != 0L && !move.back && !maximum && row.oldCloseAt > now + HASTEN_MAX_MS -> registry.setCloseAt(move.link, now + spreadMs(HASTEN_MIN_MS, HASTEN_MAX_MS))
                row.confirmedAt != 0L && now >= row.oldCloseAt && !(move.back && owesFrames(move.link)) -> closeOld(move)
            }
        }
        // A normal contact deleted since the last pass may have been the last one the main socket was for
        if (registry.hasAny()) settleMainSocket.get()()
    }

    /**
     * Whether a mailbox whose rebind was never sent is still to be given its wait: it has none, or one further ahead than the
     * wait is long, which a clock set back leaves. Every due time here is judged so, so that such a clock stops nothing.
     */
    private fun leftoverUnstamped(row: MailboxEntity, now: Long): Boolean = row.oldCloseAt == 0L || row.oldCloseAt - now > LEFTOVER_AGE_MS

    /** At Maximum, when the next rebind may be written. */
    private var nextSendAt = 0L

    /**
     * Whether a settle pass may write a rebind on a mailbox now. At Maximum one mailbox at a time, minutes apart, also when
     * several resends fall due together, and never as the answer to a frame.
     */
    private fun takesTurn(now: Long, maximum: Boolean, onArrival: Boolean): Boolean {
        if (!maximum) return true
        if (onArrival || nextSendAt - now in 1..CLOSE_GAP_MAX_MS) return false
        nextSendAt = now + spreadMs(CLOSE_GAP_MIN_MS, CLOSE_GAP_MAX_MS)
        return true
    }

    /** One pass at a time: the schedule and the arrival of a contact's first frame both settle. */
    private val settling = Mutex()

    /**
     * Collects the mailboxes nothing needs and closes the ones that are due, one per random gap of tens of minutes: a run of `mailbox-close`
     * frames would tie the mailboxes together. Collected are a row that is CLOSING (it waits for its due time and for the
     * frames it still owes), one whose chat is gone, and one no chat, invite or group holds (a scan that made no chat, a
     * process that ended inside a mint): each waits a day first, so what is still being made is not taken.
     */
    private suspend fun closeOrphans(now: Long) {
        // Sessions end at lock, so most due times pass with the app closed. A row that is already overdue when a pass runs after a
        // pause gets a new due time hours ahead, or the first unlock would close them all in a run.
        val previous = lastPassAt
        lastPassAt = now
        val overdueBefore = if (previous == null || now - previous > PASS_PAUSE_MS) now else previous
        val rows = registry.all()
        val held = if (rows.any { it.conversation == null && it.replaces == null && it.state != MailboxState.CLOSING.name }) heldDids() else null
        var due: MailboxEntity? = null
        for (row in rows) {
            if (row.state == MailboxState.CLOSING.name) {
                when {
                    row.oldCloseAt < overdueBefore -> registry.setCloseAt(row.did, now + spreadMs(RESPREAD_MIN_MS, RESPREAD_MAX_MS))
                    due == null && now >= row.oldCloseAt && !owesFrames(row.did) -> due = row
                }
                continue
            }
            if (row.replaces != null || row.movesTo != null) continue
            val orphan = when {
                row.conversation != null -> conversationDao.getConversationById(row.conversation) == null
                held != null -> row.did !in held
                else -> false
            }
            when {
                !orphan -> if (row.oldCloseAt != 0L) registry.setCloseAt(row.did, 0L)
                row.oldCloseAt == 0L -> registry.setCloseAt(row.did, now + ORPHAN_GRACE_MS)
                now >= row.oldCloseAt -> receiveDids.discard(row.did)
            }
        }
        val next = due ?: return
        if (nextCloseAt - now in 1..CLOSE_GAP_MAX_MS) return
        nextCloseAt = now + spreadMs(CLOSE_GAP_MIN_MS, CLOSE_GAP_MAX_MS)
        // One that cannot be closed (its link never authenticates) must not stand in front of the others
        if (!receiveDids.close(next.did)) registry.setCloseAt(next.did, now + spreadMs(RETRY_MIN_MS, RETRY_MAX_MS))
    }

    private fun spreadMs(min: Long, max: Long): Long = random.nextLong(min, max + 1)

    /** The DIDs a chat, a group or a pending invite holds; null when they cannot be read now, so nothing is collected on a guess. */
    private suspend fun heldDids(): Set<String>? = try {
        (routing.conversationReceiveDids() + invites.pendingInviteDidsStrict() + deviceDids.linkDids()).toSet()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The DIDs in use could not be read (${e.javaClass.simpleName})")
        null
    }

    /** Whether a frame is still owed from [did]: a chat delete, a group leave or a group remove must leave on its link first. */
    private suspend fun owesFrames(did: String): Boolean = chatDeleteOutbox.hasQueuedFrom(did) || groupLeaveOutbox.hasQueuedFrom(did) || groupRemoveOutbox.hasQueuedFrom(did) || registry.owesSync(did)

    /** A rebind mailbox that stayed unfinished for a day is no rebind: its chat stays on the old DID and the mailbox is closed. */
    private suspend fun letGoWhenStuck(row: MailboxEntity, now: Long) {
        when {
            row.oldCloseAt == 0L -> registry.setCloseAt(row.did, now + ORPHAN_GRACE_MS)
            now >= row.oldCloseAt -> {
                registry.clearRebind(row.did)
                receiveDids.discard(row.did)
                lists.dropped(row.did)
            }
        }
    }

    /** Sends the contact's linked devices the rebind [confirm] put off. */
    private suspend fun tellOwed(conversationId: String, move: Move, peer: String) {
        val envelope = rebindEnvelope(move.old, peer, move.new) ?: return
        tellDevices(move, peer, envelope)
        registry.setOwedTell(conversationId, false)
    }

    private suspend fun confirm(conversation: Conversation, move: Move, now: Long, mayWrite: () -> Boolean) {
        val (old, new) = move.old to move.new
        val peer = conversation.peerDid() ?: return
        // Built before the lists move on, so the copies carry the list of this move
        val envelope = rebindEnvelope(old, peer, new)
        val rebound = conversation.participants.map { if (it.isCurrentUser) it.copy(userId = new) else it }
        messageDao.rebindSender(conversation.id, old, new)
        conversationDao.updateParticipants(conversation.id, ConversationMapper.serializeParticipants(rebound))
        lists.moved(old, new)
        lists.afterMoved()
        registry.markRebindConfirmed(move.link, now, now + random.nextLong(CLOSE_MIN_MS, CLOSE_MAX_MS + 1))
        registry.setQuietMove(conversation.id, quiet = false)
        // The marks on the peer now renew on the new DID's socket: the mailbox's link forward, the main socket back
        pay.moveMarks(peer, old, if (move.back) null else new)
        // What we sent from the old DID after the contact moved was dropped there; the new session carries it again
        naviaRepository.oweRatchetResend(new, peer)
        // The move can no longer be given up, so the contact's linked devices follow it now, while the old DID still has its sessions.
        // At Maximum that writes a mailbox, so it takes a turn: several chats answered at once would be written in one beat
        if (devices.linkedOf(peer).isNotEmpty()) {
            if (mayWrite()) envelope?.let { tellDevices(move, peer, it) } else registry.setOwedTell(conversation.id, true)
        }
        settleMainSocket.get()()
        Logger.i(TAG, if (move.back) "A chat moved back to the main account" else "A chat moved to its mailbox")
    }

    /**
     * Forward, closes the old DID on the mediator first, and drops its keys and the row's move only once that advertise went out and was
     * acknowledged. A failure keeps both and tries again after a pause that doubles up to [CLOSE_RETRY_MAX_MS]; the main socket stays
     * demanded meanwhile. Back, the old DID is the mailbox: it only leaves the chat to the paced closer, which deletes its keys.
     */
    private suspend fun closeOld(move: Move) {
        if (move.back) {
            registry.closeMovedBack(move.link, clock() + spreadMs(RESPREAD_MIN_MS, RESPREAD_MAX_MS))
            receiveDids.discard(move.link)
            Logger.i(TAG, "The mailbox of a chat moved back was handed to the closer")
            return
        }
        val old = move.old
        val retry = closeRetries[old]
        if (retry != null && retry.nextAt - clock() in 1..CLOSE_RETRY_MAX_MS) return
        if (advertiser.advertiseClosing(old) is Result.Error) {
            val failures = (retry?.failures ?: 0) + 1
            val pause = (CLOSE_RETRY_MIN_MS shl (failures - 1).coerceAtMost(20)).coerceAtMost(CLOSE_RETRY_MAX_MS)
            closeRetries[old] = CloseRetry(failures, clock() + pause)
            // The advertise needs the main socket up
            settleMainSocket.get()()
            Logger.d(TAG, "The old DID of a moved chat is not closed yet")
            return
        }
        closeRetries.remove(old)
        naviaManager.removeDidKeysIfOpen(old)
        registry.clearRebind(move.new)
        Logger.i(TAG, "The old DID of a moved chat was closed")
    }

    private fun Conversation.ownDid(): String? = participants.firstOrNull { it.isCurrentUser }?.userId

    private fun Conversation.peerDid(): String? = participants.firstOrNull { !it.isCurrentUser }?.userId

    private class CloseRetry(val failures: Int, val nextAt: Long)

    private val closeRetries = ConcurrentHashMap<String, CloseRetry>()

    private companion object {
        const val TAG = "DidRebindSender"

        /** The refusals that are about this moment and not about the contact. */
        val NOT_NOW = setOf(NackCode.RATE_LIMITED, NackCode.UPDATE_REQUIRED, NackCode.UNAVAILABLE)
        const val CLOSE_RETRY_MIN_MS = 30_000L
        const val CLOSE_RETRY_MAX_MS = 6L * 60 * 60 * 1000
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val CLOSE_MIN_MS = 2 * DAY_MS
        const val CLOSE_MAX_MS = 5 * DAY_MS
        const val RESEND_AFTER_MS = 14 * DAY_MS

        /** The mediator keeps a queued frame for 30 days: a rebind the contact can no longer receive is safe to give up after that and a margin. */
        const val ABANDON_AFTER_MS = 35 * DAY_MS
        const val ORPHAN_GRACE_MS = DAY_MS
        const val MINUTE_MS = 60L * 1000
        const val HOUR_MS = 60 * MINUTE_MS
        const val CLOSE_GAP_MIN_MS = 10 * MINUTE_MS
        const val CLOSE_GAP_MAX_MS = 60 * MINUTE_MS
        const val RESPREAD_MIN_MS = HOUR_MS
        const val RESPREAD_MAX_MS = 12 * HOUR_MS
        const val RETRY_MIN_MS = HOUR_MS
        const val RETRY_MAX_MS = 6 * HOUR_MS
        const val PASS_PAUSE_MS = 2 * MINUTE_MS
        const val LEFTOVER_AGE_MS = 10 * MINUTE_MS
        const val HASTEN_MIN_MS = MINUTE_MS
        const val HASTEN_MAX_MS = 10 * MINUTE_MS

        const val LEAVE_GAP_MIN_MS = 2 * MINUTE_MS
        const val LEAVE_GAP_MAX_MS = 15 * MINUTE_MS
        const val REISSUE_MIN_MS = MINUTE_MS
        const val REISSUE_MAX_MS = 10 * MINUTE_MS
        const val HOLD_OLD_MS = 30 * DAY_MS
        const val GROUP_CLOSE_MIN_MS = 2 * HOUR_MS
        const val GROUP_CLOSE_MAX_MS = 12 * HOUR_MS
    }
}
