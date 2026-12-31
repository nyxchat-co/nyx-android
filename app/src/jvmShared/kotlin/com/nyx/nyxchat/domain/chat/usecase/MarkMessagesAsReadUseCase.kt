package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameters for marking messages as read
 */
data class MarkMessagesAsReadParams(
    val conversationId: String,
    val messageIds: List<String>,
    /** Mark everything from others in the conversation, not just [messageIds]: the chat only holds its newest messages. */
    val wholeConversation: Boolean = false,
)

/**
 * Use case for marking messages as read when user enters chat
 */
@Singleton
class MarkMessagesAsReadUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val sync: SentSync = SentSync.None,
) : UseCase<MarkMessagesAsReadParams, Unit> {

    /**
     * Mark messages as read
     * @param params MarkMessagesAsReadParams containing conversation ID and message IDs to mark as read
     */
    override suspend operator fun invoke(params: MarkMessagesAsReadParams) {
        val read = params.messageIds.mapNotNull { messageRepository.getMessage(it) }.sortedBy { it.timestamp }
        val wireIds = read.map { it.wireId }
        if (params.wholeConversation) {
            messageRepository.markConversationAsRead(params.conversationId)
            sync.read(params.conversationId, System.currentTimeMillis(), wireIds)
            return
        }
        messageRepository.markMessagesAsRead(
            conversationId = params.conversationId,
            messageIds = params.messageIds,
        )
        // The other devices read the chat up to the newest message marked here, no further
        val newest = read.lastOrNull() ?: return
        sync.read(params.conversationId, newest.timestamp, wireIds)
    }
}
