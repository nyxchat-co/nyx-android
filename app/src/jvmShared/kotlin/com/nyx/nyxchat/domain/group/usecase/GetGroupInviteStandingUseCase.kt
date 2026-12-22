package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.model.GroupInviteStanding
import com.nyx.nyxchat.domain.repository.GroupRepository
import javax.inject.Inject

/**
 * Where the contacts a group knows stand for an invite to it (`docs/protocols/groups.md`).
 *
 * Lets the invite picker mark who is already in the group, who already has an invite waiting, and
 * who the group's creator removed, so nobody receives the same invite twice and only the creator
 * invites back a member they removed. A member whose membership ended any other way can be invited
 * again.
 */
class GetGroupInviteStandingUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
) {
    /**
     * @param groupId The group to look up
     * @return Where each contact stands; nobody is marked when the group id is blank
     */
    suspend operator fun invoke(groupId: String): GroupInviteStanding {
        if (groupId.isBlank()) return GroupInviteStanding()
        return groupRepository.getInviteStanding(groupId)
    }
}
