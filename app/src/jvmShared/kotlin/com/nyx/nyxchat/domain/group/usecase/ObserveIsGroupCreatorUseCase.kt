package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing whether we created a group (`docs/protocols/groups.md`, "Leaving and removal"): only the creator
 * is offered the removal of a member.
 */
class ObserveIsGroupCreatorUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(groupId: String): Flow<Boolean> = groupRepository.observeIsGroupCreator(groupId)
}
