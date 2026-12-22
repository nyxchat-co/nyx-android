package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException

/** [sendToDevices] for a group frame of this repository. */
internal suspend fun GroupRepositoryImpl.copyToDevices(envelope: String, from: String, root: String) = sendToDevices(devices, naviaManager, webSocketRepository, pay, envelope, from, root) { device -> controlOutbox.get().oweCopy(conversationOf(from) ?: return@sendToDevices, device, envelope) }

/** The chat our DID [did] speaks in: the group it is a group DID of, or the direct chat it is the pairwise DID of. */
private suspend fun GroupRepositoryImpl.conversationOf(did: String): String? = groupMemberDao.findAllRowsByGroupDid(did).firstOrNull { it.isSelf }?.groupId ?: conversationDao.findAnyConversationCandidates(did).firstOrNull()?.id

/**
 * Sends [envelope] from [from] to each linked device of [root], right after its copy to [root] went (protocol 2.7).
 * A device with no session gets no copy now, since it would ask for one with an `init` that travels alone: [oweLater] keeps the copy until the
 * session exists. A copy that fails to pack or that the mediator refuses is dropped, as the device has the state from its sync and the
 * root's copy is what decides whether the frame is still owed.
 */
internal suspend fun sendToDevices(
    devices: PeerDevices,
    naviaManager: NaviaManager,
    webSocketRepository: WebSocketRepository,
    pay: PayFunding,
    envelope: String,
    from: String,
    root: String,
    oweLater: suspend (device: String) -> Unit = {},
) {
    for (device in devices.linkedOf(root)) {
        try {
            if (naviaManager.awaitsRatchetSession(from, device)) {
                oweLater(device)
                continue
            }
            webSocketRepository.sendPaid(naviaManager.packRouted(message = envelope, from = from, to = device), from, device, pay)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(GROUP_FLOW_TAG, "A group frame did not reach a linked device: ${e.javaClass.simpleName}")
        }
    }
}
