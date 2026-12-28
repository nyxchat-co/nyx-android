package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Whether a notification tap, or the end of a call, may open the chat: it exists and is a visible direct chat or group, not blocked.
 * A hidden chat opens only by its secret code, and the Chats tab asks for it there.
 */
class CanOpenChatUseCase @Inject constructor(
    private val messages: MessageRepository,
) {
    suspend operator fun invoke(id: String): Boolean = try {
        messages.getConversationById(id)?.let { !it.isHidden && !it.blocked && (it.type == ConversationType.DIRECT || it.type == ConversationType.GROUP) } ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
