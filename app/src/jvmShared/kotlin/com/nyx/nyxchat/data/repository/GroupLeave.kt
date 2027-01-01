package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.advertiseLaterWithin
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.rebind.LeaveRoute
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map

// How GroupRepositoryImpl records a member who left, leaves a group itself and drops the keys of
// ended memberships.

/**
 * The body of [recordMemberLeft]'s transaction. The caller holds [withRosterLock].
 *
 * The member's row stays as a tombstone rather than being deleted: the DID-occupancy checks
 * keep counting it, a roster cannot add it back, and its name still signs old messages.
 */
internal suspend fun GroupRepositoryImpl.applyMemberLeave(
    groupId: String,
    memberGroupDid: String,
    leftAt: Long,
    lineAt: Long = leftAt,
    keepAdminSession: Boolean = false,
): GroupLeaveOutcome {
    if (groupMemberDao.getSelfMember(groupId) == null) return GroupLeaveOutcome.NOT_OUR_GROUP
    if (memberGroupDid in groupMemberDao.getAllOurGroupDids()) return GroupLeaveOutcome.OUR_OWN_DID

    val member = groupMemberDao.getMember(groupId, memberGroupDid) ?: return GroupLeaveOutcome.UNKNOWN_MEMBER
    if (member.isSelf) return GroupLeaveOutcome.OUR_OWN_DID
    if (member.leftAt != null) return GroupLeaveOutcome.ALREADY_LEFT

    // A linked device of the admin cannot say who takes over: the session stays for the word of their own phone
    val keepSession = keepAdminSession && groupMemberDao.getAdminDid(groupId)?.let { groupMemberDao.currentDidOf(groupId, it) } == memberGroupDid
    tombstoneMember(groupId, memberGroupDid, leftAt, GroupMemberLeftReason.LEFT, keepSession)
    writeMemberLine(groupId, SystemLine.MemberEvent.LEFT, memberGroupDid, byDid = null, at = lineAt)
    return GroupLeaveOutcome.LEFT
}

/**
 * Hands [groupId] on from an admin who left to the member their leave named, and on from that one if they left too
 * (`docs/protocols/groups.md`, "Handing the group over"), inside the caller's transaction, under [withRosterLock].
 *
 * The walk starts at the admin our own row records and follows the name on each `LEFT` tombstone. It stops at a member who is
 * here, at a tombstone that names nobody, and at a name that is no member of this group or one who was removed. It runs after
 * every leave and every roster, so the order in which the leaves and the roster that names the admin arrive does not matter.
 *
 * With a new admin the name and the picture start their revisions again unless that is us, the chat gets a line, and the
 * removals kept from each admin the walk crossed are applied.
 *
 * @return what a kept removal that closed the group left owed, or null when the group is still open
 */
internal suspend fun GroupRepositoryImpl.resolveAdmin(groupId: String, at: Long, lineAt: Long = at): RemovalApplied? {
    val recorded = groupMemberDao.getAdminDid(groupId) ?: return null
    val start = groupMemberDao.currentDidOf(groupId, recorded)
    var admin = start
    val seen = mutableSetOf(start)
    // The admins after the recorded one, in the order they held the group
    val crossed = mutableListOf<String>()
    while (true) {
        val left = groupMemberDao.getMember(groupId, admin)?.takeIf { it.leftReason == GroupMemberLeftReason.LEFT.name } ?: break
        val named = groupMemberDao.currentDidOf(groupId, left.adminDid ?: break)
        val heir = groupMemberDao.getMember(groupId, named) ?: break
        if (heir.leftReason == GroupMemberLeftReason.REMOVED.name || !seen.add(named)) break
        admin = named
        crossed += named
    }
    if (admin == start) return null

    groupMemberDao.repointAdmin(groupId, recorded, admin)
    // The others count from their own admin's revisions again. Ours stay where we are that admin: later joiners are told from them
    if (admin != groupMemberDao.getOurGroupDid(groupId)) conversationDao.resetProfileRevs(groupId)
    // One who has left as well is no news: the group then has no admin, which the members sheet says
    if (groupMemberDao.getMember(groupId, admin)?.leftAt == null) {
        // One millisecond on, so it reads after the line of the leave that brought it about
        writeMemberLine(groupId, SystemLine.MemberEvent.ADMIN, admin, byDid = null, at = lineAt + 1)
    }
    return settlePendingRemovals(groupId, at, crossed)
}

