package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import javax.inject.Inject

/**
 * Use case for accepting an incoming group invite.
 *
 * Creates a new group DID for the user, registers it with the mediator,
 * sends the accept message to the inviter, and creates the group
 * conversation locally. With no connection it fails at once with [GroupFailure.SocketNotConnected].
 *
 * The display name shared with the group is resolved internally from the
 * stored user profile. When no profile name is available an empty string is
 * used, and remote peers fall back to rendering the DID tail in the member
 * list rather than a hardcoded placeholder.
 */
class AcceptGroupInviteUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val userRepository: UserRepository,
    private val requireConnection: RequireConnectionUseCase,
    private val roots: RootAccess,
) {
    /**
     * @param inviteId The ID of the incoming invite to accept
     * @return The group conversation id (equal to the protocol `group_id`)
     */
    suspend operator fun invoke(inviteId: String): Result<String> {
        if (inviteId.isBlank()) {
            return Result.failure(IllegalArgumentException("Invite ID cannot be empty"))
        }
        // The accept registers a new group DID with the mediator
        if (!requireConnection()) return Result.failure(GroupFailure.SocketNotConnected())
        // A linked device holds no root key: the main device accepts, and the group comes here by sync
        if (!roots.isMain()) {
            // The row id is this device's own: the group and the inviter are what the main device knows the invite by too. `group_id` is
            // the row id, as a 1.0 main device reads it
            val args = JSONObject().put("group_id", inviteId)
            groupRepository.getIncomingInvite(inviteId)?.let { args.put("group", it.groupId).put("inviter", it.inviterGroupDid) }
            val reply = roots.ask(LinkItems.OP_ACCEPT_GROUP, args)
            return Result.failure(
                when {
                    reply is RootRequests.Reply.Done -> GroupFailure.DoneOnMainDevice()
                    reply is RootRequests.Reply.Failed && reply.error == RootRequests.ERROR_MAIN_ONLY -> GroupFailure.MainDeviceOnly()
                    else -> GroupFailure.MainDeviceAway()
                },
            )
        }
        val ourDisplayName = try {
            userRepository.getCurrentUser()?.displayName.orEmpty().trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A missing name is not worth failing an accept over
            ""
        }
        return groupRepository.acceptIncomingInvite(inviteId, ourDisplayName)
    }
}
