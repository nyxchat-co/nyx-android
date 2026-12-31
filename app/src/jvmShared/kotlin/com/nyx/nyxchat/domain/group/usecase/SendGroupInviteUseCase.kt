package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

/**
 * Use case for sending a group invite to a contact.
 *
 * The invite is sent via the existing pairwise channel with the contact.
 * A nonce is generated for validating the accept response. With no connection to the mediator it
 * fails at once with [GroupFailure.SocketNotConnected], before a nonce is spent.
 *
 * On a linked device the main device sends it: the answer comes to the root, and only the device that made the invite's key can open it.
 * At Maximum it is refused there before anything is sent: the request on the link pair and the invite on the contact's mailbox right after
 * it would tie the two for the mediator.
 */
class SendGroupInviteUseCase @Inject constructor(
    private val groupRepository: GroupRepository,
    private val requireConnection: RequireConnectionUseCase,
    private val roots: RootAccess,
    private val maximum: MaxAnonymityMode,
) {
    /**
     * Stores the round [invites], contact DID and name, before the first is sent ([GroupRepository.queueGroupInvites]).
     * A linked device stores nothing: the main device sends its invites.
     */
    suspend fun queue(groupId: String, invites: List<Pair<String, String>>) {
        if (roots.isMain()) groupRepository.queueGroupInvites(groupId, invites)
    }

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
        val linked = !roots.isMain()
        if (linked && maximum.isLevelChosen && maximum.isOn()) return Result.failure(GroupFailure.InviteOnMainDevice())
        if (!requireConnection()) return Result.failure(GroupFailure.SocketNotConnected())
        if (linked) return Result.failure(askMainDevice(groupId, contactPairwiseDid))
        return groupRepository.sendGroupInvite(groupId, contactPairwiseDid, contactName)
    }

    /** Has the main device send the invite; what came of it. */
    private suspend fun askMainDevice(groupId: String, contactPairwiseDid: String): GroupFailure {
        val args = JSONObject().put("group_id", groupId).put("members", JSONArray().put(contactPairwiseDid)).put("at", System.currentTimeMillis())
        return when (val reply = roots.ask(LinkItems.OP_INVITE_GROUP, args)) {
            is RootRequests.Reply.Done -> GroupFailure.DoneOnMainDevice()
            is RootRequests.Reply.Failed -> when (reply.error) {
                RootRequests.ERROR_UNSUPPORTED -> GroupFailure.MainDeviceOutdated()
                RootRequests.ERROR_MAIN_ONLY -> GroupFailure.InviteOnMainDevice()
                RootRequests.ERROR_STALE -> GroupFailure.DeviceClocksDiffer()
                else -> GroupFailure.UnexpectedResult()
            }
            RootRequests.Reply.NoMainDevice, RootRequests.Reply.TimedOut -> GroupFailure.MainDeviceAway()
        }
    }
}
