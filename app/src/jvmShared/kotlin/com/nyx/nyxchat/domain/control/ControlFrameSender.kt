package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a control frame's proven sender stands: the conversation it files under and the DID this
 * device speaks as there.
 *
 * Navia's unpack returns a frame only when `from` is the DID of the key that authcrypted it, so
 * the sender is proven before a handler runs; what is left for the handler is to make that DID a
 * party of exactly one conversation. [resolve] does it with the same two-step lookup the chat and
 * receipt handlers use: a pairwise DID on a direct conversation, otherwise a member's group DID in
 * the member table (which never resolves our own, and drops a member who left).
 */
@Singleton
class ControlFrameSender @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
) {

    /** A resolved sender: the [conversation] it belongs to and [ourDid], our DID in it. */
    class Resolved(val conversation: Conversation, val ourDid: String) {
        // The conversation names its participants
        override fun toString(): String = "Resolved(type=${conversation.type})"
    }

    /**
     * The conversation [from] is a party of, when it is a direct or a group one and [from] is not
     * our own DID in it; null otherwise. A whistle thread, a note, a DID no conversation knows and
     * a DID with no DID of ours opposite it all resolve to null, so no control frame reaches them.
     */
    suspend fun resolve(from: String): Resolved? {
        val conversation = resolveConversation(from) ?: return null
        if (conversation.type != ConversationType.DIRECT && conversation.type != ConversationType.GROUP) return null
        val ourDid = ourDidIn(conversation) ?: return null
        if (ourDid == from) return null
        return Resolved(conversation, ourDid)
    }

    /**
     * What a `sync` item of our own other device resolves to: the direct or group chat
     * [conversationId], when [from] is the DID this device speaks as there. Only the sync applier
     * names a chat, in a document it builds ([InboundSync]).
     */
    suspend fun resolveOwn(from: String, conversationId: String): Resolved? {
        val conversation = messageRepository.getConversationById(conversationId) ?: return null
        if (conversation.type != ConversationType.DIRECT && conversation.type != ConversationType.GROUP) return null
        val ourDid = ourDidIn(conversation) ?: return null
        return if (ourDid == from) Resolved(conversation, ourDid) else null
    }

    private suspend fun resolveConversation(from: String): Conversation? {
        messageRepository.findConversationByParticipantDid(from)?.let { return it }
        val groupId = groupRepository.findGroupIdByMemberDid(from) ?: return null
        return messageRepository.getConversationById(groupId)
    }

    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupRepository.getOurGroupDid(conversation.id)
        else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    }
}

/** [ControlFrameSender.resolveOwn] when [ownConversationId] names the chat of a `sync` item, [ControlFrameSender.resolve] for a frame from a peer. */
suspend fun ControlFrameSender.resolveFor(from: String, ownConversationId: String?): ControlFrameSender.Resolved? = if (ownConversationId != null) resolveOwn(from, ownConversationId) else resolve(from)
