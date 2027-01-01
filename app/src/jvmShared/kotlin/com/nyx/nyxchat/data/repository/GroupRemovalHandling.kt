package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.WRITTEN_REMOVALS
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.map

// How GroupRepositoryImpl applies a removal a group's admin sent, and the pending removals kept
// until their sender is known to be the admin.

/**
 * The body of [recordMemberRemoved]'s transaction. The caller holds [rosterLock].
 *
 * Only the admin may remove a member, and the admin is the group DID our own row records
 * for the group: from the invite we accepted, from a roster of the member we joined through, or from
 * the leave of the admin before ([resolveAdmin]). Nothing a removal carries can change who that is.
 * While our row records none, and from a current member who is not the admin, the removal is kept
 * for later ([keepUntilCreatorKnown]).
 */
internal suspend fun GroupRepositoryImpl.applyMemberRemoval(
    groupId: String,
    senderGroupDid: String,
    removedDid: String,
    removedAt: Long,
    lineAt: Long = removedAt,
    left: Boolean = false,
    live: Boolean = false,
): RemovalApplied {
    val removedGroupDid = groupMemberDao.currentDidOf(groupId, removedDid)
    val ourRow = groupMemberDao.getSelfMember(groupId) ?: return RemovalApplied(GroupRemoveOutcome.NOT_OUR_GROUP)
    val ourGroupDids = groupMemberDao.getAllOurGroupDids()
    if (senderGroupDid in ourGroupDids) return RemovalApplied(GroupRemoveOutcome.OUR_OWN_DID)

    val creatorDid = ourRow.adminDid
    if (creatorDid == null || senderGroupDid != creatorDid) {
        // Somebody who is not here will never be the admin; a member may be the next one, whose leave has not reached us
        if (creatorDid != null && groupMemberDao.getMember(groupId, senderGroupDid)?.let { !it.isSelf && it.leftAt == null } != true) {
            return RemovalApplied(GroupRemoveOutcome.NOT_CREATOR)
        }
        return RemovalApplied(keepUntilCreatorKnown(groupId, ourRow, ourGroupDids, senderGroupDid, removedGroupDid, removedAt))
    }
    return applyCreatorRemoval(groupId, ourRow, ourGroupDids, creatorDid, removedGroupDid, removedAt, lineAt, left, live)
}

/**
 * Keeps a removal that cannot be applied yet, inside [applyMemberRemoval]'s transaction (`docs/protocols/groups.md`,
 * "Leaving and removal"): [ourRow] records no admin, or another one than its sender. The sender's outbox lets go of a removal
 * once its frame reaches the socket, so dropping it here would lose it for good.
 *
 * Only what can be told without the admin is checked now, and a frame that fails it is not
 * kept: a sender who left the group can never be its creator, a removal naming its own sender
 * would name the creator, and a member who is already gone or another of our own group DIDs
 * leaves nothing to remove. The rest, the sender above all, is checked once our row names the
 * admin ([settlePendingRemovals]).
 *
 * Any authenticated DID can send one, so the kept rows are bounded per sender, not per group: a
 * bound per group would let a flood from anybody who knows the group id push out the creator's
 * removal, the one row that counts. A sender who is a current member keeps at most
 * [AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER] removals, and a new one pushes out their
 * own oldest. Every other sender, a DID the group has no row for yet, shares
 * [AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS] with the rest of them, and pushes
 * out only their oldest. The creator is almost always a member we know by the time its removal
 * arrives: the roster of the member we joined through names it.
 */
