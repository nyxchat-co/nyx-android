package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.GroupMapper
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// How GroupRepositoryImpl invites a member and settles the accept that comes back.

internal suspend fun GroupRepositoryImpl.inviteMember(
    groupId: String,
    contactPairwiseDid: String,
    contactName: String,
): Result<GroupInvite> {
    // An invite that failed before the mediator could have taken it ends EXPIRED, so the contact can
    // be invited again; one that may have reached the mediator stays PENDING for its accept
    var storedNonce: String? = null
    // The nonce of a queued invite taken for this send; one that did not leave is queued again
    var claimedNonce: String? = null
    var mayBeOut = false
    var resendWindowOpened = false
    return try {
        Logger.i(GROUP_FLOW_TAG, "Sending group invite")

        val ourGroupDid = getOurGroupDid(groupId)
            ?: return Result.failure(GroupFailure.NotGroupMember())

        val ourPairwiseDid = findOurPairwiseDid(contactPairwiseDid)
            ?: return Result.failure(GroupFailure.NoDirectChat())

        // The invitee has no way to learn the group name or our name in the group other than
        // from this body — they have no conversation with the group yet.
        val groupConversation = conversationDao.getConversationById(groupId)
        val groupName = groupConversation?.displayName.orEmpty()
        // The group's disappearing-messages setting, once it has had one, so the invitee starts under it
        val groupTimer = MessageControlOps.timerOf(groupConversation)
        val selfMember = groupMemberDao.getSelfMember(groupId)
        val inviterName = selfMember?.displayName ?: ourDisplayName()
        // Who created the group, when we know: the only DID the invitee will accept a removal from
        val adminDid = selfMember?.adminDid

        // One stored for this round and not sent yet: this is its first send, under its row and nonce
        val queued = groupInviteDao.getQueuedInvite(groupId, contactPairwiseDid)
        // A contact whose invite still waits gets that same invite again: same nonce, same row, so
        // the one accept settles it and the invitee's device finds the invite it may already hold
        val pending = if (queued != null) null else groupInviteDao.getPendingInvitesForGroup(groupId).firstOrNull { it.inviteePairwiseDid == contactPairwiseDid }
        if (pending != null) {
            // Joined through somebody else and tied to us since: nothing to send, no bundle to mint
            if (contactPairwiseDid in getInviteStanding(groupId).memberPairwiseDids) {
                return Result.failure(GroupFailure.AlreadyMember())
            }
            if (!inviteResends.tryAcquire(groupId, contactPairwiseDid, elapsedRealtimeMs())) {
                return Result.failure(GroupFailure.ResendTooSoon())
            }
            resendWindowOpened = true
        }

        if (isFull(groupId)) {
            Logger.w(GROUP_FLOW_TAG, "Refusing a group invite: the group is full")
            return Result.failure(GroupFailure.GroupFull())
        }

        // Generate nonce for this invite
        val known = pending ?: queued
        val nonce = known?.nonce ?: generateSecureNonce()

        val invite = known?.let { GroupMapper.toDomainModel(it).copy(status = GroupInviteStatus.PENDING) } ?: GroupInvite(
            id = UUID.randomUUID().toString(),
            groupId = groupId,
            inviteeContactId = contactPairwiseDid,
            inviterGroupDid = ourGroupDid,
            nonce = nonce,
            contactName = contactName,
            createdAt = System.currentTimeMillis(),
            status = GroupInviteStatus.PENDING,
        )

        // Store invite in database. Only the creator may invite back a contact the creator
        // removed: anybody else's invite would undo the removal (`docs/protocols/groups.md`, "Ponovni
        // poziv"). This device can tell only for a contact it ties to a group DID the removal
        // ended; the invitee's device refuses the rest, and recordInviteAccept checks again.
        // The check shares the transaction with the write, so a removal applied in between
        // cannot slip past it.
        // Before the write: a cancellation after its commit still expires it. A resend writes
        // nothing, and a failed one leaves its invite PENDING.
        if (known == null) storedNonce = nonce
        val stored = transaction {
            if (contactPairwiseDid in getInviteStanding(groupId).removedPairwiseDids) {
                false
            } else {
                if (known == null) groupInviteDao.insertGroupInvite(GroupMapper.toEntity(invite))
                true
            }
        }
        if (!stored) {
            Logger.w(GROUP_FLOW_TAG, "Refusing a group invite: the group's creator removed this contact")
            return Result.failure(GroupFailure.RejoinRefused())
        }

        // The keys the invitee starts the Olm session to our group DID from
        val bundle = when (val minted = naviaRepository.mintRatchetBundle(ourGroupDid)) {
            is com.nyx.nyxchat.domain.model.Result.Success -> minted.data
            else -> return Result.failure(GroupFailure.InvitePackFailed("RatchetBundle"))
        }

        val inviteMessage = JSONObject().apply {
            put("id", UUID.randomUUID().toString())
            put("type", DidCommTypes.GROUP_INVITE)
            put("from", ourPairwiseDid)
            put("to", JSONArray().put(contactPairwiseDid))
            put(
                "body",
                JSONObject().apply {
                    put("group_id", groupId)
                    put("did", ourGroupDid)
                    put("nonce", nonce)
                    put("group_name", groupName)
                    put("inviter_name", inviterName)
                    // Whom the invite is for: a member's device answers an invite to a group
                    // it is already in only when this is its own DID in our chat, and an
                    // accept links that contact only when it names this DID back
                    put("invitee", contactPairwiseDid)
                    put("rk", bundle.encoded())
                    adminDid?.let { put("admin_did", it) }
                    groupTimer?.let { put(ChatTimerCodec.FIELD_TIMER, ChatTimerCodec.toJson(it)) }
                },
            )
        }

        Logger.d(GROUP_FLOW_TAG, "Group invite message built")

        // Pack and send
        val pack: suspend () -> com.nyx.nyxchat.domain.model.Result<RoutedFrame> = {
            naviaRepository.packRouted(
                message = inviteMessage.toString(),
                senderDID = ourPairwiseDid,
                recipientDID = contactPairwiseDid,
            )
        }
        when (val packResult = pack()) {
            is com.nyx.nyxchat.domain.model.Result.Success -> {
                if (!webSocketRepository.canSendFrom(ourPairwiseDid)) {
                    return Result.failure(GroupFailure.SocketNotConnected())
                }
                if (queued != null) {
                    // Just before the send, so the accept finds it waiting. Cancelled or taken meanwhile: not sent twice
                    claimedNonce = nonce
                    if (groupInviteDao.claimQueued(nonce) == 0) {
                        claimedNonce = null
                        return Result.failure(GroupFailure.ResendTooSoon())
                    }
                }
                // The invitee answers to our group DID, and may have no token of their own to mark it with
                pay.fund(emptyList(), MarkKind.IN, ourGroupDid, group = true)
                mayBeOut = true
                try {
                    webSocketRepository.sendPaid(packResult.data, ourPairwiseDid, contactPairwiseDid, pay)
                } catch (e: SendUnconfirmedException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mayBeOut = false
                    throw e
                }
                copyToDevices(inviteMessage.toString(), ourPairwiseDid, contactPairwiseDid)
                Logger.i(GROUP_FLOW_TAG, "Group invite sent successfully")
                Result.success(invite)
            }
            is com.nyx.nyxchat.domain.model.Result.Error -> {
                Logger.e(GROUP_FLOW_TAG, "Failed to pack group invite: ${packResult.exception.javaClass.simpleName}")
                // By type only, and without the Navia error as its cause: Navia's text can
                // quote DIDs, and the caller logs this failure
                Result.failure(GroupFailure.InvitePackFailed(packResult.exception.javaClass.simpleName))
            }
            else -> Result.failure(GroupFailure.UnexpectedResult())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to send group invite: ${e.javaClass.simpleName}")
        Result.failure(e)
    } finally {
        if (resendWindowOpened && !mayBeOut) inviteResends.release(groupId, contactPairwiseDid)
        val unsent = storedNonce.takeUnless { mayBeOut }
        if (unsent != null) withContext(NonCancellable) { groupInviteDao.updateInviteStatusByNonce(unsent, GroupInviteStatus.EXPIRED.name) }
        val unclaimed = claimedNonce.takeUnless { mayBeOut }
        if (unclaimed != null) withContext(NonCancellable) { groupInviteDao.requeue(unclaimed) }
    }
}

/** A failure that no later attempt gets past: a queued invite ends with it. Anything else leaves it queued. */
internal fun Throwable.endsQueuedInvite(): Boolean =
    this is GroupFailure.NoDirectChat || this is GroupFailure.GroupFull || this is GroupFailure.NotGroupMember || this is GroupFailure.AlreadyMember || this is GroupFailure.RejoinRefused

/**
 * The body of [queueGroupInvites]: the invites of a round as rows, all or none. A contact who is a member, invited or kept
 * out already is left to its own turn, which says so.
 */
internal suspend fun GroupRepositoryImpl.storeQueuedInvites(groupId: String, invites: List<Pair<String, String>>) = transaction {
    val ourGroupDid = getOurGroupDid(groupId) ?: return@transaction
    val standing = getInviteStanding(groupId)
    val taken = standing.memberPairwiseDids + standing.invitedPairwiseDids + standing.removedPairwiseDids
    val now = System.currentTimeMillis()
    for ((contactPairwiseDid, contactName) in invites) {
        if (contactPairwiseDid in taken) continue
        groupInviteDao.insertGroupInvite(
            GroupMapper.toEntity(
                GroupInvite(
                    id = UUID.randomUUID().toString(),
                    groupId = groupId,
                    inviteeContactId = contactPairwiseDid,
                    inviterGroupDid = ourGroupDid,
                    nonce = generateSecureNonce(),
                    contactName = contactName,
                    createdAt = now,
                    status = GroupInviteStatus.QUEUED,
                ),
            ),
        )
    }
}

/** The body of [sendQueuedInvites]: each queued invite a pass may take ([MailboxHold.takes]), while the connection is there. */
internal suspend fun GroupRepositoryImpl.sendQueued(link: String?) {
    for (row in groupInviteDao.getQueuedInvites()) {
        // With no chat left to send it on, the send below ends it
        val ourPairwiseDid = findOurPairwiseDid(row.inviteePairwiseDid)
        if (ourPairwiseDid != null && !mailboxes.takes(ourPairwiseDid, link)) continue
        if (ourPairwiseDid != null && !webSocketRepository.canSendFrom(ourPairwiseDid)) continue
        sendGroupInvite(row.groupId, row.inviteePairwiseDid, row.contactName)
    }
}

/**
 * What [readInviteTies] found: the contacts tied to a current member, to a tombstone the
 * creator's removal left, and those an invite of ours to is PENDING, each set on its own, and
 * whether we created the group. A plain class, so no DID reaches a log through [toString].
 */
internal class InviteTies(
    val weCreatedIt: Boolean,
    val members: Set<String>,
    val invited: Set<String>,
    val removed: Set<String>,
)

/**
 * The body of [getInviteStanding], inside the caller's transaction, and the reads
 * [recordInviteAccept] checks an accept against.
 */
internal suspend fun GroupRepositoryImpl.readInviteTies(groupId: String): InviteTies {
    val rows = groupMemberDao.getAllRowsForGroup(groupId).associateBy { it.groupDid }
    val ourRow = rows.values.firstOrNull { it.isSelf }
    val weCreatedIt = ourRow?.adminDid != null && ourRow.adminDid == ourRow.groupDid

    // pairwise DID -> group DID, from the accept of an invite of ours and from an invite to us
    val ties = ArrayList<Pair<String, String>>()
    val invited = HashSet<String>()
    for (invite in groupInviteDao.getAllInvitesForGroup(groupId)) {
        if (invite.inviteePairwiseDid.isBlank()) continue
        // One waiting for its turn reads as invited: it will go without being asked again
        if (invite.status == GroupInviteStatus.PENDING.name || invite.status == GroupInviteStatus.QUEUED.name) invited += invite.inviteePairwiseDid
        invite.accepterGroupDid?.let { ties += invite.inviteePairwiseDid to it }
    }
    for (invite in groupInviteDao.getAcceptedIncomingInvites(groupId)) {
        if (invite.inviterPairwiseDid.isBlank()) continue
        ties += invite.inviterPairwiseDid to invite.inviterGroupDid
    }

    val members = HashSet<String>()
    val removed = HashSet<String>()
    for ((pairwiseDid, groupDid) in ties) {
        val row = rows[groupDid] ?: continue
        if (row.isSelf) continue
        when {
            row.leftAt == null -> members += pairwiseDid
            row.leftReason == GroupMemberLeftReason.REMOVED.name -> removed += pairwiseDid
        }
    }
    return InviteTies(weCreatedIt = weCreatedIt, members = members, invited = invited, removed = removed)
}

internal suspend fun GroupRepositoryImpl.settleInviteAccepted(
    nonce: String,
    accepterGroupDid: String,
    accepterName: String,
    accepterPairwiseDid: String?,
    receivedAt: Long,
): Result<GroupInviteAcceptOutcome> = try {
    val acceptedAt = System.currentTimeMillis()

    // Read the invite, check it and the accepter's DID, mark the invite accepted and link it
    // to the accepter's DID, add the member, mirror the roster onto the conversation and
    // queue that roster for every other member as one unit. A half-applied accept leaves a
    // member the conversation cannot name, or a member the rest of the group never hears
    // about: the accept frame is already recorded as processed and the invite is no longer
    // PENDING, so a roster obligation that missed this commit would never come back. The checks share the
    // transaction with the writes they guard, so nothing can claim the DID or settle the
    // invite between the two. rosterLock keeps a delivery that is mid-flight from removing
    // a row this re-queues.
    var joinedGroupId: String? = null
    val outcome = withRosterLock {
        transaction { recordInviteAccept(nonce, accepterGroupDid, accepterName, accepterPairwiseDid, acceptedAt, receivedAt) { joinedGroupId = it } }
    }

    when (outcome) {
        InviteAcceptOutcome.JOINED -> {
            Logger.i(GROUP_FLOW_TAG, "Invite accepted; a new member joined the group")
            joinedGroupId?.let { controlOutbox.get().sendGroupInfoNow(it, listOf(accepterGroupDid)) }
            Result.success(GroupInviteAcceptOutcome.JOINED)
        }
        InviteAcceptOutcome.ALREADY_MEMBER -> {
            Logger.i(GROUP_FLOW_TAG, "Invite accepted; the accepter was already a member of the group")
            Result.success(GroupInviteAcceptOutcome.ALREADY_MEMBER)
        }
        InviteAcceptOutcome.LEAVE_OWED -> {
            // The accepter joined through a group DID of ours we have since left, and their
            // side now lists it as a member. They get the leave every member got.
            Logger.i(GROUP_FLOW_TAG, "Invite accepted after we left the group; telling the accepter we left")
            groupInviteDao.findInviteByNonce(nonce)?.let { invite -> deliverLeave(invite.groupId) { mailboxes.goesNow(it) } }
            Result.failure(GroupFailure.InviteCancelledByLeave())
        }
        InviteAcceptOutcome.INVITE_NOT_FOUND -> Result.failure(GroupFailure.InviteNotFound())
        InviteAcceptOutcome.INVITE_NOT_PENDING -> {
            Logger.w(GROUP_FLOW_TAG, "Refusing an invite accept: the invite is no longer pending")
            Result.failure(GroupFailure.InviteNotPending())
        }
        InviteAcceptOutcome.DID_IN_USE -> {
            Logger.w(GROUP_FLOW_TAG, "Refusing an invite accept: the accepter's group DID is already in use on this device")
            Result.failure(GroupFailure.AccepterDidInUse())
        }
        InviteAcceptOutcome.REMOVED_BY_CREATOR -> {
            Logger.w(GROUP_FLOW_TAG, "Refusing an invite accept: the group's creator removed the contact it went to")
            deliverRefusal(nonce)
            Result.failure(GroupFailure.RejoinRefused())
        }
        InviteAcceptOutcome.GROUP_FULL -> {
            Logger.w(GROUP_FLOW_TAG, "Refusing an invite accept: the group is full")
            deliverRefusal(nonce)
            Result.failure(GroupFailure.GroupFull())
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.e(GROUP_FLOW_TAG, "Failed to mark invite accepted: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * How [recordInviteAccept] ended. Only [JOINED] wrote a member and queued a roster;
 * [ALREADY_MEMBER] settled the invite alone, [LEAVE_OWED] queued our leave for the accepter,
 * and [REMOVED_BY_CREATOR] and [GROUP_FULL] marked the invite REJECTED and queued the answer
 * that says so ([queueRefusal]).
 */
internal enum class InviteAcceptOutcome { JOINED, ALREADY_MEMBER, LEAVE_OWED, INVITE_NOT_FOUND, INVITE_NOT_PENDING, DID_IN_USE, REMOVED_BY_CREATOR, GROUP_FULL }

/**
 * Drops the Olm session and pinned key between our DID in [groupId] and [memberGroupDid], once
 * the member is gone from the group: a member who is added again starts from a new bundle. It
 * runs where the member's row becomes a tombstone ([tombstoneMember]), inside that transaction,
 * and nowhere a removal or leave was refused or kept.
 */
internal suspend fun GroupRepositoryImpl.dropSessionOf(groupId: String, memberGroupDid: String) {
    val ourGroupDid = groupMemberDao.getOurGroupDid(groupId) ?: return
    naviaRepository.ratchetPeersRemoved(ourGroupDid, listOf(memberGroupDid))
}

/** Whether [groupId] has [AppConstants.Group.MAX_MEMBERS] members, ourselves included. */
internal suspend fun GroupRepositoryImpl.isFull(groupId: String): Boolean = groupMemberDao.getOtherMemberDids(groupId).size + 1 >= AppConstants.Group.MAX_MEMBERS

/**
 * The body of [markInviteAccepted]'s transaction. The caller holds [withRosterLock] and runs this
 * inside one transaction, so every check here still holds when the writes that follow it
 * commit.
 *
 * - The invite is read here, not before: a group deleted in the meantime takes its invites
 *   with it, and the member row would otherwise land in a group that is gone.
 * - It has to still be PENDING. The inbound handler found it PENDING or CANCELLED
 *   ([validateInviteAccept]) before calling in, outside this transaction.
 * - A CANCELLED invite is one our own leave, or our removal, cancelled ([applyOwnLeave],
 *   [closeGroupWeWereRemovedFrom]). Its accepter has already written the group DID the invite
 *   came from, ours then, in as a member, and that DID is gone. No member is written: the
 *   accepter is queued for our `group-leave` from that DID, so their side stops sending to it,
 *   unless the DID's keys are already deleted, when nothing can be sent from it. The invite
 *   stays CANCELLED, and a repeated accept queues a second leave, which changes nothing on
 *   their side.
 * - A group DID names exactly one group. An accept from a DID this device already holds
 *   elsewhere ([isDidClaimedElsewhere]) is refused: the invite stays PENDING and no roster is
 *   queued. A DID that is already a member of this group needs no check.
 * - An accept from a DID this group already lists is the answer of a device that joined
 *   through someone else (`docs/protocols/groups.md`, "Creating and joining"). It marks the invite accepted and leaves the
 *   member's row, the conversation and the roster queue alone: the group has not changed.
 * - Only the creator may invite back a member the creator removed (`docs/protocols/groups.md`, "Ponovni
 *   poziv"), and the removal can arrive after the invite went out. So when we did not create
 *   the group, an accept from a new DID is refused while the contact the invite went to is
 *   tied to a tombstone the creator's removal left, and to no current member
 *   ([readInviteTies]). The invite is marked REJECTED and nothing else is written; the accepter
 *   lists us in a group this device does not let them into.
 * - The invite records [accepterGroupDid] as the group DID its contact answered from, when
 *   the accept names that contact as [accepterPairwiseDid] ([linkAccepter]).
 */
internal suspend fun GroupRepositoryImpl.recordInviteAccept(
    nonce: String,
    accepterGroupDid: String,
    accepterName: String,
    accepterPairwiseDid: String?,
    acceptedAt: Long,
    lineAt: Long = acceptedAt,
    onJoined: (groupId: String) -> Unit = {},
): InviteAcceptOutcome {
    val invite = groupInviteDao.findInviteByNonce(nonce) ?: return InviteAcceptOutcome.INVITE_NOT_FOUND
    if (invite.status == GroupInviteStatus.CANCELLED.name) {
        if (endedGroupMembershipDao.areKeysDeleted(invite.inviterGroupDid)) {
            // Nothing can be packed from that DID any more, and the mediator was told it
            // receives nothing: no leave can reach the accepter
            Logger.w(GROUP_FLOW_TAG, "An accept of a cancelled invite is owed a leave from a group DID whose keys are gone")
            return InviteAcceptOutcome.LEAVE_OWED
        }
        groupLeaveOutboxDao.enqueue(
            listOf(
                GroupLeaveOutboxEntity(
                    groupId = invite.groupId,
                    recipientDid = accepterGroupDid,
                    ourGroupDid = invite.inviterGroupDid,
                    queuedAt = acceptedAt,
                ),
            ),
        )
        return InviteAcceptOutcome.LEAVE_OWED
    }
    if (invite.status != GroupInviteStatus.PENDING.name) return InviteAcceptOutcome.INVITE_NOT_PENDING

    val knownRow = groupMemberDao.getMember(invite.groupId, accepterGroupDid)
    if (knownRow == null && isDidClaimedElsewhere(accepterGroupDid, invite.groupId)) {
        return InviteAcceptOutcome.DID_IN_USE
    }
    if (knownRow == null && isRemovedByCreator(invite)) {
        groupInviteDao.updateInviteStatusByNonce(nonce, GroupInviteStatus.REJECTED.name)
        queueRefusal(invite, accepterGroupDid, acceptedAt)
        return InviteAcceptOutcome.REMOVED_BY_CREATOR
    }

    if (knownRow == null && isFull(invite.groupId)) {
        groupInviteDao.updateInviteStatusByNonce(nonce, GroupInviteStatus.REJECTED.name)
        queueRefusal(invite, accepterGroupDid, acceptedAt)
        return InviteAcceptOutcome.GROUP_FULL
    }

    groupInviteDao.updateInviteStatusByNonce(nonce, GroupInviteStatus.ACCEPTED.name)

    if (knownRow != null) {
        // Our own row, or a member who left, is not somebody we invited: nothing to link
        if (!knownRow.isSelf && knownRow.leftAt == null) linkAccepter(invite, accepterGroupDid, accepterPairwiseDid)
        return InviteAcceptOutcome.ALREADY_MEMBER
    }

    groupMemberDao.insertMember(
        GroupMemberEntity(
            groupId = invite.groupId,
            groupDid = accepterGroupDid,
            displayName = accepterName,
            isSelf = false,
            addedAt = acceptedAt,
            addedByDid = invite.inviterGroupDid,
        ),
    )
    linkAccepter(invite, accepterGroupDid, accepterPairwiseDid)

    updateConversationParticipants(invite.groupId)

    queueRoster(invite.groupId, queuedAt = acceptedAt)
    controlOutbox.get().oweGroupInfo(invite.groupId, listOf(accepterGroupDid))
    onJoined(invite.groupId)

    // A refusal of an earlier invite that has not gone out yet would tell them they are not in
    groupLeaveOutboxDao.remove(invite.groupId, invite.inviterGroupDid, accepterGroupDid)
    groupRemoveOutboxDao.remove(invite.groupId, accepterGroupDid, accepterGroupDid)
    writeMemberLine(invite.groupId, SystemLine.MemberEvent.JOINED, accepterGroupDid, byDid = null, at = lineAt)
    return InviteAcceptOutcome.JOINED
}

/**
 * Queues the answer to an accept of [invite] that we refuse (`docs/protocols/groups.md`, "A refused
 * accept"), inside [recordInviteAccept]'s transaction: for [accepterGroupDid] alone, from the group
 * DID the invite came from, and with nothing written about the group here. The group's creator
 * removes the accepter, which closes the group on their side; anybody else queues a row for the leave
 * outbox, which goes out as `group-refused` because our membership has not ended.
 */
private suspend fun GroupRepositoryImpl.queueRefusal(invite: GroupInviteEntity, accepterGroupDid: String, queuedAt: Long) {
    val us = groupMemberDao.getSelfMember(invite.groupId) ?: return
    if (us.adminDid == us.groupDid) {
        groupRemoveOutboxDao.enqueue(
            listOf(
                GroupRemoveOutboxEntity(
                    groupId = invite.groupId,
                    removedDid = accepterGroupDid,
                    recipientDid = accepterGroupDid,
                    ourGroupDid = invite.inviterGroupDid,
                    queuedAt = queuedAt,
                ),
            ),
        )
    } else {
        groupLeaveOutboxDao.enqueue(
            listOf(
                GroupLeaveOutboxEntity(
                    groupId = invite.groupId,
                    recipientDid = accepterGroupDid,
                    ourGroupDid = invite.inviterGroupDid,
                    queuedAt = queuedAt,
                ),
            ),
        )
    }
}

/** Sends what [queueRefusal] queued for the invite of [nonce]; what cannot go out now stays queued for the reconnect sweep. */
private suspend fun GroupRepositoryImpl.deliverRefusal(nonce: String) {
    val groupId = groupInviteDao.findInviteByNonce(nonce)?.groupId ?: return
    deliverRemove(groupId) { mailboxes.goesNow(it) }
    deliverLeave(groupId) { mailboxes.goesNow(it) }
}

/**
 * Records on [invite] that the contact it went to answered from [accepterGroupDid]
 * (`docs/protocols/groups.md`, "Creating and joining"). Runs inside [recordInviteAccept]'s transaction.
 *
 * The nonce only proves that the accept's author saw our invite, not that our invite was
 * addressed to them: a contact can relay it to somebody else, whose accept then carries the
 * same nonce. So the accept has to name the contact the invite went to, [accepterPairwiseDid]
 * equal to the invite's pairwise DID, and an accept that names nobody (an older client) or
 * somebody else links nobody. The link is also written only where it agrees with everything
 * this device already knows about the group: a group DID answers for one contact, a contact
 * answers from one group DID at a time, and an invite to us that tied either of them to
 * somebody else wins. A group DID of the contact's whose membership ended here, by a leave or
 * a removal, is not in the way: a contact invited again joins under a new group DID
 * (`docs/protocols/groups.md`). Otherwise the invite stays accepted, as any accept leaves
 * it, and links nobody. The link is written once and never overwritten.
 */
private suspend fun GroupRepositoryImpl.linkAccepter(invite: GroupInviteEntity, accepterGroupDid: String, accepterPairwiseDid: String?) {
    if (accepterPairwiseDid == null) {
        Logger.d(GROUP_FLOW_TAG, "Not linking an invite to the group DID that accepted it: the accept names no pairwise DID")
        return
    }
    if (accepterPairwiseDid != invite.inviteePairwiseDid) {
        Logger.w(GROUP_FLOW_TAG, "Not linking an invite to the group DID that accepted it: the accept names a contact the invite did not go to")
        return
    }
    if (groupInviteDao.isLinkContradicted(invite.groupId, invite.inviteePairwiseDid, accepterGroupDid)) {
        Logger.w(GROUP_FLOW_TAG, "Not linking an invite to the group DID that accepted it: the link contradicts one already held")
        return
    }
    groupInviteDao.recordAccepterGroupDid(invite.nonce, accepterGroupDid)
}

/**
 * Whether the contact [invite] went to is one the group's creator removed, and only the creator
 * may let back in: we did not create the group, and this device ties the contact to a
 * tombstone a removal left and to no current member ([readInviteTies]). An invite of ours to
 * them that is still PENDING does not count against it, unlike in [getInviteStanding]: it is
 * the invite being checked. Runs inside [recordInviteAccept]'s transaction.
 */
private suspend fun GroupRepositoryImpl.isRemovedByCreator(invite: GroupInviteEntity): Boolean {
    if (invite.inviteePairwiseDid.isBlank()) return false
    val ties = readInviteTies(invite.groupId)
    return !ties.weCreatedIt && invite.inviteePairwiseDid in ties.removed && invite.inviteePairwiseDid !in ties.members
}
