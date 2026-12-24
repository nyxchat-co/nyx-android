package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject

/**
 * Removes a member from a group we created (`docs/protocols/groups.md`, "Leaving and removal"): the member's row becomes a
 * tombstone, and every member, the removed one included, is told through the remove outbox.
 *
 * Only the group's creator may remove a member; the repository refuses anyone else, and a member
 * who is not current. Success means the removal is recorded on this device. The `group-remove`
 * frames that did not go out at once are replayed by [RetryPendingGroupFramesUseCase] on the next
 * authenticated connection, so the caller has nothing to wait for.
 */
class RemoveGroupMemberUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
) {
    suspend operator fun invoke(groupId: String, memberGroupDid: String): Result<Unit> {
        if (groupId.isBlank() || memberGroupDid.isBlank()) {
            return Result.failure(IllegalArgumentException("Group ID and member cannot be empty"))
        }
        return groupRepository.removeMember(groupId, memberGroupDid).onSuccess { sync.get().memberRemoved(groupId, memberGroupDid) }.map { }
    }
}
