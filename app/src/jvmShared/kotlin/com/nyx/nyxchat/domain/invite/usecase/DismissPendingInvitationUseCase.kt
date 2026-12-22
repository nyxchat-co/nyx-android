package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import javax.inject.Inject

/**
 * Use case for the user's "ignore" on a connection invitation: the stored invitation is removed,
 * so it is not offered again. Nothing goes back on the wire. Declining a request made with a one-time word code
 * also ends that code: it answers no one else, and no frame tells the requester (a decline looks like no answer).
 */
class DismissPendingInvitationUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {
    suspend operator fun invoke(invitation: ConnectionInvitation) {
        if (invitation.fromCode) inviteRepository.declineCodeRequest(invitation.inviteId)
        inviteRepository.removePendingInvitation(invitation.inviteId, invitation.senderDid)
    }
}
