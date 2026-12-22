package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing the incoming connection invitations the user has not answered yet, which
 * the accept modal shows one at a time after the PIN.
 */
class ObservePendingInvitationsUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {
    operator fun invoke(): Flow<List<ConnectionInvitation>> = inviteRepository.observePendingInvitations()
}
