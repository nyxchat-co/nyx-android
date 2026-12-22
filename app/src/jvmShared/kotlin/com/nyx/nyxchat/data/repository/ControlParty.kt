package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType

/**
 * Who a chat's control frames go to, and as whom: our DID in the chat and every other DID on the wire, which
 * is each peer and each linked device of a peer, one frame apiece.
 */
internal class ControlParty(val ourDid: String, val recipients: List<String>) {
    // DIDs name the people in a chat
    override fun toString(): String = "ControlParty(recipients=${recipients.size})"

    companion object {

        /**
         * The party of [conversation]: the peer of an active direct chat, every other current member
         * of an active group under our group DID, each followed by its linked devices. Null for a chat that
         * carries no control frame (a whistle, the note to self, one that is closed or pending) and one with
         * nobody on the wire.
         */
        suspend fun of(conversation: Conversation, groupMemberDao: GroupMemberDao, devices: PeerDevices): ControlParty? {
            if (conversation.status != ConversationStatus.ACTIVE) return null
            return when (conversation.type) {
                ConversationType.DIRECT -> {
                    val ours = conversation.participants.firstOrNull { it.isCurrentUser }?.userId ?: return null
                    val others = conversation.participants.filter { !it.isCurrentUser }.map { it.userId }.filter { it != ours }
                    ControlParty(ours, devices.fanOut(others).keys.toList())
                }
                ConversationType.GROUP -> {
                    val ours = groupMemberDao.getOurGroupDid(conversation.id) ?: return null
                    ControlParty(ours, devices.fanOut(groupMemberDao.getOtherMemberDids(conversation.id).filter { it != ours }).keys.toList())
                }
                ConversationType.WHISTLE, ConversationType.NOTE_TO_SELF -> null
            }
        }
    }
}
