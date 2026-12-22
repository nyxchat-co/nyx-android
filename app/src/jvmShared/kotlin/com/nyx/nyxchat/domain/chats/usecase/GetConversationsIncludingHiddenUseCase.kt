package com.nyx.nyxchat.domain.chats.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * The conversation stream with the hidden conversations in it, for the jobs that must still find
 * one: the whistle close at a transfer. A screen that lists conversations uses
 * [GetConversationsUseCase], which leaves hidden ones out.
 */
class GetConversationsIncludingHiddenUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) : NoParamsUseCase<Flow<List<Conversation>>> {

    override suspend fun invoke(): Flow<List<Conversation>> = messageRepository.getConversationsIncludingHidden()
}
