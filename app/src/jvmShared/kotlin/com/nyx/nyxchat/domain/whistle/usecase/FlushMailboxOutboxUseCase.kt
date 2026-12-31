package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.whistle.MailboxOutbox
import javax.inject.Inject

/** The replay of a connection's outbox for one mailbox, in the order the main connection has it. */
class FlushMailboxOutboxUseCase @Inject constructor(
    private val accepts: ResumeUnconfirmedInviteAcceptsUseCase,
    private val groupFrames: RetryPendingGroupFramesUseCase,
    private val controlFrames: FlushControlOutboxUseCase,
) : MailboxOutbox {
    override suspend fun flush(did: String, queuedBy: Long, reports: Boolean) {
        accepts.fromMailbox(did)
        groupFrames.fromMailbox(did)
        controlFrames.fromMailbox(did, queuedBy, reports)
    }

    override suspend fun sessionArrived(ourDid: String, peerDid: String) {
        groupFrames.sessionArrived(ourDid)
        controlFrames.sessionOnMailbox(ourDid to peerDid)
    }
}