internal suspend fun GroupRepositoryImpl.keepUntilCreatorKnown(
    groupId: String,
    ourRow: GroupMemberEntity,
    ourGroupDids: List<String>,
    senderGroupDid: String,
    removedDid: String,
    receivedAt: Long,
): GroupRemoveOutcome {
    val removedGroupDid = groupMemberDao.currentDidOf(groupId, removedDid)
    val sender = groupMemberDao.getMember(groupId, senderGroupDid)
    if (sender != null && (sender.isSelf || sender.leftAt != null)) return GroupRemoveOutcome.NOT_CREATOR
    if (removedGroupDid == senderGroupDid) return GroupRemoveOutcome.NAMES_CREATOR
    if (removedGroupDid != ourRow.groupDid && removedGroupDid in ourGroupDids) return GroupRemoveOutcome.DID_IN_USE
    if (groupMemberDao.getMember(groupId, removedGroupDid)?.leftAt != null) return GroupRemoveOutcome.ALREADY_GONE

    groupPendingRemovalDao.insert(
        GroupPendingRemovalEntity(
            groupId = groupId,
            senderDid = senderGroupDid,
            removedDid = removedGroupDid,
            receivedAt = receivedAt,
        ),
    )
    // A sender with a row here is a current member: those who left were refused above
    val pushedOut = if (sender != null) {
        groupPendingRemovalDao.trimSender(groupId, senderGroupDid, AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER)
    } else {
        groupPendingRemovalDao.trimNonMemberSenders(groupId, AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS)
    }
    if (pushedOut > 0) {
        Logger.w(GROUP_FLOW_TAG, "Too many removals kept from one source; dropped the oldest $pushedOut")
    }
    return GroupRemoveOutcome.PENDING_CREATOR
}

/**
 * Applies the removals kept for [groupId] whose sender our row now names as the admin, inside the
 * caller's transaction; the caller holds [rosterLock]. It runs when a roster records the admin
 * ([applyMemberRoster]) and when a leave hands the group on ([resolveAdmin]).
 *
 * The admin's rows are applied oldest first, with every check a removal from the admin gets
 * ([applyCreatorRemoval]), and go; with [crossed], the admins the group went through since the last one our row named, each in
 * turn. One of another current member stays, as they may be the admin later, and so does one of a member who left and named
 * somebody, as the walk may yet cross them; one of anybody else goes, as does one older than
 * [AppConstants.Group.PENDING_REMOVAL_MAX_AGE_MS]. One that removes us closes the group, and nothing after it applies.
 *
 * @return what the removal that closed the group left owed, or null when the group is still open
 */
internal suspend fun GroupRepositoryImpl.settlePendingRemovals(groupId: String, at: Long, crossed: List<String> = emptyList()): RemovalApplied? {
    groupPendingRemovalDao.deleteReceivedBefore(at - AppConstants.Group.PENDING_REMOVAL_MAX_AGE_MS)
    val kept = groupPendingRemovalDao.getForGroup(groupId)
    if (kept.isEmpty()) return null

    val ourRow = groupMemberDao.getSelfMember(groupId) ?: return null
    val creatorDid = ourRow.adminDid ?: return null
    val ourGroupDids = groupMemberDao.getAllOurGroupDids()

    var applied = 0
    val bySender = kept.groupBy { groupMemberDao.currentDidOf(groupId, it.senderDid) }
    val admins = (crossed + creatorDid).distinct()
    for (admin in admins) {
        for (row in bySender[admin].orEmpty()) {
            groupPendingRemovalDao.delete(row.id)
            val result = applyCreatorRemoval(groupId, ourRow, ourGroupDids, admin, row.removedDid, at, heldIt = admin in crossed)
            if (result.outcome in WRITTEN_REMOVALS) applied++
            if (result.closedGroupDid != null) return result
        }
    }
    for ((senderDid, rows) in bySender - admins.toSet()) {
        val sender = groupMemberDao.getMember(groupId, senderDid)
        val mayBeAdmin = sender != null && !sender.isSelf && (sender.leftAt == null || sender.leftReason == GroupMemberLeftReason.LEFT.name && sender.adminDid != null)
        if (!mayBeAdmin) rows.forEach { groupPendingRemovalDao.delete(it.id) }
    }
    if (applied > 0) Logger.i(GROUP_FLOW_TAG, "Applied $applied removal(s) kept from the admin")
    return null
}

