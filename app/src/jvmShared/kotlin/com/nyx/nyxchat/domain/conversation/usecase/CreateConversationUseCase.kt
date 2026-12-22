package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for creating a new conversation
 */
class CreateConversationUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) {
    suspend operator fun invoke(conversation: Conversation): Result<Conversation> = try {
        val created = messageRepository.createConversation(conversation)
        Result.success(created)
    } catch (e: CancellationException) {
        // The caller's scope is gone; reporting a failure would let it carry on as if it were not.
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
