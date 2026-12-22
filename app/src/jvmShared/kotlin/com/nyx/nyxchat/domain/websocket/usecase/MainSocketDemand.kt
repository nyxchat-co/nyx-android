package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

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
 * A source that cannot be read counts as demand: the main socket is never dropped on a guess.
 */
class MainSocketDemand @Inject constructor(
    private val invites: InviteRepository,
    private val routing: MediatorRoutingRepository,
    private val mailboxDids: MailboxDids,
    private val push: PushRegistrationRepository,
    private val deviceDids: DeviceReceiveDids = DeviceReceiveDids.None,
) {
    suspend operator fun invoke(): Boolean = try {
        !mailboxDids.hasAny() ||
            push.isUnregisterOwed() ||
            mailboxDids.anyRebinding() ||
            mailboxDids.withoutMailboxes(deviceDids.speakingAs(routing.conversationReceiveDids()) + invites.pendingInviteDids()).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The main-bound receive DIDs could not be read (${e.javaClass.simpleName})")
        true
    }

    private companion object {
        const val TAG = "MainSocketDemand"
    }
}
