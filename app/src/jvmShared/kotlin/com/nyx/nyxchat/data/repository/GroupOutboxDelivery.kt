package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// The sending side of the group outboxes (invite answers, removals, leaves and rosters), run
// under the repository's rosterLock.

/** Works through [groupId]'s invite answer outbox under [rosterLock]; [takes] says which group DIDs of ours may write now. */
internal suspend fun GroupRepositoryImpl.deliverInviteAnswers(groupId: String, takes: suspend (String) -> Boolean = { true }): Result<GroupFanOutResult> = try {
    withRosterLock { Result.success(deliverQueuedInviteAnswers(groupId, takes)) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
    Logger.e(GROUP_FLOW_TAG, "Invite answer delivery failed: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * Sends every answer still queued for [groupId]. The caller holds [rosterLock].
 *
 * - An answer is owed only while the group is ACTIVE for us under the group DID it was queued
 *   from, and only to an inviter who is still a current member: the group's whole queue goes
 *   when it is not ours any more, and a row unsent when either of the other two changed.
 * - Each answer carries the invite's nonce, the name our member row holds now and the queued
 *   `invitee`, under a fresh message id; a second answer to the same invite finds it no longer
 *   PENDING on the inviter's side and changes nothing there.
 * - A row is removed only after its frame has been ACKed by the mediator. A failed pack or a
 *   refused frame keeps it queued; a connection lost mid-pass keeps the rest.
 */
internal suspend fun GroupRepositoryImpl.deliverQueuedInviteAnswers(groupId: String, takes: suspend (String) -> Boolean): GroupFanOutResult {
    val queued = groupInviteAnswerOutboxDao.getQueued(groupId).filter { takes(it.ourGroupDid) }
    if (queued.isEmpty()) {
        return GroupFanOutResult(sent = 0, queued = 0)
    }

    val ourRow = groupMemberDao.getSelfMember(groupId)
    val active = conversationDao.getConversationById(groupId)?.status == ConversationStatus.ACTIVE.name
    if (ourRow == null || !active) {
        val dropped = groupInviteAnswerOutboxDao.clearGroup(groupId)
        Logger.i(GROUP_FLOW_TAG, "Dropped $dropped queued invite answer(s) for a group that is no longer active for us")
        return GroupFanOutResult(sent = 0, queued = 0)
    }

    val pending = queued.filter { row ->
        val inviter = groupMemberDao.getMember(groupId, row.inviterGroupDid)
        val owed = row.ourGroupDid == ourRow.groupDid && inviter != null && !inviter.isSelf && inviter.leftAt == null
        if (!owed) groupInviteAnswerOutboxDao.remove(groupId, row.nonce)
        owed
    }
    if (pending.isEmpty()) {
        return GroupFanOutResult(sent = 0, queued = 0)
    }

    if (!webSocketRepository.canSendFrom(ourRow.groupDid)) {
        Logger.w(GROUP_FLOW_TAG, "Socket not connected; ${pending.size} invite answer(s) stay queued")
        return GroupFanOutResult(sent = 0, queued = pending.size)
    }

    var sent = 0
    for (row in pending) {
        val envelope = inviteAcceptEnvelope(
            fromGroupDid = row.ourGroupDid,
            inviterGroupDid = row.inviterGroupDid,
            groupId = groupId,
            nonce = row.nonce,
            ourName = ourRow.displayName,
            ourPairwiseDid = row.ourPairwiseDid,
        )
        // Packed through NaviaManager for the reason deliverQueuedRoster gives
        val packed = try {
            naviaManager.packRouted(
                message = envelope,
                from = row.ourGroupDid,
                to = row.inviterGroupDid,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(GROUP_FLOW_TAG, "Failed to pack an invite answer: ${e.javaClass.simpleName}")
            continue
        }

        try {
            webSocketRepository.sendPaid(packed, row.ourGroupDid, row.inviterGroupDid, pay)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(GROUP_FLOW_TAG, "Socket refused an invite answer: ${e.javaClass.simpleName}")
            if (!webSocketRepository.canSendFrom(row.ourGroupDid)) break
            continue
        }

        copyToDevices(envelope, row.ourGroupDid, row.inviterGroupDid)
        groupInviteAnswerOutboxDao.remove(groupId, row.nonce)
        sent++
    }

    if (sent < pending.size) {
        Logger.w(GROUP_FLOW_TAG, "Invite answers reached $sent of ${pending.size} inviter(s)")
    }
    return GroupFanOutResult(sent = sent, queued = pending.size - sent)
}

/**
 * Writes a group frame from [from] to [to]. When the mediator asks for a mark on [to], it is paid for once, as a group
 * message pays, and the same frame goes again: a refused forward was not published. With no token the refusal is thrown.
 * [queued] are the others the same delivery is owed to: they are marked in that one request, as the mediator takes few
 * requests a minute and no token for a DID that has its mark.
 */
internal suspend fun WebSocketRepository.sendPaid(frame: RoutedFrame, from: String, to: String, pay: PayFunding, queued: Collection<String> = emptyList()) {
    try {
        sendRouted(frame)
    } catch (e: MediatorNackedException) {
        if (e.code != NackCode.PAYMENT_REQUIRED || to !in pay.fund(listOf(to) + queued, MarkKind.IN, from, group = true).funded) throw e
        sendRouted(frame)
    }
}

/**
 * Sends `group-invite-accept` for [invite] from [fromGroupDid] to the inviter's group DID,
 * with the invite's nonce, [ourName] and, as `invitee`, [ourPairwiseDid]: our DID in the chat
 * the invite came over, which the inviter links to [fromGroupDid] only when it is the DID they
 * invited. No `invitee` when [ourPairwiseDid] is null. Group DID to group DID.
 *
 * @return success once the mediator ACKed the frame, or when it was written and no answer came
 *   ([SendUnconfirmedException]); failure when packing fails or the socket is not connected. A
 *   socket that refuses the frame or a NACK throws.
 */
internal suspend fun GroupRepositoryImpl.sendInviteAccept(
    fromGroupDid: String,
    invite: IncomingGroupInvite,
    ourName: String,
    ourPairwiseDid: String?,
): Result<Unit> {
    val acceptMessage = inviteAcceptEnvelope(
        fromGroupDid = fromGroupDid,
        inviterGroupDid = invite.inviterGroupDid,
        groupId = invite.groupId,
        nonce = invite.nonce,
        ourName = ourName,
        ourPairwiseDid = ourPairwiseDid,
    )

    Logger.d(GROUP_FLOW_TAG, "Accept message built")

    // The accept is the first message of the Olm session: the pre-key message from our new group DID
    val inviterBundle = invite.bundle ?: return Result.failure(GroupFailure.InviteBundleRefused())
    if (naviaRepository.startRatchetSession(fromGroupDid, invite.inviterGroupDid, inviterBundle) !is com.nyx.nyxchat.domain.model.Result.Success) {
        return Result.failure(GroupFailure.InviteBundleRefused())
    }

    val packResult = naviaRepository.packRouted(
        message = acceptMessage,
        senderDID = fromGroupDid,
        recipientDID = invite.inviterGroupDid,
    )

    return when (packResult) {
        is com.nyx.nyxchat.domain.model.Result.Success -> {
            if (!webSocketRepository.canSendFrom(fromGroupDid)) {
                return Result.failure(GroupFailure.SocketNotConnected())
            }
            try {
                webSocketRepository.sendPaid(packResult.data, fromGroupDid, invite.inviterGroupDid, pay)
            } catch (e: SendUnconfirmedException) {
                // Written, and the answer did not come: the inviter may already have the accept
                // and list this DID, so it is kept and the join goes on. If the accept never
                // arrived, the inviter's roster never lists us, as for any lost accept.
                Logger.w(GROUP_FLOW_TAG, "The invite accept was not confirmed - the join goes on: ${e.javaClass.simpleName}")
            }
            copyToDevices(acceptMessage, fromGroupDid, invite.inviterGroupDid)
            Result.success(Unit)
        }
        // By type only, and without the Navia error as its cause: Navia's text can quote DIDs
        is com.nyx.nyxchat.domain.model.Result.Error -> Result.failure(GroupFailure.AcceptPackFailed(packResult.exception.javaClass.simpleName))
        else -> Result.failure(GroupFailure.UnexpectedResult())
    }
}

/**
 * The `group-invite-accept` envelope from [fromGroupDid] to [inviterGroupDid]: the invite's
 * group and nonce, [ourName] and, as `invitee`, [ourPairwiseDid] when there is one. Each call
 * mints a fresh message id.
 */
internal fun GroupRepositoryImpl.inviteAcceptEnvelope(
    fromGroupDid: String,
    inviterGroupDid: String,
    groupId: String,
    nonce: String,
    ourName: String,
    ourPairwiseDid: String?,
): String = JSONObject().apply {
    put("id", UUID.randomUUID().toString())
    put("type", DidCommTypes.GROUP_INVITE_ACCEPT)
    put("from", fromGroupDid)
    put("to", JSONArray().put(inviterGroupDid))
    put(
        "body",
        JSONObject().apply {
            put("group_id", groupId)
            put("nonce", nonce)
            put("name", ourName)
            ourPairwiseDid?.let { put("invitee", it) }
        },
    )
}.toString()

/** Works through [groupId]'s remove outbox under [rosterLock]. */
internal suspend fun GroupRepositoryImpl.deliverRemove(groupId: String, takes: suspend (String) -> Boolean = { true }): Result<GroupFanOutResult> = try {
    withRosterLock { Result.success(deliverQueuedRemove(groupId, takes)) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
    Logger.e(GROUP_FLOW_TAG, "Remove delivery failed: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * Sends `group-remove` to every member still queued for [groupId]. The caller holds
 * [rosterLock].
 *
 * As [deliverQueuedLeave] does: one envelope per removed member and group DID of ours, under a
 * fresh message id, addressed to every member it is still owed to, and a row removed only once
 * its frame has been ACKed by the mediator. A second removal at a member who already applied
 * one changes nothing there. A row a [GroupCatchUp] queued for later waits for its time, and one whose
 * recipient is no longer a member goes unsent, unless it is the removed member's own.
 */
internal suspend fun GroupRepositoryImpl.deliverQueuedRemove(groupId: String, takes: suspend (String) -> Boolean): GroupFanOutResult {
    val now = System.currentTimeMillis()
    val (departed, pending) = groupRemoveOutboxDao.getQueued(groupId)
        .filter { takes(it.ourGroupDid) }
        .filterNot { GroupCatchUp.isForLater(it.queuedAt, now) }
        .partition { it.recipientDid != it.removedDid && groupMemberDao.getMember(groupId, it.recipientDid)?.leftAt != null }
    departed.forEach { groupRemoveOutboxDao.remove(groupId, it.removedDid, it.recipientDid) }
    if (pending.isEmpty()) {
        return GroupFanOutResult(sent = 0, queued = 0)
    }

    if (pending.none { webSocketRepository.canSendFrom(it.ourGroupDid) }) {
        Logger.w(GROUP_FLOW_TAG, "Socket not connected; removal stays queued for ${pending.size} member(s)")
        return GroupFanOutResult(sent = 0, queued = pending.size)
    }

    var sent = 0
    deliveries@ for ((key, rows) in pending.groupBy { it.ourGroupDid to it.removedDid }) {
        val (ourGroupDid, removedDid) = key
        val envelope = removeEnvelope(
            groupId = groupId,
            ourGroupDid = ourGroupDid,
            removedDid = removedDid,
            recipientDids = rows.map { it.recipientDid },
            left = groupMemberDao.getMember(groupId, groupMemberDao.currentDidOf(groupId, removedDid))?.leftReason == GroupMemberLeftReason.LEFT.name,
        )
        // The removed member is told last: a phone that takes its removal as it arrives answers everybody at once, and its
        // leave must not overtake the removal on the way to another member
        for (row in rows.sortedBy { it.recipientDid == removedDid }) {
            // Packed through NaviaManager for the reason deliverQueuedRoster gives
            val packed = try {
                naviaManager.packRouted(
                    message = envelope,
                    from = ourGroupDid,
                    to = row.recipientDid,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(GROUP_FLOW_TAG, "Failed to pack a group removal: ${e.javaClass.simpleName}")
                continue
            }

            try {
                webSocketRepository.sendPaid(packed, ourGroupDid, row.recipientDid, pay, rows.map { it.recipientDid })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(GROUP_FLOW_TAG, "Socket refused a group removal: ${e.javaClass.simpleName}")
                if (!webSocketRepository.canSendFrom(ourGroupDid)) break@deliveries
                continue
            }

            copyToDevices(envelope, ourGroupDid, row.recipientDid)
            groupRemoveOutboxDao.remove(groupId, removedDid, row.recipientDid)
            // The removed member has been told: nothing more is sent it, so its session and its mark go
            if (row.recipientDid == removedDid) {
                naviaRepository.ratchetPeersRemoved(ourGroupDid, listOf(removedDid) + devices.linkedOf(removedDid))
                pay.forget(listOf(removedDid))
            }
            sent++
        }
    }

    if (sent < pending.size) {
        Logger.w(GROUP_FLOW_TAG, "Removal reached $sent of ${pending.size} queued member(s)")
    }
    return GroupFanOutResult(sent = sent, queued = pending.size - sent)
}

/**
 * The `group-remove` envelope from [ourGroupDid], naming the group and the member removed, or, with
 * [left], a member who left, for one who may have missed the leave. Each call mints a fresh message id.
 */
internal fun GroupRepositoryImpl.removeEnvelope(
    groupId: String,
    ourGroupDid: String,
    removedDid: String,
    recipientDids: List<String>,
    left: Boolean = false,
): String = JSONObject().apply {
    put("id", UUID.randomUUID().toString())
    put("type", DidCommTypes.GROUP_REMOVE)
    put("from", ourGroupDid)
    put("to", JSONArray(recipientDids))
    put(
        "body",
        JSONObject().apply {
            put("group_id", groupId)
            put("did", removedDid)
            if (left) put("left", true)
        },
    )
}.toString()

/** Works through [groupId]'s leave outbox under [rosterLock]. */
internal suspend fun GroupRepositoryImpl.deliverLeave(groupId: String, takes: suspend (String) -> Boolean = { true }): Result<GroupFanOutResult> = try {
    withRosterLock { Result.success(deliverQueuedLeave(groupId, takes)) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
    Logger.e(GROUP_FLOW_TAG, "Leave delivery failed: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * Sends `group-leave` to every member still queued for [groupId]. The caller holds [rosterLock].
 *
 * - Each row carries the group DID we left from, which is what the frame is sent from: our
 *   member row is gone. One envelope per such DID per delivery, addressed to every member it
 *   is still owed to, under a fresh message id; a second leave at a member who already
 *   applied one changes nothing there.
 * - A row is removed only after its frame has been ACKed by the mediator. A failed pack or a
 *   refused frame keeps that recipient queued; a connection lost mid-pass keeps the rest.
 *
 * "Sent" means the mediator ACKed the frame, as for the roster. The receiver does not confirm a leave.
 *
 * Only the members owed the leave when our membership ended share an envelope: their rows were queued at
 * the moment recorded for it. Every other row answers an accept and goes in an envelope that names its
 * recipient alone, so that somebody who never was a member learns of none. A row from a DID whose
 * membership has not ended answers one we refused: we are still in the group under that DID, which is not
 * given up, and the frame is a `group-refused`. Any other came after the end, and is a leave.
 */
internal suspend fun GroupRepositoryImpl.deliverQueuedLeave(groupId: String, takes: suspend (String) -> Boolean): GroupFanOutResult {
    val all = groupLeaveOutboxDao.getQueued(groupId).filter { takes(it.ourGroupDid) }
    val now = System.currentTimeMillis()
    // A leave of a moving group's second DID waits minutes behind the first, so the two never leave together
    val pending = all.filter { it.notBefore <= now }
    val held = all.size - pending.size
    if (pending.isEmpty()) {
        return GroupFanOutResult(sent = 0, queued = held, held = held)
    }

    if (pending.none { webSocketRepository.canSendFrom(it.ourGroupDid) }) {
        Logger.w(GROUP_FLOW_TAG, "Socket not connected; leave stays queued for ${pending.size} member(s)")
        return GroupFanOutResult(sent = 0, queued = pending.size)
    }

    val left = groupMemberDao.getSelfMember(groupId) == null
    val endedAt = pending.map { it.ourGroupDid }.distinct().associateWith { endedGroupMembershipDao.endedAt(it) }
    val (members, others) = pending.partition { it.queuedAt == endedAt[it.ourGroupDid] }
    var sent = 0
    // One envelope per DID of ours, per erase flag and per next admin named: a recipient owed both a plain leave and an
    // erasing one gets each, and the receiver applies the leave once. The next admin is told first
    val successorFirst = members.sortedByDescending { it.recipientDid == it.successorDid }
    deliveries@ for (rows in successorFirst.groupBy { Triple(it.ourGroupDid, it.erase, it.successorDid) }.values + others.map { listOf(it) }) {
        val ourGroupDid = rows.first().ourGroupDid
        val erase = rows.first().erase
        val envelope = leaveEnvelope(
            groupId = groupId,
            ourGroupDid = ourGroupDid,
            recipientDids = rows.map { it.recipientDid },
            erase = erase,
            type = if (endedAt[ourGroupDid] == null) DidCommTypes.GROUP_REFUSED else DidCommTypes.GROUP_LEAVE,
            successor = rows.first().successorDid,
        )
        for (row in rows) {
            // Packed through NaviaManager for the reason deliverQueuedRoster gives: a cancelled
            // sweep must not read as a pack failure.
            val packed = try {
                naviaManager.packRouted(
                    message = envelope,
                    from = ourGroupDid,
                    to = row.recipientDid,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(GROUP_FLOW_TAG, "Failed to pack a group leave: ${e.javaClass.simpleName}")
                continue
            }

            try {
                webSocketRepository.sendPaid(packed, ourGroupDid, row.recipientDid, pay, rows.map { it.recipientDid })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(GROUP_FLOW_TAG, "Socket refused a group leave: ${e.javaClass.simpleName}")
                // A dropped connection fails every recipient after this one for the same
                // reason, so they stay queued for the next connection.
                if (!webSocketRepository.canSendFrom(ourGroupDid)) break@deliveries
                continue
            }

            copyToDevices(envelope, ourGroupDid, row.recipientDid)
            groupLeaveOutboxDao.remove(groupId, ourGroupDid, row.recipientDid)
            // Out of the group: a mark this frame was paid with is not to be renewed
            if (left) pay.forget(listOf(row.recipientDid))
            sent++
        }
    }

    if (sent < all.size) {
        Logger.w(GROUP_FLOW_TAG, "Leave reached $sent of ${all.size} queued frame(s)")
    } else {
        // Everyone has the leave: the group's mailbox, if it had one, has nothing left to carry
        endedAt.filterValues { it != null }.keys.forEach { withContext(NonCancellable) { receiveDids.discard(it) } }
    }
    return GroupFanOutResult(sent = sent, queued = all.size - sent, held = held)
}

/**
 * The `group-leave` or `group-refused` envelope ([type]) from [ourGroupDid], naming the group and, with
 * [erase], asking the members to delete the messages we sent to it; a leave of the admin names the
 * [successor]. Each call mints a fresh message id.
 */
internal fun GroupRepositoryImpl.leaveEnvelope(
    groupId: String,
    ourGroupDid: String,
    recipientDids: List<String>,
    erase: Boolean = false,
    type: String = DidCommTypes.GROUP_LEAVE,
    successor: String? = null,
): String = JSONObject().apply {
    put("id", UUID.randomUUID().toString())
    put("type", type)
    put("from", ourGroupDid)
    put("to", JSONArray(recipientDids))
    put(
        "body",
        JSONObject().apply {
            put("group_id", groupId)
            if (erase) put("erase", true)
            if (successor != null && type == DidCommTypes.GROUP_LEAVE) put("admin", successor)
        },
    )
}.toString()

/**
 * Works through [groupId]'s roster outbox under [rosterLock].
 *
 * A group without our own member row (the conversation was deleted) keeps no queue: its rows
 * are dropped and [whenNotMember] decides what the caller reports.
 */
internal suspend fun GroupRepositoryImpl.deliverRoster(
    groupId: String,
    takes: suspend (String) -> Boolean = { true },
    whenNotMember: () -> Result<GroupFanOutResult>,
): Result<GroupFanOutResult> = try {
    val delivered = withRosterLock {
        val ourGroupDid = groupMemberDao.getOurGroupDid(groupId)
        if (ourGroupDid == null) {
            val dropped = groupRosterOutboxDao.clearGroup(groupId)
            if (dropped > 0) {
                Logger.i(GROUP_FLOW_TAG, "Dropped $dropped queued roster frame(s) for a group we are no longer in")
            }
            whenNotMember()
        } else if (!takes(ourGroupDid)) {
            Result.success(GroupFanOutResult(sent = 0, queued = 0))
        } else {
            Result.success(deliverQueuedRoster(groupId, ourGroupDid))
        }
    }
    if (delivered.getOrNull()?.sent.let { it != null && it > 0 }) sync.get().flushChat(groupId)
    delivered
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
    Logger.e(GROUP_FLOW_TAG, "Roster delivery failed: ${e.javaClass.simpleName}")
    Result.failure(e)
}

/**
 * Queues the roster for every other member of [groupId].
 *
 * The caller holds [rosterLock] and runs this inside the transaction that changed the
 * membership, so the member row and the roster obligation commit together.
 */
internal suspend fun GroupRepositoryImpl.queueRoster(groupId: String, queuedAt: Long) {
    val recipients = groupMemberDao.getOtherMemberDids(groupId)
    if (recipients.isEmpty()) return

    groupRosterOutboxDao.enqueue(
        recipients.map { recipientDid ->
            GroupRosterOutboxEntity(groupId = groupId, recipientDid = recipientDid, queuedAt = queuedAt)
        },
    )
}

/**
 * Sends the group's current roster to every member still queued for it. The caller holds
 * [rosterLock].
 *
 * - The roster is built from the member table now, not from the moment the row was queued,
 *   so a recipient who waited through several accepts gets one roster naming everybody.
 * - Every delivery carries a fresh message id. Receivers dedupe on `id`, so a newer roster
 *   under an id they already processed would be dropped as a duplicate.
 * - A queued recipient who is no longer a member leaves the queue unsent.
 * - A row a [GroupCatchUp] queued for later waits for its time.
 * - A row is removed only after its frame has been ACKed by the mediator. A failed pack or a
 *   refused frame keeps that recipient queued; a connection lost mid-pass keeps the rest.
 *
 * "Sent" means the mediator ACKed the frame, the same meaning a chat message's SENT has. A NACK
 * or no answer keeps the recipient queued, and the receiver does not confirm the roster.
 */
internal suspend fun GroupRepositoryImpl.deliverQueuedRoster(groupId: String, ourGroupDid: String): GroupFanOutResult {
    val members = groupMemberDao.getMembersForGroupSnapshot(groupId)
    val otherMemberDids = members.filterNot { it.isSelf }.map { it.groupDid }

    val stillMembers = otherMemberDids.toHashSet()
    val now = System.currentTimeMillis()
    val forLater = groupRosterOutboxDao.getAllQueued()
        .filter { it.groupId == groupId && GroupCatchUp.isForLater(it.queuedAt, now) }
        .mapTo(HashSet()) { it.recipientDid }
    val (pending, departed) = groupRosterOutboxDao.getQueuedRecipients(groupId)
        .filterNot { it in forLater }
        .partition { it in stillMembers }
    departed.forEach { groupRosterOutboxDao.remove(groupId, it) }

    if (pending.isEmpty()) {
        return GroupFanOutResult(sent = 0, queued = 0)
    }

    if (!webSocketRepository.canSendFrom(ourGroupDid)) {
        Logger.w(GROUP_FLOW_TAG, "Socket not connected; roster stays queued for ${pending.size} member(s)")
        return GroupFanOutResult(sent = 0, queued = pending.size)
    }

    val envelope = rosterEnvelope(
        groupId = groupId,
        ourGroupDid = ourGroupDid,
        members = members,
        recipientDids = otherMemberDids,
        creatorDid = groupMemberDao.getAdminDid(groupId),
    )

    var sent = 0
    for (recipientDid in pending) {
        // Packed through NaviaManager rather than NaviaRepository: the repository folds every
        // exception, cancellation included, into Result.Error, and a cancelled sweep would
        // then read as a pack failure and cost the group its retry budget.
        val packed = try {
            naviaManager.packRouted(
                message = envelope,
                from = ourGroupDid,
                to = recipientDid,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(GROUP_FLOW_TAG, "Failed to pack a member list: ${e.javaClass.simpleName}")
            continue
        }

        try {
            webSocketRepository.sendPaid(packed, ourGroupDid, recipientDid, pay, pending)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(GROUP_FLOW_TAG, "Socket refused a member list: ${e.javaClass.simpleName}")
            // A dropped connection fails every recipient after this one for the same reason,
            // so they stay queued for the next connection instead of being tried here.
            if (!webSocketRepository.canSendFrom(ourGroupDid)) break
            continue
        }

        copyToDevices(envelope, ourGroupDid, recipientDid)
        // Queued before the first row goes: a pass that is cut off after it would owe the linked devices nothing
        if (sent == 0) sync.get().rosterSent(groupId, envelope)
        groupRosterOutboxDao.remove(groupId, recipientDid)
        sent++
    }

    if (sent < pending.size) {
        Logger.w(GROUP_FLOW_TAG, "Roster reached $sent of ${pending.size} queued member(s)")
    }
    return GroupFanOutResult(sent = sent, queued = pending.size - sent)
}

/**
 * The `group-members` envelope: every member's name and group DID, addressed to every other
 * member, the group's creator marked `"admin": true` when we know who it is (`docs/protocols/groups.md`,
 * E4.1b). Each call mints a fresh message id.
 */
internal fun GroupRepositoryImpl.rosterEnvelope(
    groupId: String,
    ourGroupDid: String,
    members: List<GroupMemberEntity>,
    recipientDids: List<String>,
    creatorDid: String?,
): String {
    val membersArray = JSONArray()
    for (member in members) {
        membersArray.put(
            JSONObject().apply {
                put("name", member.displayName)
                put("did", member.groupDid)
                if (member.groupDid == creatorDid) put("admin", true)
            },
        )
    }

    return JSONObject().apply {
        put("id", UUID.randomUUID().toString())
        put("type", DidCommTypes.GROUP_MEMBERS)
        put("from", ourGroupDid)
        put("to", JSONArray(recipientDids))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put("members", membersArray)
            },
        )
    }.toString()
}
