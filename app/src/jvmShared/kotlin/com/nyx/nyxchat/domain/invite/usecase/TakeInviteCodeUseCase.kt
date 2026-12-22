package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import javax.inject.Inject

/**
 * Takes the invite a one-time code names, with [claim], from our own fresh DID [via]. Nothing is sent to the code's
 * owner here; the caller sends the INVITE when this answers [CodeTake.Taken]. The caller keeps [claim] and [via] to
 * resume a take that did not answer, and withdraws [via] when it gives up.
 */
class TakeInviteCodeUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {
    suspend operator fun invoke(code: ByteArray, via: String, claim: ByteArray): CodeTake = inviteRepository.takeInviteCode(code, via, claim)

    /** [did], a receive DID that came to nothing, is advertised closed and, as a mailbox, closed on the mediator. */
    suspend fun withdraw(did: String) = inviteRepository.withdrawInviteDid(did)
}
