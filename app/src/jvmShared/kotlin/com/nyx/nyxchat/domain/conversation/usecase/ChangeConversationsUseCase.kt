package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject

/**
 * The chat-list actions that change several conversations at once: pin, mute, archive, mark read or unread,
 * hide or reveal. Each call is one transaction over every id, so a list never shows half a bulk action.
 * Mute also re-advertises each conversation's DID, as a single mute does ([SetConversationMutedUseCase]).
 */
class ChangeConversationsUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val sync: SentSync = SentSync.None,
) {
    suspend fun pin(conversationIds: List<String>, pinned: Boolean) {
        messageRepository.setConversationsPinned(conversationIds, pinned)
        sync.conversationsChanged(conversationIds)
    }

    suspend fun mute(conversationIds: List<String>, mutedUntil: Long?) {
        messageRepository.setConversationsMuted(conversationIds, mutedUntil)
        sync.conversationsChanged(conversationIds)
    }

    suspend fun archive(conversationIds: List<String>, archived: Boolean) {
        messageRepository.setConversationsArchived(conversationIds, archived)
        sync.conversationsChanged(conversationIds)
    }

    suspend fun markRead(conversationIds: List<String>) {
        messageRepository.markConversationsRead(conversationIds)
        val until = System.currentTimeMillis()
        conversationIds.forEach { sync.read(it, until) }
    }

    suspend fun markUnread(conversationIds: List<String>, unread: Boolean) {
        messageRepository.setConversationsMarkedUnread(conversationIds, unread)
        sync.conversationsChanged(conversationIds, unread = unread)
    }

    suspend fun hide(conversationIds: List<String>, hidden: Boolean) = messageRepository.setConversationsHidden(conversationIds, hidden)
}
