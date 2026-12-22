package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing pending incoming group invites.
 */
class GetPendingGroupInvitesUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(): Flow<List<IncomingGroupInvite>> = groupRepository.getPendingIncomingInvites()
}
