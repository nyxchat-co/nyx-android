package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the main socket has a reason to be up. A mailbox has its own socket, so once a device
 * holds mailboxes the main one is needed only while some DID is bound to it: an invite still
 * waiting for its scan, our DID on a conversation or group that can still receive, or an old DID
 * that a mailbox replaces and that is not yet closed on the mediator. A device
 * with no mailbox keeps the main socket always, as it did before the mode existed. It is also
 * wanted while a push unregister is owed, since only a main-socket connection carries it.
 *
 * A linked device receives on the DIDs it minted under our roots, so the roots are mapped to those first ([DeviceReceiveDids.speakingAs]).
 *
 * At Maximum a DID that has only waited, for the other side or for our answer, for 26 hours counts only
 * while something [hold]s the demand: it is no reason to keep the main socket beside the mailboxes. An accept
 * that is recorded and not confirmed is no such DID, though its chat is PENDING too.
 *
 * A source that cannot be read counts as demand: the main socket is never dropped on a guess.
 */
@Singleton
class MainSocketDemand @Inject constructor(
    private val invites: InviteRepository,
    private val routing: MediatorRoutingRepository,
    private val mailboxDids: MailboxDids,
    private val push: PushRegistrationRepository,
    private val deviceDids: DeviceReceiveDids = DeviceReceiveDids.None,
    private val maxAnonymity: MaxAnonymityMode,
) {
    private val holds = AtomicInteger()

    /** Counts the DIDs that only wait as well until its [release]: for the daily main connection, or an answer that is going out. */
    fun hold() {
        holds.incrementAndGet()
    }

    fun release() {
        holds.decrementAndGet()
    }

    suspend operator fun invoke(): Boolean = isWanted(countWaiting = holds.get() > 0)

    suspend fun isWanted(countWaiting: Boolean): Boolean = try {
        val pending = invites.pendingInviteDids()
        !mailboxDids.hasAny() ||
            push.isUnregisterOwed() ||
            mailboxDids.anyRebinding() ||
            mailboxDids.withoutMailboxes(deviceDids.speakingAs(routing.conversationReceiveDids()) + pending - waiting(countWaiting, pending)).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The main-bound receive DIDs could not be read (${e.javaClass.simpleName})")
        true
    }

    private suspend fun waiting(counted: Boolean, pending: List<String>): Set<String> = if (counted || !maxAnonymity.isOn()) {
        emptySet()
    } else {
        deviceDids.speakingAs(routing.waitingReceiveDids(AppConstants.Invite.INVITE_KEY_TTL_MS) - pending.toSet()).toSet() + invites.waitingInviteDids()
    }

    private companion object {
        const val TAG = "MainSocketDemand"
    }
}
