package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing group members.
 */
class GetGroupMembersUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(groupId: String): Flow<List<GroupMember>> = groupRepository.getGroupMembers(groupId)
}
