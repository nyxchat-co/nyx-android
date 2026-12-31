package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject

/**
 * Blocks or unblocks one contact. Blocked, what the contact sends is dropped after it is unpacked and its calls are refused at the mediator and by the app.
 * Unblocked, our name is owed to the contact again, since nothing was sent to a blocked chat.
 */
class SetConversationBlockedUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val owePeerProfile: OwePeerProfileUseCase,
    private val sync: SentSync = SentSync.None,
) {
    suspend operator fun invoke(conversationId: String, blocked: Boolean) {
        if (conversationId.isBlank()) return
        messageRepository.setConversationBlocked(conversationId, blocked)
        sync.conversationsChanged(listOf(conversationId))
        // The person's act in that chat: its own link carries it while up, and none is dialled
        sync.flushChat(conversationId)
        if (!blocked) owePeerProfile(conversationId, handshake = false)
    }
}
