package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

/**
 * Use case for creating a new group conversation.
 *
 * Creates a group with the current user as the first member
 * and generates a unique group DID for messaging. The DID is registered with the mediator, so with
 * no connection it fails at once with [GroupFailure.SocketNotConnected]. A photo chosen at creation
 * is set as the group picture once the group exists; a photo that cannot be made into one leaves
 * the group created without a picture.
 */
class CreateGroupUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val requireConnection: RequireConnectionUseCase,
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase,
    private val setGroupPicture: SetGroupPictureUseCase,
    private val roots: RootAccess,
) {
    suspend operator fun invoke(groupName: String, pictureUri: String? = null): Result<Conversation> {
        if (groupName.isBlank()) {
            return Result.failure(IllegalArgumentException("Group name cannot be empty"))
        }
        if (!requireConnection()) return Result.failure(GroupFailure.SocketNotConnected())
        // A linked device holds no root key: the main device makes the group, and it comes here by sync
        if (!roots.isMain()) {
            return when (roots.ask(LinkItems.OP_CREATE_GROUP, JSONObject().put("name", groupName.trim()).put("members", JSONArray()))) {
                is RootRequests.Reply.Done -> Result.failure(GroupFailure.DoneOnMainDevice())
                else -> Result.failure(GroupFailure.MainDeviceAway())
            }
        }
        return groupRepository.createGroup(groupName.trim()).onSuccess {
            applyDefaultChatTimer(it.id)
            if (pictureUri != null) setGroupPicture(it.id, pictureUri)
        }
    }
}
