package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Streams the app-wide unread message count shown on the Chats tab badge.
 *
 * Counts only ACTIVE conversations (a PENDING invitation is not a chat yet) and skips muted
 * ones, so muting a noisy group actually quiets the badge.
 */
class ObserveUnreadCountUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) : NoParamsSyncUseCase<Flow<Int>> {

    override operator fun invoke(): Flow<Int> = messageRepository.observeUnreadCount()
}
