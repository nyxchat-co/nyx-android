package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Resolves the direct conversation belonging to a contact, so a tap on a recent-contact chip or
 * a people-search result can open the chat.
 *
 * Both lists are derived from existing direct conversations, so a hit is the normal case. Null
 * means the conversation went away between the list being built and the tap landing — the caller
 * should treat that as "nothing to open", not as an error.
 */
class GetConversationForContactUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) {
    suspend operator fun invoke(contactUserId: String): Conversation? {
        if (contactUserId.isBlank()) return null

        return try {
            messageRepository.findConversationByParticipantDid(contactUserId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
