package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import javax.inject.Inject

/**
 * Use case for sending a group invite to a contact.
 *
 * The invite is sent via the existing pairwise channel with the contact.
 * A nonce is generated for validating the accept response. With no connection to the mediator it
 * fails at once with [GroupFailure.SocketNotConnected], before a nonce is spent.
 */
class SendGroupInviteUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val requireConnection: RequireConnectionUseCase,
) {
    suspend operator fun invoke(
        groupId: String,
        contactPairwiseDid: String,
        contactName: String,
    ): Result<GroupInvite> {
        if (groupId.isBlank()) {
            return Result.failure(IllegalArgumentException("Group ID cannot be empty"))
        }
        if (contactPairwiseDid.isBlank()) {
            return Result.failure(IllegalArgumentException("Contact DID cannot be empty"))
        }
        if (!requireConnection()) return Result.failure(GroupFailure.SocketNotConnected())
        return groupRepository.sendGroupInvite(groupId, contactPairwiseDid, contactName)
    }
}
