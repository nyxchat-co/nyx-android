package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Who administers a group (`docs/protocols/groups.md`, "Handing the group over"): only the admin is offered the removal of a
 * member and the group's name and picture, and what the admin's leave asks depends on who can take over.
 */
class ObserveGroupAdminUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    operator fun invoke(groupId: String): Flow<GroupAdmin> = groupRepository.observeGroupAdmin(groupId)
}
