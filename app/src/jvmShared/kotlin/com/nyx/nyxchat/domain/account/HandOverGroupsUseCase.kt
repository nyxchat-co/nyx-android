package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * A group this account administers with others in it, as an account delete finds it. [successor] is the member who takes it over,
 * the longest standing of those who can, and null where nobody can: the group is then left with no admin.
 */
data class AdminGroup(val groupId: String, val name: String, val successor: String?, val successorName: String?, val hidden: Boolean) {
    // Names and DIDs are what this app keeps out of logs
    override fun toString(): String = "AdminGroup"
}

/**
 * The groups that go to a next admin when the account is deleted (`docs/protocols/groups.md`, "Handing the group over"): on the
 * main device below Maximum, each group we administer where a member can take over is left naming them, as by hand. Nobody else
 * is told of the delete. A group on a mailbox stays as it is: its frames, just before the account closes, would tie the two.
 */
class HandOverGroupsUseCase @Inject constructor(
    private val messages: MessageRepository,
    private val groups: GroupRepository,
    private val mailboxDids: MailboxDids,
    private val spacing: ChatSpacing,
    private val devices: LinkedDevices,
    private val moves: GroupMoveLeave,
) {
    /** The groups [invoke] has left, for [anyLeft]: a lock can close the database under a delete, and it no longer says so. */
    private val left = ConcurrentHashMap.newKeySet<String>()

    /** Whether a delete of this account hands groups over: on the main device below Maximum. */
    suspend fun applies(): Boolean = !spacing.isMaximum && devices.isMain()

    /** The groups we administer with others in them, hidden ones included; none where a delete hands nothing over. */
    suspend fun plan(): List<AdminGroup> {
        if (!applies()) return emptyList()
        return messages.getConversationsIncludingHidden().first()
            .filter { it.type == ConversationType.GROUP && it.status == ConversationStatus.ACTIVE }
            .mapNotNull { group ->
                val admin = groups.observeGroupAdmin(group.id).first()
                if (!admin.leavesOthers) return@mapNotNull null
                val ours = group.ourDid()
                val successor = admin.successors.firstOrNull()?.takeIf { maySpeak(group.id, ours) }
                val name = successor?.let { did -> groups.getGroupMembers(group.id).first().firstOrNull { it.groupDid == did }?.shownName }
                AdminGroup(group.id, group.name.orEmpty(), successor, name, group.isHidden)
            }
    }

    /**
     * Leaves each of [planned] that has a successor, naming them, and returns once every leave frame that is due now has been
     * handed to the socket, those of an earlier try included: a group that was left is not planned again. It waits for as long
     * as that takes: the caller bounds it, and no further group is left once it has cancelled. Each group is looked at again
     * right before a frame of it goes (see [maySpeak]).
     */
    suspend operator fun invoke(planned: List<AdminGroup>) {
        if (!applies()) return
        for (group in planned) {
            val successor = group.successor ?: continue
            if (!maySpeak(group.groupId, messages.getConversationsIncludingHidden().first().firstOrNull { it.id == group.groupId }?.ourDid())) continue
            // A leave that has begun is finished whatever becomes of the caller, so a cancel is looked at between two
            currentCoroutineContext().ensureActive()
            if (groups.leaveGroup(group.groupId, successor = successor).isSuccess) left += group.groupId
        }
        var owed = groups.getGroupsWithPendingLeave()
        while (true) {
            owed = owed.filter { id -> groups.getPendingLeaveDids(id).all { maySpeak(id, it) } && stillOwes(groups.resendPendingLeave(id)) }
            if (owed.isEmpty()) return
            delay(RESEND_MS)
        }
    }

    /** Whether any of [planned] has been left: we are its admin no more. */
    suspend fun anyLeft(planned: List<AdminGroup>): Boolean = planned.any { it.groupId in left } || planned.any { readsAsLeft(it.groupId) }

    /** False where it cannot be read. */
    private suspend fun readsAsLeft(groupId: String): Boolean = try {
        groups.observeGroupAdmin(groupId).firstOrNull()?.isUs == false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "A group was not read: ${e.javaClass.simpleName}")
        false
    }

    /**
     * Whether a frame of [groupId] may go from [ourDid] at a delete: not from a mailbox, not while the group is on its way to or
     * from one, and not from a DID we do not know. The account is closed right after, which would tie the DIDs to each other.
     */
    private suspend fun maySpeak(groupId: String, ourDid: String?): Boolean = ourDid != null && !mailboxDids.isMailbox(ourDid) && moves.ownMoveEnds(groupId).isEmpty()

    private fun Conversation.ourDid(): String? = participants.firstOrNull { it.isCurrentUser }?.userId

    /** Whether frames that are due now are still queued: those held for later are not waited for. */
    private fun stillOwes(result: Result<GroupFanOutResult>): Boolean = result.getOrNull()?.let { it.queued > it.held } ?: true

    private companion object {
        const val TAG = "HandOverGroups"
        const val RESEND_MS = 500L
    }
}
