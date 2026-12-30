package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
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
 *
 * A linked device may name the contacts to invite, by their DIDs in our chats with them, and the main device invites them as it
 * makes the group. At Maximum none are sent: the request on the link pair and the invites on the contacts' mailboxes right after it
 * would tie them for the mediator. The main device does not take members of its own here: it invites on the member picker.
 */
class CreateGroupUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val requireConnection: RequireConnectionUseCase,
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase,
    private val setGroupPicture: SetGroupPictureUseCase,
    private val roots: RootAccess,
    private val maximum: MaxAnonymityMode,
) {
    suspend operator fun invoke(groupName: String, pictureUri: String? = null, members: List<String> = emptyList()): Result<Conversation> {
        if (groupName.isBlank()) {
            return Result.failure(IllegalArgumentException("Group name cannot be empty"))
        }
        if (!requireConnection()) return Result.failure(GroupFailure.SocketNotConnected())
        // A linked device holds no root key: the main device makes the group, and it comes here by sync
        if (!roots.isMain()) {
            val invitees = if (maximum.isLevelChosen && maximum.isOn()) emptyList() else members
            val args = JSONObject().put("name", groupName.trim()).put("members", JSONArray(invitees))
            val reply = roots.askOnce(LinkItems.OP_CREATE_GROUP, args)
            return Result.failure(
                when {
                    reply is RootRequests.Reply.Done -> GroupFailure.DoneOnMainDevice()
                    reply is RootRequests.Reply.Failed && reply.error == RootRequests.ERROR_STALE -> GroupFailure.DeviceClocksDiffer()
                    else -> GroupFailure.MainDeviceAway()
                },
            )
        }
        return groupRepository.createGroup(groupName.trim()).onSuccess {
            applyDefaultChatTimer(it.id)
            if (pictureUri != null) setGroupPicture(it.id, pictureUri)
        }
    }
}
