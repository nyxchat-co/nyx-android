package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.devices.AccountDeleteNotice
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.transfer.WipeNotice
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Deletes the account: the mediator first, then this phone.
 *
 * On the main device of an account with linked devices, `sync account-delete` goes to each of them first ([AccountDeleteNotice]); a
 * device that is offline runs it when it next connects. The device DIDs and the link DIDs of this install are named to the mediator
 * with the rest.
 *
 * Once the mediator is reached and before the first page, each group this account administers goes to its next admin
 * ([HandOverGroupsUseCase]). That has [HAND_OVER_WAIT_MS] and never keeps the delete from going on.
 *
 * The mediator is told the receive DIDs in pages of [PAGE_SIZE] (`account-close`; the mediator keeps
 * no list of an account's DIDs, so the phone names them): the DIDs of the unexpired invites, of the
 * direct conversations, of the groups and of the groups left whose keys are still here, once each, none of a mailbox. The `last` page also ends
 * the account's queue, registrations and slots, and the mediator then ends the socket. The close is
 * marked as expected BEFORE that page goes out, and advertising stops before the first page, so no
 * reconnect or readvertise pass can bind a DID again behind a page. A page is sent up to [TRIES] times under a fresh id,
 * each try after the first on a socket brought up again.
 *
 * The phone is wiped ([RetireDeviceUseCase], with a note for Welcome only where the caller has one) only after the `last` page
 * was ACKed, or on [eraseOnly]. Maximum-level mailboxes and whistle accounts are not closed, as that
 * would tie them to the account: they expire on the mediator by themselves. Peers are not told, but
 * for the members of a group that is handed over, and no marker of the delete is kept anywhere.
 */
class DeleteAccountUseCase @Inject constructor(
    private val invites: InviteRepository,
    private val routing: MediatorRoutingRepository,
    private val mailboxDids: MailboxDids,
    private val channel: AccountCloseChannel,
    private val retire: RetireDeviceUseCase,
    private val handOver: HandOverGroupsUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val devices: DeviceReceiveDids = DeviceReceiveDids.None,
    private val otherDevices: AccountDeleteNotice = AccountDeleteNotice.None,
) {
    enum class Outcome {
        Deleted,
        Failed,

        /** [Failed], after a group that is not hidden was already handed over: we are out of it. */
        FailedHandedOver,

        /** The mediator deleted the account but this phone could not be wiped: only [eraseOnly] is left. */
        WipeFailed,
    }

    /** Whether a delete hands groups over, so that the screen says what is true. */
    suspend fun handsOverGroups(): Boolean = handOver.applies()

    /** The groups a delete would find this account administering, for the screen that asks before it. */
    suspend fun adminGroups(): List<AdminGroup> = handOver.plan()

    /** The delete. On [Outcome.Failed] and [Outcome.FailedHandedOver] nothing was wiped and the caller may run it again or [eraseOnly]. */
    suspend operator fun invoke(notice: WipeNotice? = null): Outcome = scope.async { run(notice) }.await()

    /** Wipes this phone with no call to the mediator, for a person who cannot or will not reach it. */
    suspend fun eraseOnly(notice: WipeNotice? = null) {
        retire(notice)
    }

    private suspend fun run(notice: WipeNotice?): Outcome {
        // No advertise may bind a DID again once its page was ACKed, so none goes out from here on, the connect's own pass included
        channel.stopAdvertising(true)
        var deleted = false
        try {
            val outcome = close(notice)
            deleted = outcome == Outcome.Deleted || outcome == Outcome.WipeFailed
            return outcome
        } finally {
            if (!deleted) channel.stopAdvertising(false)
        }
    }

    private suspend fun close(notice: WipeNotice?): Outcome {
        val pages = try {
            // Read before the connect: its readvertise pass sweeps expired invites, and a swept record names no DID any more
            val dids = receiveDids()
            if (!channel.connect()) return Outcome.Failed
            // The other devices of the account close their own accounts too: they are told before this one's goes
            otherDevices.send()
            pagesOf(dids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Receive DIDs not read: ${e.javaClass.simpleName}")
            return Outcome.Failed
        }
        val tried = handOverGroups()
        for (page in pages.dropLast(1)) {
            if (!sendWithRetries(page, last = false)) return failedAfter(tried)
        }
        // From here nothing may stop half way: a cancelled caller must not leave a closed account on a live phone
        return withContext(NonCancellable) {
            if (!sendWithRetries(pages.last(), last = true)) return@withContext failedAfter(tried)
            try {
                retire(notice)
                Outcome.Deleted
            } catch (e: Exception) {
                // The account is gone from the mediator: only this phone is left to erase
                Logger.w(TAG, "Wipe failed after the delete: ${e.javaClass.simpleName}")
                Outcome.WipeFailed
            }
        }
    }

    /**
     * In a job of its own, since a leave that has begun is not stopped by a cancel: after [HAND_OVER_WAIT_MS] the delete goes on
     * whether or not it is done, and no further group is left.
     *
     * @return the groups it set out to leave that the screen lists, none of them hidden
     */
    private suspend fun handOverGroups(): List<AdminGroup> {
        var listed = emptyList<AdminGroup>()
        val leaving = scope.launch {
            try {
                val planned = handOver.plan()
                listed = planned.filter { it.successor != null && !it.hidden }
                handOver(planned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Groups not handed over: ${e.javaClass.simpleName}")
            }
        }
        withTimeoutOrNull(HAND_OVER_WAIT_MS) { leaving.join() }
        leaving.cancel()
        return listed
    }

    private suspend fun failedAfter(tried: List<AdminGroup>): Outcome = if (handOver.anyLeft(tried)) Outcome.FailedHandedOver else Outcome.Failed

    /**
     * The DIDs of the sources, deduped in order, with the empty and the mailbox ones out: the live invites, the
     * conversations and groups, those of groups left whose keys remain, and the two that can still be bound with no row to receive on: a
     * PENDING direct row that aged out and an expired invite not yet swept. The mediator skips a DID
     * that is not bound to this account.
     */
    private suspend fun receiveDids(): List<String> {
        val all = invites.pendingInviteDidsStrict() + devices.speakingAs(routing.conversationReceiveDids() + routing.endedGroupReceiveDids()) +
            routing.agedOutPendingDids() + invites.expiredInviteDidsStrict() + devices.linkDids()
        return mailboxDids.withoutMailboxes(all.filter { it.isNotBlank() }).distinct()
    }

    /** At least one page: with no DIDs the `last` page goes alone. */
    private fun pagesOf(dids: List<String>): List<List<String>> = dids.chunked(PAGE_SIZE).ifEmpty { listOf(emptyList()) }

    /**
     * Sends a page up to [TRIES] times. A try that failed may have lost the socket, so the next one
     * brings it up again first. The close is expected only while the `last` page is out: a lost
     * `last` page takes the mark back so the socket can come up again for the next try.
     */
    private suspend fun sendWithRetries(dids: List<String>, last: Boolean): Boolean {
        repeat(TRIES) { attempt ->
            if (attempt > 0 && !channel.connect()) return false
            if (last) channel.expectClose(true)
            if (channel.sendPage(dids, last)) return true
            if (last) channel.expectClose(false)
        }
        return false
    }

    companion object {
        const val PAGE_SIZE = 64
        const val TRIES = 3
        const val HAND_OVER_WAIT_MS = 10_000L
        private const val TAG = "DeleteAccount"
    }
}
