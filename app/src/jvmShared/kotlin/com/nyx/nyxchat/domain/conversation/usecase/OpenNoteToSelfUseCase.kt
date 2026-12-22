package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import javax.inject.Inject

/**
 * Resolves the note-to-self conversation for the row that opens it, creating it the first time.
 *
 * The chat list and the new-chat sheet offer the row before the conversation exists, so the tap is
 * what creates it. The use case does no navigation and sends nothing: the conversation is local
 * only ([Conversation.NOTE_TO_SELF_ID]). A failure to read or write the database propagates, so the
 * caller does not open a chat that is not there.
 */
class OpenNoteToSelfUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) {
    suspend operator fun invoke(): Conversation = messageRepository.getOrCreateNoteToSelf()
}
