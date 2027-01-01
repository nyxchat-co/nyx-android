package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.entity.GroupInviteAnswerOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.GroupMapper
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import java.util.UUID

// How GroupRepositoryImpl stores an invite it was sent, answers it and joins the group.

private fun IncomingGroupInviteEntity.waitsForUser(): Boolean = status == GroupInviteStatus.PENDING.name || status == GroupInviteStatus.REVIVED.name

/**
 * Whether the same invite arriving again goes through the checks once more. One the user ignored
 * (REJECTED) is taken back as REVIVED, once: ignoring that ends it as IGNORED, which stays dropped
 * so a modified sender cannot keep asking. One that still waits is settled when we have joined the
 * group since.
 */
private fun IncomingGroupInviteEntity.isOpenToResend(): Boolean = status == GroupInviteStatus.REJECTED.name || waitsForUser()

internal suspend fun GroupRepositoryImpl.keepIncomingInvite(invite: IncomingGroupInvite): Result<Unit> {
    return try {
        val existing = groupInviteDao.findIncomingInvite(invite.nonce, invite.groupId)
        if (existing != null && !existing.isOpenToResend()) {
            Logger.d(GROUP_FLOW_TAG, "Incoming invite already exists, skipping")
            return Result.success(Unit)
        }

        // A group invite only ever travels over a pairwise channel we already established.
        // Without a DIRECT conversation behind the sender this is a stranger, and storing it
        // would put their chosen group name and display name straight into a full-screen
        // modal on the user's device.
        val directConversation = findDirectConversation(invite.inviterPairwiseDid)
        if (directConversation == null) {
            Logger.w(
                GROUP_FLOW_TAG,
                "Ignoring a group invite from a DID we have no chat with",
            )
            return Result.success(Unit)
        }

        // Accepting would write the inviter's group DID into this group, so an invite naming a
        // DID that is already spoken for is dropped before it reaches the modal.
        if (isInviterGroupDidUnusable(invite)) {
            Logger.w(GROUP_FLOW_TAG, "Ignoring a group invite: the inviter's group DID is already in use on this device")
            return Result.success(Unit)
        }

        // Prefer the name we already know the inviter by over the one they put in the body:
        // the local DIRECT conversation is the name the user recognises, and it is not
        // attacker-controlled. A hidden chat gives no name to anything outside it.
        val knownName = if (directConversation.isHidden) null else directConversation.peerName(invite.inviterPairwiseDid)
        val resolved = invite.copy(
            inviterName = knownName?.takeIf { it.isNotBlank() } ?: invite.inviterName,
        )
        // Our DID in the chat the invite came over: the DID an invite meant for us names
        val ourPairwiseDid = directConversation.participants.firstOrNull { it.isCurrentUser }?.userId

        when (transaction { storeResolvedInvite(resolved, ourPairwiseDid) }) {
            StoredInvite.Duplicate -> Logger.d(GROUP_FLOW_TAG, "Incoming invite already exists, skipping")
            StoredInvite.Pending -> Logger.i(GROUP_FLOW_TAG, "Stored incoming group invite")
            StoredInvite.RefusedRejoin -> Logger.w(
                GROUP_FLOW_TAG,
                "Stored a group invite as rejected: the group's creator removed us, and only the creator may invite us back",
            )
            StoredInvite.AcceptedUnanswered -> Logger.i(
                GROUP_FLOW_TAG,
                "Stored an invite to a group we are already in as accepted; its inviter is not a member we know, or it is not addressed to us",
            )
            StoredInvite.AnswerQueued -> {
                Logger.i(GROUP_FLOW_TAG, "Stored an invite to a group we are already in as accepted; answering it")
                answerFromOurMembership(resolved.groupId)
            }
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to store incoming invite: ${e.javaClass.simpleName}")
        Result.failure(e)
    }
}

/** What [storeResolvedInvite] wrote, and whether the inviter is owed our answer. */
internal sealed interface StoredInvite {
    /** The same invite was stored in the meantime; nothing was written. */
    data object Duplicate : StoredInvite

    /** We are not in the group: the invite waits for the user in the modal. */
    data object Pending : StoredInvite

    /**
     * We are not in the group, its creator removed us, and the invite is not the creator's own:
     * it is stored as REJECTED and never reaches the modal ([isRejoinRefused]).
     */
    data object RefusedRejoin : StoredInvite

    /**
     * We are in the group, and the invite's group DID is not a current member we know, or the
     * invite is not addressed to our pairwise DID.
     */
    data object AcceptedUnanswered : StoredInvite

    /**
     * We are in the group, the inviter is a current member, and the invite is addressed to our
     * DID in the chat it came over: the answer is queued in the invite answer outbox.
     */
    data object AnswerQueued : StoredInvite
}

/**
 * The write half of [storeIncomingInvite], run in one transaction so the membership the
 * outcome rests on is read where the invite is written.
 *
 * Two people can invite the same person to the same group (Bob and Carol both invite David).
 * Once we have our own member row there is nothing left to accept, so the invite is stored as
 * accepted: it never reaches the modal, no group DID is minted, and the group is not written
 * again. The row still names the inviter, which lets the picker show them as already in the
 * group. The inviter is owed an answer (`docs/protocols/groups.md`, "Creating and joining") only when the invite's group DID
 * is a current member of the group other than us: the answer carries our group DID, and an
 * inviter the group does not list could be anybody who knows the group id. The invite also has
 * to be addressed to [ourPairwiseDid], our DID in the chat it came over. Nothing else in the
 * body says whom the invite was for, so a contact could otherwise relay us an invite a member
 * sent to them, and our answer would settle that invite in the member's name for them.
 *
 * The answer owed is queued here, in the transaction that stores the invite, so it cannot be
 * lost between the commit and the send: the frame that brought the invite is processed once.
 *
 * Without our own member row, the invite waits for the user, unless the group's creator
 * removed us and the invite is not the creator's own ([isRejoinRefused]): that one is stored
 * as REJECTED.
 */
private suspend fun GroupRepositoryImpl.storeResolvedInvite(invite: IncomingGroupInvite, ourPairwiseDid: String?): StoredInvite {
    val existing = groupInviteDao.findIncomingInvite(invite.nonce, invite.groupId)
    if (existing != null && !existing.isOpenToResend()) return StoredInvite.Duplicate

    val self = groupMemberDao.getSelfMember(invite.groupId)
    if (self == null) {
        // Stored all the same, so a repeat of the frame is a duplicate, but never offered
        val refused = isRejoinRefused(invite)
        // A waiting invite stays as it is; an ignored one, sent again by its inviter, takes its row
        // back and shows once more
        if (existing != null && (refused || existing.waitsForUser())) return StoredInvite.Duplicate
        groupInviteDao.insertIncomingInvite(
            GroupMapper.toIncomingEntity(
                invite = invite,
                id = existing?.id ?: UUID.randomUUID().toString(),
                status = when {
                    refused -> GroupInviteStatus.REJECTED.name
                    existing != null -> GroupInviteStatus.REVIVED.name
                    else -> GroupInviteStatus.PENDING.name
                },
            ),
        )
        return if (refused) StoredInvite.RefusedRejoin else StoredInvite.Pending
    }
    // An invite still waiting in the modal, sent again after we joined through somebody else, is
    // settled now and answered like a first one, so its inviter learns we are a member
    if (existing != null && !existing.waitsForUser()) return StoredInvite.Duplicate

    groupInviteDao.insertIncomingInvite(
        GroupMapper.toIncomingEntity(
            invite = invite,
            id = existing?.id ?: UUID.randomUUID().toString(),
            status = GroupInviteStatus.ACCEPTED.name,
        ),
    )
    val inviter = groupMemberDao.getMember(invite.groupId, invite.inviterGroupDid)
    val inviterIsCurrentMember = inviter != null && !inviter.isSelf && inviter.leftAt == null
    val addressedToUs = ourPairwiseDid != null && invite.inviteePairwiseDid == ourPairwiseDid
    if (!inviterIsCurrentMember || !addressedToUs) return StoredInvite.AcceptedUnanswered

    groupInviteAnswerOutboxDao.enqueue(
        GroupInviteAnswerOutboxEntity(
            groupId = invite.groupId,
            nonce = invite.nonce,
            inviterGroupDid = invite.inviterGroupDid,
            ourGroupDid = self.groupDid,
            ourPairwiseDid = ourPairwiseDid,
            queuedAt = invite.receivedAt,
        ),
    )
    return StoredInvite.AnswerQueued
}

/**
 * Answers an invite to a group we are already in (`docs/protocols/groups.md`, "Creating and joining"), right after the
 * transaction that queued the answer: `group-invite-accept` from the group DID we already hold
 * there, naming the pairwise DID the invite was addressed to, the frame a normal accept sends.
 * The inviter then marks their invite accepted and learns which of the group's DIDs the contact
 * they invited is. Whatever does not go out now stays queued for the reconnect sweep.
 */
private suspend fun GroupRepositoryImpl.answerFromOurMembership(groupId: String) {
    // The invite arrived in another chat: a held group mailbox is not written for it
    deliverInviteAnswers(groupId) { !mailboxes.holds(it) }
        .onSuccess { fanOut ->
            if (fanOut.isComplete) {
                Logger.i(GROUP_FLOW_TAG, "Answered an invite to a group we are already in from our group DID there")
            } else {
                Logger.w(GROUP_FLOW_TAG, "Could not answer an invite to a group we are already in yet; the answer stays queued")
            }
        }
}

internal suspend fun GroupRepositoryImpl.joinFromInvite(
    inviteId: String,
    ourDisplayName: String,
): Result<String> {
    return try {
        Logger.i(GROUP_FLOW_TAG, "Accepting a group invite")

        val inviteEntity = groupInviteDao.getIncomingInviteById(inviteId)
            ?: return Result.failure(GroupFailure.InviteNotFound())

        val invite = GroupMapper.toIncomingDomainModel(inviteEntity)

        // Two people can invite the same person to the same group (Bob and Carol both invite
        // David). Running the accept again would generate a second group DID and re-insert
        // the conversation — and because `insertConversation` is REPLACE and messages cascade
        // on conversation delete, that silently wipes the group's entire history. Treat the
        // duplicate as already handled. storeIncomingInvite stores an invite that arrives
        // once we are in the group as accepted; this covers one that was still pending when
        // we joined, or was stored before that check.
        val existingMembership = groupMemberDao.getSelfMember(invite.groupId)
        if (existingMembership != null) {
            Logger.i(GROUP_FLOW_TAG, "Already a member of this group; marking duplicate invite handled")
            groupInviteDao.updateIncomingInviteStatus(inviteId, "ACCEPTED")
            return Result.success(invite.groupId)
        }

        // Only the group's creator may bring us back into a group the creator removed us
        // from. The same check storeIncomingInvite makes, for an invite that was already
        // PENDING when the removal arrived. Refused before a group DID is minted, and marked
        // REJECTED so the modal does not offer it again.
        if (isRejoinRefused(invite)) {
            groupInviteDao.updateIncomingInviteStatus(inviteId, "REJECTED")
            Logger.w(GROUP_FLOW_TAG, "Refusing a group invite: the group's creator removed us, and only the creator may invite us back")
            return Result.failure(GroupFailure.RejoinRefused())
        }

        // The same check storeIncomingInvite makes, for invites stored before it did. Refused
        // before a group DID is minted, advertised or announced to the inviter.
        if (isInviterGroupDidUnusable(invite)) {
            rejectUnusableInvite(inviteId)
            return refusedForUnusableInviterDid()
        }

        // Generate our group DID for this group, with the same mediator origin as createGroup
        val mediatorEndpoint = mediatorOrigin.origin
            ?: return Result.failure(IllegalStateException("Mediator origin is not configured"))
        val ourGroupDid = receiveDids.create(mediatorEndpoint, listOf(BuildConfig.FIXED_MEDIATOR_DID))
        Logger.d(GROUP_FLOW_TAG, "Generated our group DID")

        // Until the join commits, nothing on this device holds the DID, while the AUTH below
        // can leave it registered with the mediator. Every exit before the commit (a failed
        // AUTH or send, the refusal inside the transaction, a throw or a cancellation)
        // withdraws it, as a leave withdraws its DID.
        var joined = false
        try {
            // Send AUTH for this DID
            val authResult = sendAuthForDid(ourGroupDid)
            if (authResult.isFailure) {
                return Result.failure(authResult.exceptionOrNull() ?: GroupFailure.AuthFailed())
            }

            // Send group-invite-accept from our new group DID to the inviter's, naming our
            // DID in the chat the invite came over
            sendInviteAccept(
                fromGroupDid = ourGroupDid,
                invite = invite,
                ourName = ourDisplayName,
                ourPairwiseDid = findOurPairwiseDid(invite.inviterPairwiseDid),
            ).onFailure {
                // The bundle is the invite's own, so every retry fails the same way: the invite
                // leaves the pending list, as for an unusable inviter DID.
                if (it is GroupFailure.InviteBundleRefused) rejectUnusableInvite(inviteId)
                return Result.failure(it)
            }

            val joinedAt = System.currentTimeMillis()

            joined = transaction {
                // Checked again where the inviter's group DID is written. The mediator can
                // take up to 30 s (AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS) to ACK our new
                // DID, and a roster applied in the meantime can give the inviter's DID to
                // another group. The refusal ends like the one above: nothing but the
                // REJECTED status is written. The accept has already gone out, so the inviter
                // lists us in a group this device never joins.
                if (isInviterGroupDidUnusable(invite)) {
                    rejectUnusableInvite(inviteId)
                    return@transaction false
                }

                groupInviteDao.updateIncomingInviteStatus(inviteId, "ACCEPTED")

                // Add ourselves to the group, with the creator the invite names: the only DID
                // a removal is accepted from (`docs/protocols/groups.md`, "Leaving and removal")
                groupMemberDao.insertMember(
                    GroupMemberEntity(
                        groupId = invite.groupId,
                        groupDid = ourGroupDid,
                        displayName = ourDisplayName,
                        isSelf = true,
                        addedAt = joinedAt,
                        addedByDid = invite.inviterGroupDid,
                        adminDid = invite.adminDid?.takeIf { it.isNotBlank() },
                    ),
                )

                // Add inviter as a member (we know them)
                groupMemberDao.insertMember(
                    GroupMemberEntity(
                        groupId = invite.groupId,
                        groupDid = invite.inviterGroupDid,
                        displayName = invite.inviterName,
                        isSelf = false,
                        addedAt = joinedAt,
                        addedByDid = null,
                    ),
                )

                // Name the conversation after the group, not the inviter. The rest of the
                // roster arrives in the group-members broadcast the inviter sends once they
                // process this accept; until then the conversation holds the two members we
                // already know about.
                createGroupConversation(
                    groupId = invite.groupId,
                    groupName = invite.groupName.ifBlank { invite.inviterName },
                    timer = invite.timer,
                )
                // A group we left kept its conversation, CLOSED, with its history. Joining it
                // again under the new group DID opens that same conversation again.
                val reopened = conversationDao.updateStatusIfMatches(
                    conversationId = invite.groupId,
                    expectedStatus = ConversationStatus.CLOSED.name,
                    newStatus = ConversationStatus.ACTIVE.name,
                ) > 0
                if (reopened) fileOurOldMessagesUnder(invite.groupId, ourGroupDid)
                // Who left the group while we were out of it may have named the admin after the one the invite names
                resolveAdmin(invite.groupId, joinedAt)
                sync.get().joined(invite.groupId)
                updateConversationParticipants(invite.groupId)
                true
            }
        } finally {
            if (!joined) withdrawUnusedGroupDid(ourGroupDid)
        }
        if (!joined) return refusedForUnusableInviterDid()
        receiveDids.bind(ourGroupDid, invite.groupId)
        sync.get().chatMade()

        Logger.i(GROUP_FLOW_TAG, "Group invite accepted successfully")
        Result.success(invite.groupId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(GROUP_FLOW_TAG, "Failed to accept group invite: ${e.javaClass.simpleName}")
        Result.failure(e)
    }
}

/**
 * Marks an incoming invite REJECTED because its inviter's group DID cannot be written into the
 * group ([isInviterGroupDidUnusable]).
 *
 * A retry finds the DID still in use, and the invite modal keeps offering every PENDING invite,
 * so an invite left PENDING would fail the same way every time the user tapped accept. REJECTED
 * is the status a user's own "no" leaves, and it takes the invite out of the pending list.
 */
private suspend fun GroupRepositoryImpl.rejectUnusableInvite(inviteId: String) {
    groupInviteDao.updateIncomingInviteStatus(inviteId, "REJECTED")
}

private fun GroupRepositoryImpl.refusedForUnusableInviterDid(): Result<String> {
    Logger.w(GROUP_FLOW_TAG, "Refusing a group invite: the inviter's group DID is already in use on this device")
    return Result.failure(GroupFailure.InviterDidInUse())
}

/**
 * Whether an invite's group DID cannot be written into its group: it is the inviter's own
 * pairwise DID, or it is spoken for elsewhere ([isDidClaimedElsewhere]).
 */
private suspend fun GroupRepositoryImpl.isInviterGroupDidUnusable(invite: IncomingGroupInvite): Boolean {
    if (invite.inviterGroupDid == invite.inviterPairwiseDid) return true
    return isDidClaimedElsewhere(invite.inviterGroupDid, invite.groupId)
}

/**
 * Whether [invite] would bring us back into a group whose creator removed us, and is not the
 * creator's own (`docs/protocols/groups.md`): only the creator may undo its removal. An
 * inviter tells only the contacts it can tie to the removal apart, so the rule is enforced here,
 * on the device that was removed.
 *
 * The group counts as removed from while its most recent ended membership is the creator's
 * removal of us ([EndedGroupMembershipDao.wereWeRemovedFrom]); after a later leave of our own,
 * anybody may invite us again. The creator's own invite names its inviter as the creator
 * ([IncomingGroupInvite.adminDid] equal to its group DID). Our rows of the group went with the
 * removal, the creator's among them, so that word of the invite is all there is to go on: an
 * honest member's invite names somebody else, or nobody, and is refused, while a client that
 * names itself is not stopped here.
 */
private suspend fun GroupRepositoryImpl.isRejoinRefused(invite: IncomingGroupInvite): Boolean {
    if (!endedGroupMembershipDao.wereWeRemovedFrom(invite.groupId)) return false
    return invite.adminDid != invite.inviterGroupDid
}