/**
 * Our group DID in [groupId] when a `group-refused` from [memberGroupDid] closes the group here
 * (`docs/protocols/groups.md`, "A refused accept"), else null. It does when [memberGroupDid] is who
 * invited us, the invite named somebody else as the group's creator, this device has never held a row
 * for that creator, and it knows no other current member: no roster ever came. A group we were taken
 * into is left alone, and so is one whose creator invited us, who answers with `group-remove`.
 */
internal suspend fun GroupRepositoryImpl.ourDidWhereNeverTakenIn(groupId: String, memberGroupDid: String): String? {
    val us = groupMemberDao.getSelfMember(groupId) ?: return null
    val creator = us.adminDid ?: return null
    if (us.addedByDid != memberGroupDid) return null
    // A creator this device holds a row for, the inviter and ourselves among them, means a group that took us in
    if (groupMemberDao.getMember(groupId, creator) != null) return null
    return us.groupDid.takeIf { groupMemberDao.getOtherMemberDids(groupId) == listOf(memberGroupDid) }
}

/**
 * Writes the system line that tells the chat of [groupId] what happened to [memberDid], inside
 * the caller's transaction. Nothing is written when the group has no conversation here: the
 * line's foreign key would fail and roll the member change back, and the frame would come again
 * for ever. The line is read and unattributed, so it never touches the conversation's timestamp,
 * its unread count or a notification.
 */
internal suspend fun GroupRepositoryImpl.writeMemberLine(
    groupId: String,
    event: SystemLine.MemberEvent,
    memberDid: String,
    byDid: String?,
    at: Long,
) {
    if (conversationDao.getConversationById(groupId) == null) return
    messageDao.insertNewMessage(MessageControlOps.systemLine(groupId, SystemLineCodec.memberContent(event, memberDid, byDid), at))
}

/**
 * Turns a current member's row into a tombstone for [reason], rewrites the conversation's
 * participants from the members who remain, drops the member's rows from the roster outbox and,
 * unless [keepSession], the member's Olm session. Runs inside the caller's transaction, under
 * [withRosterLock].
 *
 * The creator's own removal keeps the session: the removed member is still owed the
 * `group-remove` that tells it, and that frame needs a session to be packed. It goes once the
 * mediator has taken that frame ([deliverQueuedRemove]). A leave of the admin from a linked device keeps it too
 * ([applyMemberLeave]).
 */
internal suspend fun GroupRepositoryImpl.tombstoneMember(
    groupId: String,
    memberGroupDid: String,
    at: Long,
    reason: GroupMemberLeftReason,
    keepSession: Boolean = false,
) {
    groupMemberDao.markLeft(groupId, memberGroupDid, at, reason.name)
    updateConversationParticipants(groupId)
    groupRosterOutboxDao.remove(groupId, memberGroupDid)
    // Nothing renews the mark on a member who is gone
    pay.forget(listOf(memberGroupDid))
    if (!keepSession) dropSessionOf(groupId, memberGroupDid)
}

/** Drops the session with [memberGroupDid] when they left [groupId] and it was kept for their own phone to be heard. */
internal suspend fun GroupRepositoryImpl.dropSessionOfOneWhoLeft(groupId: String, memberGroupDid: String) {
    // A removal of ours keeps its session until the group-remove is gone, which is not ours to cut short
    if (groupMemberDao.getMember(groupId, memberGroupDid)?.leftReason == GroupMemberLeftReason.LEFT.name) dropSessionOf(groupId, memberGroupDid)
}

// Keys of ended memberships

