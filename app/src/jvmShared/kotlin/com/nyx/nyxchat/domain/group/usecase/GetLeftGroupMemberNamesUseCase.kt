package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for observing the names of the members who left each group, by group ID and then by
 * their group DID, so the chat list can still name the sender of a group's last message after
 * that sender left.
 */
class GetLeftGroupMemberNamesUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(): Flow<Map<String, Map<String, String>>> = groupRepository.getLeftMemberNames()
}
