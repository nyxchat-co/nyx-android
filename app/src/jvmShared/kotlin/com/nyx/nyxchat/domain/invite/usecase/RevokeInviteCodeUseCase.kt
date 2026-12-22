package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import javax.inject.Inject

/** Revokes the one-time word code shown last, as a refresh does with the code it replaces: its slot is dropped and its DID withdrawn. */
class RevokeInviteCodeUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
) {
    suspend operator fun invoke(): Boolean = inviteRepository.revokeLastShownCode()
}
