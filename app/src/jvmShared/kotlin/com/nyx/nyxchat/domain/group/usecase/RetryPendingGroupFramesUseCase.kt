package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Replays the group control frames queued in Room: the `group-members` roster, then the
 * `group-invite-accept` that answers an invite to a group we are already in (`docs/protocols/groups.md`,
 * E5b), then the `group-remove` we sent as a group's creator (E4.1b), then our own `group-leave`
 * (E4.1a). Last, it deletes the Navia keys of the group DIDs whose membership ended and from which
 * nothing is owed any more.
 *
 * Runs when the socket comes back authenticated, next to the message outbox. First it finishes a
 * leave the app died in ([GroupRepository.finishLeaves]), before the sync items that tell of it go
 * out. Then it walks the groups with a queued roster oldest queue first, each replay sending the
 * group's current roster to every member still waiting for it, then the groups with an invite answer still owed, each replay
 * answering every inviter still waiting, then the groups with a removal still owed, each replay
 * sending it to every member still waiting for it, and then the groups we left whose leave is
 * still owed, the same way. A removal goes before a leave because a member who has applied our
 * leave takes no removal from us.
 *
 * ## Keys of ended memberships
 * Once the queues have had their pass, the keys of every group DID we left from, or were removed
 * from, are deleted when no leave or removal is queued from it any more
 * ([GroupRepository.deleteKeysOfEndedMemberships]). That runs whether or not the connection held:
 * it needs none. It spares the memberships that ended in the last [KEY_DELETION_GRACE_MS], so the
 * one closing advertise each end launches, packed from the DID, has had its whole wait first.
 *
 * ## Budget and stop-early
 * The semantics match [com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase]:
 * - every group gets [MAX_ATTEMPTS_PER_GROUP] automatic replays per process for each of the four
 *   queues, counted apart. A recipient that can never be packed for keeps its group's queue
 *   alive, and the budget keeps that from costing a pass on every reconnect for the life of the
 *   install;
 * - a group whose queue fully drains gets a clean budget;
 * - a connection lost mid-pass stops the pass, leaves included, and charges nobody: every group
 *   left would have failed for that one reason rather than its own. A sweep cancelled mid-group
 *   charges nobody for the same reason.
 *
 * ## Why this is a singleton
 * A flapping connection can ask for a sweep several times in a few seconds. One shared lock turns
 * a second request into a no-op while a sweep is running ([Mutex.tryLock], because a queued
 * duplicate sweep has nothing left to do by the time it gets the lock), and the budget is shared
 * for the same reason.
 */
