package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteAnswerOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingFrameDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingRemovalDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.GroupMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupInviteStanding
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.random.Random

/**
 * Implementation of GroupRepository for group chat operations.
 *
 * Handles:
 * - Group creation with unique group DID
 * - Sending group invites via pairwise channels
 * - Accepting incoming group invites
 * - Group member management
 * - Broadcasting member lists after accepts, through a Room-backed outbox that the reconnect
 *   sweep replays
 * - Leaving a group, and telling its members through a second Room-backed outbox the same sweep
 *   replays
 * - Removing a member as the group's creator, through a third outbox the same sweep replays, and
 *   applying a removal the creator sent (`docs/protocols/groups.md`, "Leaving and removal"), or keeping it until a roster
 *   names the creator when we do not know who that is yet
 * - Answering an invite to a group we are already in from our group DID there, through a fourth
 *   outbox the same sweep replays (E5b)
 * - Telling the add-members picker which contacts are in the group, invited, or removed by its
 *   creator, so a member whose membership ended can be invited again
 * - Deleting the Navia keys of the group DIDs whose membership ended, once nothing is owed from
 *   them
 *
 * Our group DIDs are advertised as class `chat` (`docs/protocols/push.md`, "Advertise attributes and hints").
 */
@Singleton
class GroupRepositoryImpl @Inject constructor(
    internal val groupInviteDao: GroupInviteDao,
    internal val groupMemberDao: GroupMemberDao,
    internal val groupRosterOutboxDao: GroupRosterOutboxDao,
    internal val groupLeaveOutboxDao: GroupLeaveOutboxDao,
    internal val groupRemoveOutboxDao: GroupRemoveOutboxDao,
    internal val groupInviteAnswerOutboxDao: GroupInviteAnswerOutboxDao,
    internal val groupPendingRemovalDao: GroupPendingRemovalDao,
    internal val groupPendingFrameDao: GroupPendingFrameDao,
    internal val endedGroupMembershipDao: EndedGroupMembershipDao,
    internal val conversationDao: ConversationDao,
    internal val messageDao: MessageDao,
    internal val naviaManager: NaviaManager,
    internal val naviaRepository: NaviaRepository,
    internal val webSocketRepository: WebSocketRepository,
    private val userRepository: UserRepository,
    internal val transaction: DatabaseTransactionRunner,
    internal val mediatorAuthAdvertiser: MediatorAuthAdvertiser,
    internal val mediatorOrigin: MediatorOriginConfig,
    internal val controlOutbox: dagger.Lazy<ControlOutboxRepository>,
    internal val receiveDids: ReceiveDidFactory,
    internal val pay: PayFunding = PayFunding.None,
    internal val groupMoves: dagger.Lazy<com.nyx.nyxchat.domain.rebind.GroupMoveLeave> = dagger.Lazy { com.nyx.nyxchat.domain.rebind.GroupMoveLeave.None },
    rosterGate: RosterLock = RosterLock(),
    internal val devices: PeerDevices = PeerDevices.None,
    internal val linkedDevices: LinkedDevices = LinkedDevices.Single,
    internal val catchUps: GroupCatchUpSchedule = GroupCatchUpSchedule.None,
    internal val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    internal val mailboxes: MailboxHold = MailboxHold.None,
) : GroupRepository {

    /** What the wait before an answer to a removal is drawn from. */
    internal var random: Random = Random.Default

    companion object {
        private const val TAG = "GroupRepository"
        internal const val GROUP_FLOW_TAG = "GROUP_FLOW"

        /** The most members of one group we keep a tombstone of without ever having known them. */
        private const val MAX_UNKNOWN_REMOVED = 100

        /** The outcomes of a removal that wrote something to the group. */
        internal val WRITTEN_REMOVALS = setOf(GroupRemoveOutcome.REMOVED, GroupRemoveOutcome.REMOVED_UNKNOWN, GroupRemoveOutcome.REMOVED_US)
    }

    /**
     * Serialises every write to the roster outbox and every delivery from it, the same for the
     * leave and the remove outboxes, and the deletion of an ended membership's keys against both.
     * Deliveries from the invite answer outbox take it too, so the sweep and the delivery right
     * after an invite never send the same answer at once; its writes need no lock, because a row
     * is written once per invite and never queued again.
     *
     * Two paths work the same queue: the inbound handler (an accept queues the roster, then
     * delivers it) and the reconnect sweep (replays whatever is still queued). A delivery reads
     * the queue, sends, and removes each row it sent. Without the lock an accept could re-queue a
     * recipient between that read and that remove, and the sweep would then delete the newer
     * obligation after sending the older roster. Our own leave clears the group's roster queue,
     * and a leave delivered by the reconnect sweep and by the leave itself at once would go out
     * twice. The keys of a group DID are deleted only once no leave or removal is queued from it,
     * and a late accept can queue a leave from it, so the check, the deletion and the queueing take
     * turns. The lock covers local work only (Room reads and writes, packing, deleting keys,
     * handing frames to OkHttp), never a network round trip.
     */
    private val rosterLock = rosterGate.mutex

    /** The groups [leaveGroup] is leaving now: their queued leave is no cut-off one. */
    private val leavesUnderWay = ConcurrentHashMap.newKeySet<String>()

    internal val inviteResends = GroupInviteResendLimiter()

    /** Runs [block] holding [rosterLock], for the outbox deliveries. */
    internal suspend fun <T> withRosterLock(block: suspend () -> T): T = rosterLock.withLock { block() }

    // Group Creation & Management

    override suspend fun createGroup(groupName: String): Result<Conversation> = openGroup(groupName)

    override suspend fun getOurGroupDid(groupId: String): String? = groupMemberDao.getOurGroupDid(groupId)

    override fun getGroupMembers(groupId: String): Flow<List<GroupMember>> = groupMemberDao.getMembersForGroup(groupId).endOnLock().map { entities ->
        val first = firstDids(groupMemberDao.getAllRowsForGroup(groupId))
        GroupMapper.toMemberDomainModels(entities).map { it.copy(firstDid = first[it.groupDid] ?: it.groupDid) }
    }.endOnLock().combine(conversationDao.observeMemberContacts()) { members, contacts ->
        members.map { member ->
            contacts[member.groupDid]?.let { member.copy(picture = it.picture, chatId = it.chatId, nickname = it.nickname) } ?: member
        }
    }

    override fun getGroupSenders(groupId: String): Flow<List<GroupMember>> = groupMemberDao.getMembersIncludingLeft(groupId).endOnLock().map { entities ->
        GroupMapper.toMemberDomainModels(entities)
    }

    override fun getLeftMemberNames(): Flow<Map<String, Map<String, String>>> = groupMemberDao.getLeftMembers().endOnLock().map { entities ->
        entities.groupBy { it.groupId }.mapValues { (_, rows) -> rows.associate { it.groupDid to it.displayName } }
    }

    override suspend fun getMemberNicknames(): Map<String, String> = conversationDao.observeMemberContacts().first().nicknames()

    override fun observeGroupAdmin(groupId: String): Flow<GroupAdmin> = groupMemberDao.getMembersIncludingLeft(groupId).endOnLock()
        .map { rows -> groupAdminOf(groupId, rows) }
        .endOnLock()
        .distinctUntilChanged()

    override fun getGroupsWeWereRemovedFrom(): Flow<Set<String>> = endedGroupMembershipDao.getGroupsWeWereRemovedFrom().endOnLock().map { it.toSet() }

    override suspend fun getOtherMemberDids(groupId: String): List<String> = groupMemberDao.getOtherMemberDids(groupId)

    override suspend fun hasPendingInvites(groupId: String, writtenAt: Long): Boolean = groupInviteDao.hasPendingInviteBy(groupId, writtenAt)

    override suspend fun getMembersJoinedAfter(groupId: String, writtenAt: Long): List<String> = groupMemberDao.getOtherMemberDidsJoinedAfter(groupId, writtenAt)

    /**
     * Fails closed. A DID that one of our own self rows carries is never somebody else's, and a DID
     * that rows in two groups carry cannot say which group a frame belongs to, so both resolve to
     * nothing and the frame is dropped. The writes keep a group DID in one group; this covers
     * devices that stored a duplicate before they did.
     */
    override suspend fun findGroupIdByMemberDid(groupDid: String): String? {
        val rows = groupMemberDao.findAllRowsByGroupDid(groupDid)
        if (rows.any { it.isSelf }) return null
        return rows.map { it.groupId }.distinct().singleOrNull()
    }

    // Outgoing Invites (we send)

    override suspend fun sendGroupInvite(
        groupId: String,
        contactPairwiseDid: String,
        contactName: String,
    ): Result<GroupInvite> = inviteMember(groupId, contactPairwiseDid, contactName).also { result ->
        if (result.exceptionOrNull()?.endsQueuedInvite() == true) groupInviteDao.expireQueued(groupId, contactPairwiseDid)
    }

    override suspend fun queueGroupInvites(groupId: String, invites: List<Pair<String, String>>) = storeQueuedInvites(groupId, invites)

    override suspend fun sendQueuedInvites(link: String?) = sendQueued(link)

    override suspend fun sendOwedLeave(groupId: String) {
        deliverRemove(groupId) { true }
        deliverLeave(groupId)
    }

    /**
     * One read of the group's rows, tombstones included, and of the invites that tie its group DIDs
     * to contacts, in one transaction so they agree. A tie to a group DID the group has no row for
     * says nothing: after our own leave the rows of the members current then are gone until a
     * roster brings them back, and an invite to us can name a member no roster has named yet.
     */
    override suspend fun getInviteStanding(groupId: String): GroupInviteStanding = transaction {
        val ties = readInviteTies(groupId)
        GroupInviteStanding(
            memberPairwiseDids = ties.members,
            invitedPairwiseDids = ties.invited - ties.members,
            removedPairwiseDids = if (ties.weCreatedIt) emptySet() else ties.removed - ties.members - ties.invited,
        )
    }

    override suspend fun validateInviteAccept(nonce: String, groupId: String): GroupInvite? {
        val entity = groupInviteDao.findAnswerableInvite(nonce, groupId)
        return entity?.let { GroupMapper.toDomainModel(it) }
    }

    override suspend fun markInviteAccepted(
        nonce: String,
        accepterGroupDid: String,
        accepterName: String,
        accepterPairwiseDid: String?,
        receivedAt: Long,
    ): Result<GroupInviteAcceptOutcome> = settleInviteAccepted(nonce, accepterGroupDid, accepterName, accepterPairwiseDid, receivedAt)

    override suspend fun storeIncomingInvite(invite: IncomingGroupInvite): Result<Unit> = keepIncomingInvite(invite)

    override suspend fun getIncomingInvite(inviteId: String): IncomingGroupInvite? = groupInviteDao.getIncomingInviteById(inviteId)?.let(GroupMapper::toIncomingDomainModel)

    override suspend fun findIncomingInviteId(groupId: String, inviterGroupDid: String): String? = groupInviteDao.findIncomingInviteFrom(groupId, inviterGroupDid)?.id

    override suspend fun getGroupsWithPendingInviteAnswer(): List<String> = groupInviteAnswerOutboxDao.getGroupsWithQueuedAnswer()

    override suspend fun resendPendingInviteAnswer(groupId: String, from: String?): Result<GroupFanOutResult> = deliverInviteAnswers(groupId) { mailboxes.takes(it, from) }

    override fun getPendingIncomingInvites(): Flow<List<IncomingGroupInvite>> = combine(groupInviteDao.getPendingIncomingInvites().endOnLock(), conversationDao.observeKnownContacts()) { entities, contacts ->
        GroupMapper.toIncomingDomainModels(entities).map { it.copy(inviterNickname = contacts[it.inviterPairwiseDid]?.nickname) }
    }

    override suspend fun acceptIncomingInvite(
        inviteId: String,
        ourDisplayName: String,
    ): Result<String> = joinFromInvite(inviteId, ourDisplayName)

    override suspend fun rejectIncomingInvite(inviteId: String): Result<Unit> = try {
        // An invite the user already ignored once and its inviter sent again ends here for good
        val revived = groupInviteDao.getIncomingInviteById(inviteId)?.status == GroupInviteStatus.REVIVED.name
        groupInviteDao.updateIncomingInviteStatus(inviteId, if (revived) GroupInviteStatus.IGNORED.name else GroupInviteStatus.REJECTED.name)
        Logger.i(GROUP_FLOW_TAG, "Group invite rejected")
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to reject group invite: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    // Member Updates

    override suspend fun updateGroupMembers(
        groupId: String,
        senderGroupDid: String,
        members: List<GroupMember>,
        receivedAt: Long,
        own: Boolean,
    ): Result<Unit> = try {
        Logger.i(GROUP_FLOW_TAG, "Updating group members: ${members.size} member(s)")

        // The checks share the transaction with the writes they guard, as an accept's do: our
        // leave, a removal of us or the sender's leave can commit while this roster waits for the
        // lock, and a roster checked before it would write members back into a group we are no
        // longer in, or take them from a sender who left. rosterLock keeps a delivery that is
        // mid-flight from removing a row this queues.
        val outcome = rosterLock.withLock {
            applyMemberRoster(
                groupId = groupId,
                senderGroupDid = senderGroupDid,
                members = members,
                lineAt = receivedAt,
                own = own,
            )
        }

        when (outcome) {
            RosterOutcome.NotOurGroup -> {
                Logger.w(GROUP_FLOW_TAG, "Ignoring member update for a group we are not a member of")
                Result.failure(GroupFailure.NotGroupMember())
            }
            RosterOutcome.UnknownSender -> {
                Logger.w(GROUP_FLOW_TAG, "Ignoring member update: the sender is not a known member of this group")
                Result.failure(GroupFailure.SenderNotGroupMember())
            }
            is RosterOutcome.Applied -> {
                val applied = outcome.applied
                Logger.i(GROUP_FLOW_TAG, "Group members updated successfully")
                // A new member needs an Olm session with us: the one with the smaller group DID asks for it
                naviaRepository.ratchetPeersAdded(applied.ourGroupDid, applied.added)
                if (applied.added.isNotEmpty()) controlOutbox.get().sendGroupInfoNow(groupId, applied.added)
                // What the roster left owed goes out now; whatever does not waits for the
                // reconnect sweep
                if (applied.rosterOwed) deliverRoster(groupId, { mailboxes.goesNow(it) }) { Result.success(GroupFanOutResult(sent = 0, queued = 0)) }
                if (applied.removalsOwed) deliverRemove(groupId) { mailboxes.goesNow(it) }
                // A kept removal of us closed the group: the DID's closing advertise, then the
                // leave owed to the members who joined through us, as after any removal of us
                applied.closedGroupDid?.let(mediatorAuthAdvertiser::advertiseLater)
                if (applied.leaveOwed) deliverLeave(groupId) { mailboxes.goesNow(it) }
                Result.success(Unit)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to update group members: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    // Leaving

    override suspend fun recordMemberLeft(groupId: String, memberGroupDid: String, receivedAt: Long, successorDid: String?, fromLinkedDevice: Boolean): Result<GroupLeaveOutcome> = try {
        val leftAt = System.currentTimeMillis()
        // The checks share the transaction with the writes they guard, as an accept's do.
        // rosterLock keeps a delivery that is mid-flight from sending a roster built before the
        // tombstone, or to the member whose queued rows this removes.
        var closed: RemovalApplied? = null
        val outcome = rosterLock.withLock {
            transaction {
                applyMemberLeave(groupId, memberGroupDid, leftAt, receivedAt, keepAdminSession = fromLinkedDevice).also {
                    if (it == GroupLeaveOutcome.LEFT || it == GroupLeaveOutcome.ALREADY_LEFT) {
                        // Their own phone says who takes over, or that nobody does, and its first word stays: one without it, from a linked
                        // device of theirs, says nothing. Taken for as long as their session is kept
                        if (!fromLinkedDevice) {
                            groupMemberDao.nameSuccessor(groupId, memberGroupDid, successorDid ?: memberGroupDid, leftSince = leftAt - AppConstants.Group.KEPT_SESSION_MAX_AGE_MS)
                        }
                        closed = resolveAdmin(groupId, leftAt, receivedAt)
                    }
                    // Their own phone has been heard: nothing of theirs is left to open
                    if (it == GroupLeaveOutcome.ALREADY_LEFT && !fromLinkedDevice) dropSessionOfOneWhoLeft(groupId, memberGroupDid)
                }
            }
        }
        tellAfter(groupId, closed)
        Result.success(outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.e(GROUP_FLOW_TAG, "Recording a group-leave failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    override suspend fun settleAdmins() {
        groupMemberDao.getGroupsNamingAnAdmin().forEach { settleAdmin(it) }
    }

    override suspend fun settleAdmin(groupId: String): Result<Unit> = try {
        val at = System.currentTimeMillis()
        tellAfter(groupId, rosterLock.withLock { transaction { resolveAdmin(groupId, at) } })
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Looking for the admin of a group failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    /** A removal the new admin had sent ahead of the leave closed the group, as one applied on arrival does. */
    private suspend fun tellAfter(groupId: String, closed: RemovalApplied?) {
        closed?.closedGroupDid?.let(mediatorAuthAdvertiser::advertiseLater)
        if (closed?.leaveOwed == true) deliverLeave(groupId) { mailboxes.goesNow(it) }
    }

    override suspend fun recordInviteRefused(groupId: String, inviterGroupDid: String): Result<Boolean> = try {
        val refusedAt = System.currentTimeMillis()
        val closed = rosterLock.withLock {
            transaction {
                ourDidWhereNeverTakenIn(groupId, inviterGroupDid)?.also {
                    closeGroupWeWereRemovedFrom(groupId, it, refusedAt, GroupMemberLeftReason.NOT_TAKEN_IN)
                }
            }
        }
        // As after a removal of us: nothing receives on that DID any more
        closed?.let(mediatorAuthAdvertiser::advertiseLater)
        Result.success(closed != null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only, as above
        Logger.e(GROUP_FLOW_TAG, "Recording a group-refused failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    override suspend fun recordMemberRemoved(
        groupId: String,
        senderGroupDid: String,
        removedGroupDid: String,
        receivedAt: Long,
        left: Boolean,
        deliveredAt: Long?,
    ): Result<GroupRemoveOutcome> = try {
        val removedAt = System.currentTimeMillis()
        // Taken as it arrived, not out of the mediator's queue: either clock may be a little ahead of the other
        val live = deliveredAt != null && abs(removedAt - deliveredAt) <= AppConstants.Group.LIVE_REMOVAL_WINDOW_MS
        // Only a device that was away can have missed a leave: anywhere else the creator would be passing off a removal as one
        val missedLeave = left && catchUps.isJustBack()
        // The checks share the transaction with the writes they guard, as a leave's do
        val applied = rosterLock.withLock {
            transaction { applyMemberRemoval(groupId, senderGroupDid, removedGroupDid, removedAt, receivedAt, missedLeave, live) }
        }
        // Nothing receives on the DID we were removed from any more: its one closing advertise,
        // as after our own leave, then the leave owed to the members who joined through us
        applied.closedGroupDid?.let(mediatorAuthAdvertiser::advertiseLater)
        if (applied.leaveOwed) {
            if (applied.dueAt > 0) catchUps.wakeAt(applied.dueAt)
            deliverLeave(groupId) { mailboxes.goesNow(it) }
        }
        Result.success(applied.outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.e(GROUP_FLOW_TAG, "Recording a group-remove failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    override suspend fun removeMember(groupId: String, memberGroupDid: String, heard: HeardAction?): Result<GroupFanOutResult> = try {
        // NonCancellable for the reason leaveGroup gives: once the removal commits, its first
        // delivery has to follow, and the caller is a screen's scope.
        withContext(NonCancellable) { removeAndTell(groupId, memberGroupDid, heard) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.e(GROUP_FLOW_TAG, "Removing a group member failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    /** The body of [removeMember]: the removal's transaction, then its first delivery. */
    private suspend fun removeAndTell(groupId: String, memberGroupDid: String, heard: HeardAction?): Result<GroupFanOutResult> {
        val removedAt = System.currentTimeMillis()
        val recipients = rosterLock.withLock {
            transaction { applyRemovalAsCreator(groupId, memberGroupDid, removedAt, heard != null)?.also { sync.get().memberRemoved(groupId, memberGroupDid, heard) } }
        }

        if (recipients == null) {
            Logger.w(GROUP_FLOW_TAG, "Refusing to remove a member: not a current member of an active group we created")
            return Result.failure(GroupFailure.MemberNotRemovable())
        }

        Logger.i(GROUP_FLOW_TAG, "Removed a group member; telling $recipients member(s)")
        // The removal has committed whatever this delivery does: a failure leaves the rows queued
        // for the reconnect sweep
        // One another device of ours made is an event here: it goes on the group's link while that is up
        val delivered = deliverRemove(groupId) { heard == null || mailboxes.goesNow(it) }.getOrElse { GroupFanOutResult(sent = 0, queued = recipients) }
        if (heard == null) sync.get().flushChat(groupId)
        return Result.success(delivered)
    }

    /**
     * The body of [removeMember]'s transaction. The caller holds [rosterLock].
     *
     * - Only an ACTIVE group whose creator our own row says we are, and only a current member other
     *   than us. Another device of ours can name the member by the DID they moved from.
     * - The members owed the removal are read before the member's row changes: every current
     *   member other than us, the removed member included, who would otherwise keep sending to the
     *   group and never learn why nothing comes back. A member a roster adds later is queued for
     *   it then ([queueOurRemovalsFor]).
     * - The member's row becomes a tombstone with reason `REMOVED`, as a receiver writes it.
     * - A member only our other device knew ([heard]) gets a tombstone too, so that no later roster adds them.
     *   Nobody is told: that device told the group.
     *
     * @return how many members are owed the removal, or null when nothing was written
     */
    private suspend fun applyRemovalAsCreator(groupId: String, did: String, removedAt: Long, heard: Boolean): Int? {
        val conversation = conversationDao.getConversationById(groupId) ?: return null
        if (conversation.type != ConversationType.GROUP.name || conversation.status != ConversationStatus.ACTIVE.name) return null
        val ourRow = groupMemberDao.getSelfMember(groupId) ?: return null
        if (ourRow.adminDid == null || ourRow.adminDid != ourRow.groupDid) return null
        val memberGroupDid = groupMemberDao.currentDidOf(groupId, did)
        val member = groupMemberDao.getMember(groupId, memberGroupDid)
        if (member == null) {
            val buried = heard && canBuryUnknown(groupId) && buryUnknown(groupId, memberGroupDid, removedAt, GroupMemberLeftReason.REMOVED)
            return if (buried) 0 else null
        }
        if (member.isSelf || member.leftAt != null) return null

        val recipients = groupMemberDao.getOtherMemberDids(groupId)
        groupRemoveOutboxDao.enqueue(
            recipients.map { recipientDid ->
                GroupRemoveOutboxEntity(
                    groupId = groupId,
                    removedDid = memberGroupDid,
                    recipientDid = recipientDid,
                    ourGroupDid = ourRow.groupDid,
                    queuedAt = removedAt,
                )
            },
        )
        tombstoneMember(groupId, memberGroupDid, removedAt, GroupMemberLeftReason.REMOVED, keepSession = true)
        writeMemberLine(groupId, SystemLine.MemberEvent.REMOVED, memberGroupDid, byDid = ourRow.groupDid, at = removedAt)
        return recipients.size
    }

    /** Whether [groupId] can take another tombstone of a member we never knew: a linked device in the wrong hands could name any number of them. */
    private suspend fun canBuryUnknown(groupId: String): Boolean = groupMemberDao.getAllRowsForGroup(groupId)
        .count { it.leftReason == GroupMemberLeftReason.REMOVED.name && it.displayName.isBlank() } < MAX_UNKNOWN_REMOVED

    /**
     * Queues every removal we made in [groupId] for [newMemberDids], members a roster just added,
     * when [ourRow] says we created the group. Runs inside [applyMemberRoster]'s transaction; the
     * caller holds [rosterLock].
     *
     * A removal goes to the members current when it was made. A member who joined through
     * somebody else afterwards got that member's roster, which still lists whoever its sender has
     * not seen removed yet, and nobody else would ever tell them. Every tombstone with reason
     * `REMOVED` in a group we created is a removal of ours: a removal is taken only from the
     * creator, and never from one of our own DIDs. An admin who was handed the group queues them only for members who take
     * them ([takeOurRemovals]).
     *
     * @return how many rows were queued
     */
    internal suspend fun queueOurRemovalsFor(groupId: String, ourRow: GroupMemberEntity, newMemberDids: List<String>, queuedAt: Long): Int {
        if (newMemberDids.isEmpty() || ourRow.adminDid != ourRow.groupDid) return 0
        val removedDids = groupMemberDao.getRemovedMemberDids(groupId)
        if (removedDids.isEmpty()) return 0

        val recipients = groupMemberDao.takeOurRemovals(groupId, ourRow.groupDid, newMemberDids)
        val rows = removedDids.flatMap { removedDid ->
            recipients.map { recipientDid ->
                GroupRemoveOutboxEntity(
                    groupId = groupId,
                    removedDid = removedDid,
                    recipientDid = recipientDid,
                    ourGroupDid = ourRow.groupDid,
                    queuedAt = queuedAt,
                )
            }
        }
        groupRemoveOutboxDao.enqueue(rows)
        Logger.i(GROUP_FLOW_TAG, "Queued ${removedDids.size} earlier removal(s) for ${recipients.size} member(s) a roster added")
        return rows.size
    }

    override suspend fun getGroupsWithPendingRemove(): List<String> = groupRemoveOutboxDao.getGroupsWithQueuedRemove()

    override suspend fun resendPendingRemove(groupId: String, from: String?): Result<GroupFanOutResult> = deliverRemove(groupId) { mailboxes.takes(it, from) }

    // Keys of Ended Memberships

    override suspend fun deleteKeysOfEndedMemberships(endedBefore: Long): Result<Int> = purgeEndedKeys(endedBefore)

    override suspend fun leaveGroup(groupId: String, eraseMine: Boolean, heard: HeardAction?, successor: String?): Result<GroupFanOutResult> = try {
        // NonCancellable: the user confirmed the leave, and once it commits, its closing advertise
        // and first delivery have to follow. The caller is the chat screen's scope, and the
        // delivery can wait on rosterLock behind a reconnect sweep; a screen closed in that wait
        // would otherwise cancel both, and nothing sends that advertise later: the re-advertise
        // pass lists the DIDs of our member rows, and this one is gone. Everything in here is
        // local work (Room, packing, handing frames to OkHttp), but for the few seconds a leave at
        // Maximum waits for the other devices of the account to be told first.
        withContext(NonCancellable) {
            leavesUnderWay += groupId
            try {
                leaveAndTell(groupId, eraseMine, heard, successor)
            } finally {
                leavesUnderWay -= groupId
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.e(GROUP_FLOW_TAG, "Leaving a group failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    override suspend fun finishLeaves(from: String?) {
        try {
            for (leave in sync.get().queuedLeaves()) {
                val self = groupMemberDao.getSelfMember(leave.groupId) ?: continue
                // A leave dials the group's mailbox, so one of a held mailbox is finished when its link is up
                if (!mailboxes.takes(self.groupDid, from)) continue
                val joinedAt = self.addedAt
                if (joinedAt > leave.at || leave.groupId in leavesUnderWay) continue
                // One who can take over no more is not named: the leave would be refused for them every time
                val successor = leave.successor?.takeIf { canHandTo(leave.groupId, it, heard = null) }
                leaveGroup(leave.groupId, leave.erase, successor = successor)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(GROUP_FLOW_TAG, "A leave that was cut off could not be finished: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun getGroupsWithPendingLeave(): List<String> = groupLeaveOutboxDao.getGroupsWithQueuedLeave()

    override suspend fun getPendingLeaveDids(groupId: String): List<String> = groupLeaveOutboxDao.getQueued(groupId).map { it.ourGroupDid }.distinct()

    override suspend fun resendPendingLeave(groupId: String, from: String?): Result<GroupFanOutResult> = deliverLeave(groupId) { mailboxes.takes(it, from) }

    // Roster Outbox

    // What an accept calls for: it arrived on the group's own link, and nothing is dialled for it
    override suspend fun broadcastMemberList(groupId: String): Result<GroupFanOutResult> = deliverRoster(groupId, { mailboxes.goesNow(it) }) {
        Result.failure(GroupFailure.NotGroupMember())
    }

    override suspend fun getGroupsWithPendingRoster(): List<String> = groupRosterOutboxDao.getGroupsWithQueuedRoster()

    override suspend fun resendPendingRoster(groupId: String, from: String?): Result<GroupFanOutResult> = deliverRoster(groupId, { mailboxes.takes(it, from) }) {
        Result.success(GroupFanOutResult(sent = 0, queued = 0))
    }

    // Private Helpers

    /**
     * Whether [did] is already spoken for on this device outside [groupId].
     *
     * Inbound group traffic is routed by its `from` DID alone, so a group DID has to name exactly
     * one group and nothing else. It is spoken for when:
     * - another group has a row for it, our own self rows included;
     * - a conversation other than this group's holds it ([ConversationMapper.claimsDid]): a
     *   contact's pairwise DID or the one they moved away from, one of our own, a whistle thread
     *   DID, or a member of another group;
     * - it is the mediator's DID.
     *
     * Modelled on `WhistleRepositoryImpl.isDidAlreadyInUse`, for the paths that check one DID (an
     * invite, an accept). The conversation lookup is a plain substring match over the participants
     * JSON, so `%` and `_` in a peer's DID match only themselves. That JSON also carries
     * peer-chosen display names, so every candidate is confirmed with
     * [ConversationMapper.claimsDid]. A roster checks its entries against [didsClaimedOutside]
     * instead, which reads the same three sources; the two have to stay in step.
     */
    internal suspend fun isDidClaimedElsewhere(did: String, groupId: String): Boolean {
        if (groupMemberDao.isGroupDidUsedOutside(did, groupId)) return true

        val inAnotherConversation = conversationDao.findAnyConversationCandidates(did)
            .filter { it.id != groupId }
            .any { ConversationMapper.claimsDid(it, did) }

        return inAnotherConversation || did == BuildConfig.FIXED_MEDIATOR_DID
    }

    /**
     * Every DID that is spoken for on this device outside [groupId], by the rules of
     * [isDidClaimedElsewhere]: the group DIDs of every other group (our own self rows included),
     * what every other conversation holds, and the mediator's DID.
     *
     * Two reads and one parse of each other conversation's participants, however many DIDs are
     * then checked against the result. Call it inside the transaction that writes the members it
     * clears, so nothing can claim a DID between the read and the write.
     */
    internal suspend fun didsClaimedOutside(groupId: String): Set<String> {
        val claimed = HashSet<String>()
        claimed += groupMemberDao.getGroupDidsOutside(groupId)
        for (participantsJson in conversationDao.getParticipantsOfOtherConversations(groupId)) {
            claimed += ConversationMapper.claimedIds(participantsJson)
        }
        claimed += BuildConfig.FIXED_MEDIATOR_DID
        return claimed
    }

    internal suspend fun findOurPairwiseDid(contactPairwiseDid: String): String? = findDirectConversation(contactPairwiseDid)?.participants?.firstOrNull { it.isCurrentUser }?.userId

    /**
     * The DIRECT conversation we share with a pairwise peer, matched on DID rather than substring.
     *
     * The SQL can only pattern match the serialized participant JSON, which also carries
     * peer-supplied display names — so every candidate is re-checked against `userId` exactly.
     */
    internal suspend fun findDirectConversation(peerPairwiseDid: String): Conversation? {
        val candidates = conversationDao.findDirectConversationCandidates(peerPairwiseDid)
        val entity = ConversationMapper.firstWithParticipant(candidates, peerPairwiseDid) ?: return null
        return ConversationMapper.toDomainModel(entity)
    }

    /**
     * The name we know the other side of a DIRECT conversation by.
     */
    internal fun Conversation.peerName(peerPairwiseDid: String): String? = participants
        .firstOrNull { !it.isCurrentUser && it.userId == peerPairwiseDid }
        ?.displayName
        ?: participants.firstOrNull { !it.isCurrentUser }?.displayName
        ?: name

    /**
     * Registers a group DID with the mediator and waits for the ACK that names this AUTH.
     *
     * Group messages are addressed to DIDs the mediator has to know about first, so returning
     * before the ACK would let the caller broadcast into a routing table that has not been
     * updated yet.
     *
     * [MediatorAuthAdvertiser] owns the AUTH shape, the ACK correlation and the timeout (its
     * 30 s default, shared with every other advertise); this method adapts its domain result to
     * the `kotlin.Result` the group flow speaks. The DID is new and its member row is not stored
     * yet, so it opens as class `chat`, the class of a group DID (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    internal suspend fun sendAuthForDid(did: String): Result<Unit> = when (val advertised = mediatorAuthAdvertiser.advertise(did, AdvertiseRequest.Opening(DidClass.CHAT))) {
        is com.nyx.nyxchat.domain.model.Result.Success -> Result.success(Unit)
        is com.nyx.nyxchat.domain.model.Result.Error -> Result.failure(advertised.exception)
        is com.nyx.nyxchat.domain.model.Result.Loading -> Result.failure(GroupFailure.UnexpectedResult())
    }

    /**
     * Rewrites the group conversation's participant list from the member table's current members;
     * a member who left is no longer a participant.
     *
     * The participant list is what the chat screen reads to turn a message's sender DID into a
     * name, so every membership change has to land here as well as in `group_members`. Roles
     * already recorded on the conversation are preserved — the group creator stays ADMIN.
     */
    internal suspend fun updateConversationParticipants(groupId: String) {
        val members = groupMemberDao.getMembersForGroupSnapshot(groupId)
        val conversation = conversationDao.getConversationById(groupId) ?: return

        val existingConversation = ConversationMapper.toDomainModel(conversation)
        val existingRoles = existingConversation.participants.associate { it.userId to it.role }

        val participants = members.map { member ->
            Participant(
                userId = member.groupDid,
                displayName = member.displayName,
                avatarUrl = null,
                role = existingRoles[member.groupDid] ?: ParticipantRole.MEMBER,
                joinedAt = member.addedAt,
                isCurrentUser = member.isSelf,
            )
        }

        // The timestamp is the chat's place in the list: a roster change must not move it
        val updatedConversation = existingConversation.copy(participants = participants)

        conversationDao.updateConversation(ConversationMapper.toEntity(updatedConversation))
    }

    /**
     * Our display name as the rest of the group sees it, read from the stored user profile.
     *
     * Returns an empty string when no profile name is available: peers then fall back to
     * rendering the DID tail, which beats broadcasting a placeholder like "User" that every
     * member would share.
     */
    internal suspend fun ourDisplayName(): String = try {
        userRepository.getCurrentUser()?.displayName.orEmpty().trim()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(GROUP_FLOW_TAG, "Could not read the profile display name")
        ""
    }
}
