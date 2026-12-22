package com.nyx.nyxchat.domain.chats.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** The hidden conversations, for the hidden list the secret code opens. */
class GetHiddenConversationsUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) : NoParamsUseCase<Flow<List<Conversation>>> {

    override suspend fun invoke(): Flow<List<Conversation>> = messageRepository.getHiddenConversations()
}