/**
 * Applies a removal from [creatorDid], the creator [ourRow] records, inside the caller's
 * transaction; the caller holds [rosterLock].
 *
 * A creator who left removes nobody, and the frame cannot name the creator. A creator we hold
 * no row for yet is not one who left: we joined through somebody else, and the roster that
 * names the creator is still on its way.
 *
 * A DID the group has no row for gets a removal's tombstone, unless this device holds it
 * elsewhere ([isDidClaimedElsewhere]): it is a member we have not heard of yet, and a roster
 * that still lists it, sent before its sender applied the removal, then finds the tombstone
 * and does not add it.
 *
 * With [left] the creator says that the member left, to somebody who may have missed it: the same
 * writes, recorded as a leave. It never closes the group on us as a leave of our own.
 */
internal suspend fun GroupRepositoryImpl.applyCreatorRemoval(
    groupId: String,
    ourRow: GroupMemberEntity,
    ourGroupDids: List<String>,
    creatorDid: String,
    removedDid: String,
    removedAt: Long,
    lineAt: Long = removedAt,
    left: Boolean = false,
    live: Boolean = false,
    heldIt: Boolean = false,
): RemovalApplied {
    val reason = if (left) GroupMemberLeftReason.LEFT else GroupMemberLeftReason.REMOVED
    val removedGroupDid = groupMemberDao.currentDidOf(groupId, removedDid)
    val sender = groupMemberDao.getMember(groupId, creatorDid)
    // [heldIt]: a removal they sent while they were the admin, kept until the group was seen to have been theirs
    if (sender != null && (sender.isSelf || sender.leftAt != null && !heldIt)) return RemovalApplied(GroupRemoveOutcome.NOT_CREATOR)
    if (removedGroupDid == creatorDid) return RemovalApplied(GroupRemoveOutcome.NAMES_CREATOR)

    if (removedGroupDid == ourRow.groupDid) {
        // An answer that leaves the moment the removal arrives would show that both come from one phone
        val notBefore = if (live) removedAt + random.nextLong(AppConstants.Group.REMOVED_ANSWER_MAX_DELAY_MS + 1) else 0L
        val leaveOwed = closeGroupWeWereRemovedFrom(groupId, ourRow.groupDid, removedAt, tellEveryone = live, remover = creatorDid, notBefore = notBefore)
        return RemovalApplied(GroupRemoveOutcome.REMOVED_US, closedGroupDid = ourRow.groupDid, leaveOwed = leaveOwed, dueAt = notBefore)
    }
    // Our own DID in another group is not a member of this one
    if (removedGroupDid in ourGroupDids) return RemovalApplied(GroupRemoveOutcome.DID_IN_USE)

    val member = groupMemberDao.getMember(groupId, removedGroupDid)
    if (member == null) {
        val buried = buryUnknown(groupId, removedGroupDid, removedAt, reason)
        return RemovalApplied(if (buried) GroupRemoveOutcome.REMOVED_UNKNOWN else GroupRemoveOutcome.DID_IN_USE)
    }
    if (member.leftAt != null) return RemovalApplied(GroupRemoveOutcome.ALREADY_GONE)

    tombstoneMember(groupId, removedGroupDid, removedAt, reason)
    if (left) {
        writeMemberLine(groupId, SystemLine.MemberEvent.LEFT, removedGroupDid, byDid = null, at = lineAt)
    } else {
        writeMemberLine(groupId, SystemLine.MemberEvent.REMOVED, removedGroupDid, byDid = creatorDid, at = lineAt)
    }
    return RemovalApplied(GroupRemoveOutcome.REMOVED)
}

/** Writes the tombstone of [did], gone from [groupId] before we heard of them; false, and nothing written, when this device holds the DID elsewhere. */
internal suspend fun GroupRepositoryImpl.buryUnknown(groupId: String, did: String, at: Long, reason: GroupMemberLeftReason): Boolean {
    if (isDidClaimedElsewhere(did, groupId)) return false
    groupMemberDao.insertMember(
        GroupMemberEntity(
            groupId = groupId,
            groupDid = did,
            // Nobody has named them to us, and nothing of theirs will reach the group
            displayName = "",
            isSelf = false,
            addedAt = at,
            leftAt = at,
            leftReason = reason.name,
        ),
    )
    return true
}