@Singleton
class RetryPendingGroupFramesUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val webSocketRepository: WebSocketRepository,
    private val catchUps: GroupCatchUpSchedule = GroupCatchUpSchedule.None,
    private val mailboxes: MailboxHold = MailboxHold.None,
) {

    companion object {
        private const val TAG = "GROUP_FLOW"

        /** Automatic replays a single group's queue gets per process before the sweep leaves it alone. */
        const val MAX_ATTEMPTS_PER_GROUP = 5

        /**
         * How long the keys of a group DID outlive the end of its membership at least: twice the
         * wait of an advertise ([AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS]), so the closing
         * advertise launched when the membership ended, which may first wait for another advertise
         * of the same DID, has packed from it by then.
         */
        const val KEY_DELETION_GRACE_MS = 2 * AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS
    }

    /**
     * What one sweep did, over the four queues: a group with a queued roster and a queued leave
     * counts once in each.
     *
     * @property attempted queues that still had budget left and were replayed
     * @property completed how many of those left nobody queued
     * @property skipped queues passed over because they had spent their budget
     */
    data class Summary(
        val attempted: Int,
        val completed: Int,
        val skipped: Int,
    )

    private val sweepLock = Mutex()

    /** groupId -> automatic replays already spent on its roster queue in this process. */
    private val rosterAttempts = ConcurrentHashMap<String, Int>()

    /** groupId -> automatic replays already spent on its invite answer queue in this process. */
    private val answerAttempts = ConcurrentHashMap<String, Int>()

    /** groupId -> automatic replays already spent on its remove queue in this process. */
    private val removeAttempts = ConcurrentHashMap<String, Int>()

    /** groupId -> automatic replays already spent on its leave queue in this process. */
    private val leaveAttempts = ConcurrentHashMap<String, Int>()

    suspend operator fun invoke(): Summary {
        if (!sweepLock.tryLock()) {
            Logger.d(TAG, "Group outbox sweep already in flight - skipping this request")
            return Summary(attempted = 0, completed = 0, skipped = 0)
        }
        return try {
            sweepOrNothing()
        } finally {
            sweepLock.unlock()
        }
    }

    private suspend fun sweepOrNothing(): Summary = try {
        sweep()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.w(TAG, "Group outbox sweep failed: ${e.javaClass.simpleName}")
        Summary(attempted = 0, completed = 0, skipped = 0)
    }

    /**
     * Sweeps when the time of each frame queued for later comes, until cancelled with the connection. Waits for a sweep that is
     * running, which may have read the queues before that time.
     */
    suspend fun sweepWhenDue() {
        coroutineScope {
            catchUps.due().collect { dueAt ->
                // Each waits by itself: a leave held for minutes does not hold back what is due in seconds
                launch {
                    delay(dueAt - System.currentTimeMillis() + 1)
                    sweepLock.withLock { sweepOrNothing() }
                }
            }
        }
    }

    private suspend fun sweep(): Summary {
        groupRepository.finishLeaves()
        groupRepository.settleAdmins()
        val summary = replayQueues()
        // The invites of a round the app was closed in the middle of
        groupRepository.sendQueuedInvites()
        deleteKeysOfEndedMemberships()
        return summary
    }

    private suspend fun replayQueues(): Summary {
        val rosterGroups = groupRepository.getGroupsWithPendingRoster()
        val answerGroups = groupRepository.getGroupsWithPendingInviteAnswer()
        val removeGroups = groupRepository.getGroupsWithPendingRemove()
        val leaveGroups = groupRepository.getGroupsWithPendingLeave()

        // A group whose queue drained since, or went with its conversation, leaves the ledger, so
        // the ledger stays small and a group that queues again much later starts clean.
        rosterAttempts.keys.retainAll(rosterGroups.toHashSet())
        answerAttempts.keys.retainAll(answerGroups.toHashSet())
        removeAttempts.keys.retainAll(removeGroups.toHashSet())
        leaveAttempts.keys.retainAll(leaveGroups.toHashSet())

        if (rosterGroups.isEmpty() && answerGroups.isEmpty() && removeGroups.isEmpty() && leaveGroups.isEmpty()) {
            return Summary(attempted = 0, completed = 0, skipped = 0)
        }

        val tally = Tally()
        val connected = replay(rosterGroups, rosterAttempts, tally) { groupRepository.resendPendingRoster(it) } &&
            replay(answerGroups, answerAttempts, tally) { groupRepository.resendPendingInviteAnswer(it) } &&
            replay(removeGroups, removeAttempts, tally) { groupRepository.resendPendingRemove(it) }
        if (connected) {
            replay(leaveGroups, leaveAttempts, tally) { groupRepository.resendPendingLeave(it) }
        }

        // Counts only: group ids and member DIDs are the metadata this app protects.
        Logger.i(
            TAG,
            "Group outbox sweep: ${tally.completed} of ${tally.attempted} queue(s) fully delivered, " +
                "${tally.skipped} past the retry limit",
        )
        return Summary(attempted = tally.attempted, completed = tally.completed, skipped = tally.skipped)
    }

    /**
     * Deletes the keys of the ended memberships nothing is owed from any more, sparing those that
     * ended in the last [KEY_DELETION_GRACE_MS]. A failure here does not undo the replays: their
     * summary still stands, and the next sweep tries again.
     */
    private suspend fun deleteKeysOfEndedMemberships() {
        val endedBefore = System.currentTimeMillis() - KEY_DELETION_GRACE_MS
        groupRepository.deleteKeysOfEndedMemberships(endedBefore)
            .onFailure { Logger.w(TAG, "Deleting the keys of ended memberships failed: ${it.javaClass.simpleName}") }
    }

    /**
     * Replays once what is owed from the mailbox [did], whose link has just come up, and nothing owed from
     * another DID of ours. It charges no budget: a mailbox link comes up a few times a day.
     */
    /** A session arrived on [ourDid]: a held mailbox sends what its group owes while its link is up, and nothing is dialled. */
    suspend fun sessionArrived(ourDid: String) {
        if (mailboxes.holds(ourDid) && mailboxes.goesNow(ourDid)) fromMailbox(ourDid)
    }

    suspend fun fromMailbox(did: String) {
        groupRepository.finishLeaves(did)
        groupRepository.getGroupsWithPendingRoster().forEach { groupRepository.resendPendingRoster(it, did) }
        groupRepository.getGroupsWithPendingInviteAnswer().forEach { groupRepository.resendPendingInviteAnswer(it, did) }
        groupRepository.getGroupsWithPendingRemove().forEach { groupRepository.resendPendingRemove(it, did) }
        groupRepository.getGroupsWithPendingLeave().forEach { groupRepository.resendPendingLeave(it, did) }
        groupRepository.sendQueuedInvites(did)
    }

    /** The counts of one sweep, over the four queues. */
    private class Tally {
        var attempted = 0
        var completed = 0
        var skipped = 0
    }

    /**
     * Replays one queue of every group in [groups], charging [attempts].
     *
     * @return false when the connection went away mid-pass, which stops the whole sweep
     */
    private suspend fun replay(
        groups: List<String>,
        attempts: ConcurrentHashMap<String, Int>,
        tally: Tally,
        resend: suspend (String) -> Result<GroupFanOutResult>,
    ): Boolean {
        for (groupId in groups) {
            val spent = attempts[groupId] ?: 0
            if (spent >= MAX_ATTEMPTS_PER_GROUP) {
                tally.skipped++
                continue
            }
            attempts[groupId] = spent + 1
            tally.attempted++

            val outcome = try {
                resend(groupId).getOrNull()
            } catch (e: CancellationException) {
                // The connection changed under the sweep; that says nothing about this group.
                attempts.restoreBudget(groupId, spent)
                throw e
            }

            // All that is left waits for its time, which [sweepWhenDue] comes back for: that is no failed attempt
            if (outcome != null && outcome.held > 0 && outcome.queued == outcome.held) {
                attempts.restoreBudget(groupId, spent)
                tally.attempted--
                continue
            }

            if (outcome?.isComplete == true) {
                tally.completed++
                attempts.remove(groupId)
                continue
            }

            if (!webSocketRepository.canSendFrom(null)) {
                // The connection went away underneath this pass. This group and every one after it
                // failed for that reason rather than their own, so the charge is rolled back and
                // the rest wait for the next reconnect.
                attempts.restoreBudget(groupId, spent)
                Logger.i(TAG, "Group outbox sweep stopped early - connection lost mid-pass")
                return false
            }
        }
        return true
    }

    private fun ConcurrentHashMap<String, Int>.restoreBudget(groupId: String, spent: Int) {
        if (spent == 0) {
            remove(groupId)
        } else {
            this[groupId] = spent
        }
    }
}
