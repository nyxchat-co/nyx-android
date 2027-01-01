package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
) {
    /** The groups we administer with others in them, hidden ones included; none at Maximum and none on a linked device. */
    suspend fun plan(): List<AdminGroup> {
        if (spacing.isMaximum) return emptyList()
        return messages.getConversationsIncludingHidden().first()
            .filter { it.type == ConversationType.GROUP && it.status == ConversationStatus.ACTIVE }
            .mapNotNull { group ->
                val admin = groups.observeGroupAdmin(group.id).first()
                if (!admin.leavesOthers || !admin.onMainDevice) return@mapNotNull null
                val ours = group.participants.firstOrNull { it.isCurrentUser }?.userId
                val successor = admin.successors.firstOrNull()?.takeUnless { ours != null && mailboxDids.isMailbox(ours) }
                val name = successor?.let { did -> groups.getGroupMembers(group.id).first().firstOrNull { it.groupDid == did }?.shownName }
                AdminGroup(group.id, group.name.orEmpty(), successor, name, group.isHidden)
            }
    }

    /**
     * Leaves each group that has a successor, naming them, and returns once every frame that is due now has been handed to the
     * socket. It waits for as long as that takes: the caller bounds it.
     */
    suspend operator fun invoke() {
        var owed = plan().mapNotNull { group ->
            val successor = group.successor ?: return@mapNotNull null
            group.groupId.takeIf { stillOwes(groups.leaveGroup(group.groupId, successor = successor), whenFailed = false) }
        }
        while (owed.isNotEmpty()) {
            delay(RESEND_MS)
            owed = owed.filter { stillOwes(groups.resendPendingLeave(it), whenFailed = true) }
        }
    }

    /** Whether frames that are due now are still queued: those held for later are not waited for. */
    private fun stillOwes(result: Result<GroupFanOutResult>, whenFailed: Boolean): Boolean = result.getOrNull()?.let { it.queued > it.held } ?: whenFailed

    private companion object {
        const val RESEND_MS = 500L
    }
}
