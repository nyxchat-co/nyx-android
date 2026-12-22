package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import javax.inject.Inject

/**
 * Use case for rejecting an incoming group invite.
 */
class RejectGroupInviteUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    suspend operator fun invoke(inviteId: String): Result<Unit> {
        if (inviteId.isBlank()) {
            return Result.failure(IllegalArgumentException("Invite ID cannot be empty"))
        }
        return groupRepository.rejectIncomingInvite(inviteId)
    }
}