internal suspend fun GroupRepositoryImpl.purgeEndedKeys(endedBefore: Long): Result<Int> = try {
    var deleted = 0
    for (membership in endedGroupMembershipDao.getWithKeysEndedBefore(endedBefore)) {
        val outcome = try {
            withRosterLock { deleteKeysIfNothingOwed(membership) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            // The app lock closed Navia: every DID after this one would fail the same way
            Logger.i(GROUP_FLOW_TAG, "Navia is closed; the keys of ended memberships wait for a later pass")
            break
        } catch (e: Exception) {
            // One DID whose keys cannot be deleted does not hold up the rest
            Logger.w(GROUP_FLOW_TAG, "Could not delete the keys of an ended membership: ${e.javaClass.simpleName}")
            false
        }
        if (outcome) deleted++
    }
    val forgotten = endedGroupMembershipDao.deleteSettledOfDeletedGroups()
    // A session kept for an admin whose own phone was never heard goes after its month
    for (member in groupMemberDao.getLeftBefore(System.currentTimeMillis() - AppConstants.Group.KEPT_SESSION_MAX_AGE_MS)) {
        withRosterLock { dropSessionOf(member.groupId, member.groupDid) }
    }
    // A removal nobody turned out to be the admin for
    groupPendingRemovalDao.deleteReceivedBefore(System.currentTimeMillis() - AppConstants.Group.PENDING_REMOVAL_MAX_AGE_MS)
    if (deleted > 0 || forgotten > 0) {
        Logger.i(GROUP_FLOW_TAG, "Deleted the keys of $deleted ended membership(s); forgot $forgotten of deleted groups")
    }
    Result.success(deleted)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
    Logger.e(GROUP_FLOW_TAG, "Deleting the keys of ended memberships failed: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * Deletes the keys of [membership]'s group DID when nothing needs them any more. The caller
 * holds [withRosterLock], so no delivery packs from the DID and no late accept queues a leave from
 * it between the check and the deletion.
 *
 * The keys stay while a `group-leave` or a `group-remove` is still queued from the DID, while
 * one of our member rows holds it, and while we are in the group again under another DID: a
 * group we joined again keeps them until that membership ends too. They are recorded as deleted
 * only after Navia removed them, so a crash in between deletes them again on the next pass.
 *
 * @return whether the keys were deleted
 */
private suspend fun GroupRepositoryImpl.deleteKeysIfNothingOwed(membership: EndedGroupMembershipEntity): Boolean {
    val did = membership.ourGroupDid
    if (groupLeaveOutboxDao.hasQueuedFrom(did) || groupRemoveOutboxDao.hasQueuedFrom(did)) return false
    if (did in groupMemberDao.getAllOurGroupDids()) return false
    if (groupMemberDao.getSelfMember(membership.groupId) != null) return false

    // A group mailbox is closed before its keys go: its link authenticates with them
    if (!receiveDids.discard(did)) return false
    pay.forget(listOf(did))
    naviaManager.removeDidKeysIfOpen(did)
    endedGroupMembershipDao.markKeysDeleted(did, System.currentTimeMillis())
    return true
}

// Our Own Leave

/** The body of [leaveGroup]: the leave's transaction, then its closing advertise and its first delivery. */
internal suspend fun GroupRepositoryImpl.leaveAndTell(groupId: String, eraseMine: Boolean, heard: HeardAction?, successor: String?): Result<GroupFanOutResult> {
    val leftAt = System.currentTimeMillis()
    // A linked device hands no group on, and a leave from it would leave the group without an admin
    if (heard == null && !linkedDevices.isMain() && administersWithOthers(groupId)) return Result.failure(GroupFailure.AdminOnMainDevice())
    // The checks share the transaction with the writes they guard, and rosterLock keeps an
    // accept or a roster delivery from working on the group's rows halfway through.
    // The new DID's link is dialled before the leave picks the DIDs it goes from, and never inside the transaction
    groupMoves.get().beforeLeave(groupId)
    // Asked before our other devices are told, so that they are not told of a leave that is then refused, and again in the transaction
    if (successor != null && !canHandTo(groupId, successor, heard)) return Result.failure(GroupFailure.SuccessorUnavailable())
    if (canLeave(groupId, heard)) sync.get().leaving(groupId, eraseMine, heard, successor)
    val left = withRosterLock {
        transaction {
            // One who left while we were telling our other devices takes over nothing: the leave goes on without a name
            applyOwnLeave(groupId, leftAt, eraseMine, heard, successor?.takeIf { canHandTo(groupId, it, heard) })?.also { sync.get().groupLeft(groupId, eraseMine, heard) }
        }
    }

    if (left == null) {
        Logger.w(GROUP_FLOW_TAG, "Refusing to leave a group that is not an active group of ours")
        return Result.failure(GroupFailure.NotActiveGroup())
    }

    Logger.i(GROUP_FLOW_TAG, "Left a group; telling ${left.recipients} member(s)")
    // A frame held for later is sent by nothing unless the sweep is told when
    left.heldUntil.forEach(catchUps::wakeAt)
    // Nothing receives on the DID any more: the writer sends its one closing advertise, as a
    // delete does, right after the commit. It returns at once, and the frames below do not
    // need it.
    // A leave another device made is an event: nothing of it touches a mailbox the frame did not come on
    for (did in listOf(left.ourGroupDid) + left.otherDids) {
        if (heard == null || !mailboxes.holds(did)) mediatorAuthAdvertiser.advertiseLaterWithin(did)
    }
    // A removal we still owe goes first: a member who applies our leave before it no longer
    // takes a removal from us
    // A leave another device of ours made is an event here: it goes on the group's link while that is up
    val goes: suspend (String) -> Boolean = { heard == null || mailboxes.goesNow(it) }
    deliverRemove(groupId, goes)
    // The leave has committed whatever this delivery does: a failure here leaves the rows
    // queued for the reconnect sweep, which is what the outbox is for.
    val delivered = deliverLeave(groupId, goes).getOrElse { GroupFanOutResult(sent = 0, queued = left.recipients) }
    if (heard == null) sync.get().flushChat(groupId)
    return Result.success(delivered)
}

/**
 * Whether we can leave [groupId]: only an ACTIVE group conversation for which we hold our own member row, and not by a
 * leave another device of ours made ([heard]) before we joined, which was of an earlier membership.
 */
private suspend fun GroupRepositoryImpl.canLeave(groupId: String, heard: HeardAction?): Boolean {
    val conversation = conversationDao.getConversationById(groupId) ?: return false
    if (conversation.type != ConversationType.GROUP.name || conversation.status != ConversationStatus.ACTIVE.name) return false
    val ourRow = groupMemberDao.getSelfMember(groupId) ?: return false
    return heard == null || heard.at >= ourRow.addedAt
}

/** What [rows], every row of [groupId], say about its admin ([GroupAdmin]). */
internal suspend fun GroupRepositoryImpl.groupAdminOf(groupId: String, rows: List<GroupMemberEntity>): GroupAdmin {
    val us = rows.firstOrNull { it.isSelf } ?: return GroupAdmin()
    val recorded = us.adminDid ?: return GroupAdmin()
    if (recorded != us.groupDid) {
        val admin = groupMemberDao.currentDidOf(groupId, recorded)
        return GroupAdmin(isGone = rows.any { it.groupDid == admin && it.leftAt != null })
    }
    val (able, unable) = rows.filter { !it.isSelf && it.leftAt == null }
        .sortedBy { it.addedAt }
        .partition { groupMemberDao.canTakeOver(groupId, us.groupDid, it) }
    return GroupAdmin(
        isUs = true,
        successors = able.map { it.groupDid },
        unable = unable.map { it.groupDid },
        handedToUs = groupMemberDao.wasHandedTo(groupId, us.groupDid),
        onMainDevice = linkedDevices.isMain(),
    )
}

/** Whether our row of [groupId] says that we are its admin, and other members are in it. */
internal suspend fun GroupRepositoryImpl.administersWithOthers(groupId: String): Boolean {
    val us = groupMemberDao.getSelfMember(groupId) ?: return false
    return us.adminDid == us.groupDid && groupMemberDao.getOtherMemberDids(groupId).isNotEmpty()
}

/**
 * Whether [member] can take over [groupId] from us, who speak in it as [ourGroupDid]: they are in it, and a frame of theirs has
 * said that they know us as its admin, which only an app that takes a handover says.
 */
internal suspend fun GroupMemberDao.canTakeOver(groupId: String, ourGroupDid: String, member: GroupMemberEntity): Boolean = !member.isSelf && member.leftAt == null && namesAsAdmin(groupId, member, ourGroupDid)

/** Whether [row] names [ourGroupDid] as the admin, or a DID of ours before it. */
private suspend fun GroupMemberDao.namesAsAdmin(groupId: String, row: GroupMemberEntity, ourGroupDid: String): Boolean = row.adminDid?.let { currentDidOf(groupId, it) } == ourGroupDid

/**
 * Whether [groupId] was handed to us, who speak in it as [ourGroupDid]: we are its admin and did not create it. Only a creator's
 * own row names nobody who added them. What another member's leave says does not come into it.
 */
internal suspend fun GroupMemberDao.wasHandedTo(groupId: String, ourGroupDid: String): Boolean {
    val us = getSelfMember(groupId) ?: return false
    return us.adminDid == ourGroupDid && us.addedByDid != null
}

/**
 * Those of [dids] who are sent a removal of ours again, as the admin of [groupId]: everybody while we are the one who created
 * it. Once it was handed to us, only those who have said that they know us as its admin: an app that takes no handover drops
 * such a frame and shows its owner an empty message, and nothing here is the person's own act.
 */
internal suspend fun GroupMemberDao.takeOurRemovals(groupId: String, ourGroupDid: String, dids: List<String>): List<String> {
    if (!wasHandedTo(groupId, ourGroupDid)) return dids
    return dids.filter { did -> getMember(groupId, did)?.let { canTakeOver(groupId, ourGroupDid, it) } == true }
}

/** Whether our own leave of [groupId] may name [successor]: the person's own, on the main device, by the admin, naming a member who can take over. */
internal suspend fun GroupRepositoryImpl.canHandTo(groupId: String, successor: String, heard: HeardAction?): Boolean {
    if (heard != null || !linkedDevices.isMain()) return false
    val us = groupMemberDao.getSelfMember(groupId) ?: return false
    if (us.adminDid != us.groupDid) return false
    val member = groupMemberDao.getMember(groupId, successor) ?: return false
    return groupMemberDao.canTakeOver(groupId, us.groupDid, member)
}

/** What [applyOwnLeave] committed: the group DID we left from, how many members are owed the leave, and until when frames of it are held. */
internal class OwnLeave(val ourGroupDid: String, val recipients: Int, val otherDids: List<String> = emptyList(), val heldUntil: List<Long> = emptyList())

/**
 * The body of [leaveGroup]'s transaction. The caller holds [withRosterLock].
 *
 * - [canLeave] is asked again here, since it was read outside the transaction.
 * - The members owed the leave are read before their rows go: every current member other than
 *   us. A member who already left has a tombstone and gets nothing.
 * - The roster queue goes with the members it was for, and so do the answers we still owed to
 *   invites into the group and the removals kept for a creator we never learned. Our invites
 *   still waiting for an answer become CANCELLED: an accept that arrives later writes no member
 *   into a group we are no longer in, and its accepter is owed the leave instead
 *   ([recordInviteAccept]).
 * - Every current member row of the group goes, ours included, so routing finds no group for
 *   any of its DIDs and a message still sent to us there is dropped. The tombstones of members
 *   who left before us stay: they still name those members' old messages, which the
 *   participant list no longer does, and keep their DIDs spoken for on this device.
 * - The conversation keeps its participant list: it is what still names the senders of the
 *   old messages and marks ours as our own.
 * - The membership is recorded as ended by our leave, with the group DID we left from, whose
 *   keys are deleted once nothing is owed from it ([deleteKeysOfEndedMemberships]).
 * - A removal we sent as the creator and still owe stays queued: it goes out ahead of the leave.
 * - [eraseMine] marks every row, so that its frame carries `"erase": true` on every retry, and [successor] likewise, for `"admin"`.
 * - A linked device that leaves because its main device left a group the account administers holds its frames
 *   ([AppConstants.Group.LINKED_ADMIN_LEAVE_HOLD_MS]).
 *
 * @return null when the group cannot be left, and nothing was written
 */
internal suspend fun GroupRepositoryImpl.applyOwnLeave(groupId: String, leftAt: Long, eraseMine: Boolean = false, heard: HeardAction? = null, successor: String? = null): OwnLeave? {
    if (!canLeave(groupId, heard)) return null
    val ourGroupDid = groupMemberDao.getOurGroupDid(groupId) ?: return null

    val hold = if (heard != null && !linkedDevices.isMain() && administersWithOthers(groupId)) AppConstants.Group.LINKED_ADMIN_LEAVE_HOLD_MS else 0L
    val recipients = groupMemberDao.getOtherMemberDids(groupId)
    // A group that is moving onto a mailbox has two DIDs: each member is told from the one they know
    val routes = groupMoves.get().leaveRoutes(groupId, ourGroupDid, recipients)
    val rows = recipients.flatMap { recipientDid ->
        (routes[recipientDid] ?: listOf(LeaveRoute(ourGroupDid))).map { route ->
            GroupLeaveOutboxEntity(
                groupId = groupId,
                recipientDid = recipientDid,
                ourGroupDid = route.did,
                queuedAt = leftAt,
                erase = eraseMine,
                notBefore = leftAt + hold + route.delayMs,
                successorDid = successor,
            )
        }
    }
    val otherDids = rows.map { it.ourGroupDid }.filter { it != ourGroupDid }.distinct()
    // A refusal still queued from a DID we leave from is not owed any more
    for (did in listOf(ourGroupDid) + otherDids) groupLeaveOutboxDao.dropQueuedBefore(did, Long.MAX_VALUE)
    if (rows.isNotEmpty()) groupLeaveOutboxDao.enqueue(rows)

    for (did in listOf(ourGroupDid) + otherDids) recordEndedMembership(groupId, did, GroupMemberLeftReason.LEFT, leftAt)
    groupRosterOutboxDao.clearGroup(groupId)
    groupInviteAnswerOutboxDao.clearGroup(groupId)
    groupPendingRemovalDao.clearGroup(groupId)
    groupPendingFrameDao.clearGroup(groupId)
    groupInviteDao.cancelPendingInvitesForGroup(groupId)
    groupMemberDao.deleteCurrentMembersForGroup(groupId)
    conversationDao.updateStatus(groupId, ConversationStatus.CLOSED.name)
    val heldUntil = rows.map { it.notBefore }.filter { it > leftAt }.distinct()
    return OwnLeave(ourGroupDid = ourGroupDid, recipients = recipients.size, otherDids = otherDids, heldUntil = heldUntil)
}