/**
 * Closes a group whose admin removed us, inside the transaction of that removal
 * ([applyCreatorRemoval]): what our own leave writes ([applyOwnLeave]). With [tellEveryone], a removal
 * taken as it arrived, the `group-leave` is owed to every current member but the [remover], none of them before [notBefore]: one whose app takes no removal
 * from an admin the group was handed to learns from it that we are gone. Taken late, it is owed only to
 * the current members who joined through our invites. The admin told every member it knew, and a member
 * who joined through us may not be one of them yet: telling the group about them was our
 * roster's job, and that queue goes with the group. A member who already applied the removal
 * changes nothing on our leave.
 *
 * The membership is recorded as ended by [reason], a removal unless the group never took us in,
 * which the chat and the chat list show as a removal either way, and its DID's keys are deleted later, once nothing is owed from it
 * ([deleteKeysOfEndedMemberships]): the leave goes first.
 *
 * @return whether a `group-leave` was queued
 */
internal suspend fun GroupRepositoryImpl.closeGroupWeWereRemovedFrom(
    groupId: String,
    ourGroupDid: String,
    removedAt: Long,
    reason: GroupMemberLeftReason = GroupMemberLeftReason.REMOVED,
    tellEveryone: Boolean = false,
    remover: String? = null,
    notBefore: Long = 0,
): Boolean {
    val recipients = (if (tellEveryone) groupMemberDao.getOtherMemberDids(groupId) else groupMemberDao.getOtherMemberDidsAddedBy(groupId, ourGroupDid))
        .filterNot { it == remover }
    // As in [applyOwnLeave]: a refusal still queued from this DID is not one of the leaves owed now
    groupLeaveOutboxDao.dropQueuedBefore(ourGroupDid, Long.MAX_VALUE)
    if (recipients.isNotEmpty()) {
        groupLeaveOutboxDao.enqueue(
            recipients.map { recipientDid ->
                GroupLeaveOutboxEntity(
                    groupId = groupId,
                    recipientDid = recipientDid,
                    ourGroupDid = ourGroupDid,
                    queuedAt = removedAt,
                    notBefore = notBefore,
                )
            },
        )
    }

    recordEndedMembership(groupId, ourGroupDid, reason, removedAt)
    groupRosterOutboxDao.clearGroup(groupId)
    groupInviteAnswerOutboxDao.clearGroup(groupId)
    groupPendingRemovalDao.clearGroup(groupId)
    groupPendingFrameDao.clearGroup(groupId)
    groupInviteDao.cancelPendingInvitesForGroup(groupId)
    groupMemberDao.deleteCurrentMembersForGroup(groupId)
    conversationDao.updateStatus(groupId, ConversationStatus.CLOSED.name)
    return recipients.isNotEmpty()
}

internal suspend fun GroupRepositoryImpl.recordEndedMembership(groupId: String, ourGroupDid: String, reason: GroupMemberLeftReason, endedAt: Long) {
    endedGroupMembershipDao.record(
        EndedGroupMembershipEntity(
            ourGroupDid = ourGroupDid,
            groupId = groupId,
            reason = reason.name,
            endedAt = endedAt,
        ),
    )
}

/**
 * What [applyMemberRemoval] did, the group DID of ours it closed, if it closed the group, and
 * whether that left a `group-leave` queued. A plain class, so no DID reaches a log through
 * [toString].
 */
internal class RemovalApplied(
    val outcome: GroupRemoveOutcome,
    val closedGroupDid: String? = null,
    val leaveOwed: Boolean = false,
    /** When the leave that is owed may go, 0 for at once. */
    val dueAt: Long = 0,
)
