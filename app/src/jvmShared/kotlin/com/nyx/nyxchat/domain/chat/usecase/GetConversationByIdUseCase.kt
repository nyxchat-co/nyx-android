package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Use case for getting a specific conversation by ID. A hidden conversation resolves too: the
 * chat opens from its notification, from the hidden list and from a link, whatever its flag.
 */
@Singleton
class GetConversationByIdUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) : UseCase<String, Flow<Conversation?>> {

    /**
     * Get a conversation by its ID
     * @param params conversationId - ID of the conversation to retrieve
     * @return Flow of the conversation, or null if not found
     */
    override suspend operator fun invoke(params: String): Flow<Conversation?> = messageRepository.getConversationsIncludingHidden().map { conversations ->
        conversations.find { it.id == params }
    }
}
