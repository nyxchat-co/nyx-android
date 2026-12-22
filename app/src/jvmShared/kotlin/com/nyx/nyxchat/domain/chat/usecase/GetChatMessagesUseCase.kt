package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.model.SearchableMessage
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Use case for reading a conversation's messages: the window the chat shows, and the two
 * questions about the rest of the history that a search and a jump to a quoted message ask.
 */
@Singleton
class GetChatMessagesUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
) {

    /**
     * The newest messages of [conversationId], as many as the latest value of [limit] allows,
     * oldest first. Growing [limit] loads older messages; [MessageWindow.hasOlder] says whether
     * there are more.
     */
    suspend operator fun invoke(conversationId: String, limit: Flow<Int>): Flow<MessageWindow> = messageRepository.getMessageWindow(conversationId, limit)

    /** The message that holds the attachment item [attachmentId], however old, for the attachment viewer; null when there is none. */
    fun holdingAttachment(conversationId: String, attachmentId: String): Flow<Message?> = messageRepository.getMessageHoldingAttachment(conversationId, attachmentId)

    /**
     * One page of the searchable text of the whole conversation, not just the window, oldest
     * first, after the message at ([afterTimestamp], [afterId]). Walk it page by page, so a long
     * history is never held whole.
     */
    suspend fun searchablePage(conversationId: String, afterTimestamp: Long, afterId: String, limit: Int): List<SearchableMessage> = messageRepository.getSearchablePage(conversationId, afterTimestamp, afterId, limit)

    /** Which of the messages [refs] name are in the conversation, wherever they sit in its history, with their local ids. */
    suspend fun resolveQuoted(conversationId: String, refs: Collection<MessageRef>): Map<MessageRef, String> = messageRepository.resolveQuoted(conversationId, refs)

    /** The stored message [messageId], wherever it sits in the history, or null when it is gone. */
    suspend fun message(messageId: String): Message? = messageRepository.getMessage(messageId)

    /** How many messages are newer than [messageId], or null when it is gone. The window must reach that far plus one to hold it. */
    suspend fun positionOf(conversationId: String, messageId: String): Int? = messageRepository.positionOf(conversationId, messageId)

    /** The oldest message from someone else that is not read yet, or null when all are read. [currentUserDid] is our DID in the chat. */
    suspend fun firstUnreadId(conversationId: String, currentUserDid: String): String? = messageRepository.firstUnreadId(conversationId, currentUserDid)
}
