package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing every member a group has listed, those who left included, so the chat
 * screen can still name the senders of their old messages.
 */
class GetGroupSendersUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(groupId: String): Flow<List<GroupMember>> = groupRepository.getGroupSenders(groupId)
}
