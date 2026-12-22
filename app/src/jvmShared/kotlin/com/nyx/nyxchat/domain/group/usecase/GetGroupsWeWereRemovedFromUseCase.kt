package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing the groups whose creator removed us (`docs/protocols/groups.md`, "Leaving and removal"), so a
 * CLOSED group reads as removed rather than left.
 */
class GetGroupsWeWereRemovedFromUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(): Flow<Set<String>> = groupRepository.getGroupsWeWereRemovedFrom()
}
