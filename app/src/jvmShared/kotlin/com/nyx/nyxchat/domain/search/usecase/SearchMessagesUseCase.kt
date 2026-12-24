package com.nyx.nyxchat.domain.search.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import javax.inject.Inject

/**
 * Use case for searching through all messages across conversations.
 * Returns rich search results with conversation context for display like WhatsApp/Viber.
 *
 * Business Logic:
 * 1. Searches message content in the database
 * 2. Enriches results with conversation and sender information
 * 3. Supports filtering by conversation type (DIRECT or GROUP); a DIRECT search also covers the
 *    note to self, whose messages are ordinary ones that nothing was sent for
 * 4. Returns results sorted by timestamp (most recent first)
 * 5. Flags our own messages through the conversation's current-user participant
 * 6. Fails the flow when the search itself fails, so a screen can tell an error from "no results"
 * 7. Names a group message from a member who left by their member row, since they are no longer
 *    one of the conversation's participants
 */
class SearchMessagesUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
) {
    companion object {
        private const val TAG = "SearchMessagesUseCase"
    }

    /**
     * Parameters for message search
     */
    data class Params(
        val query: String,
        // null = search all types
        val conversationType: ConversationType? = null,
    )

    /**
     * Search for messages matching the query.
     * Returns a flow of rich search results with conversation context.
     */
    operator fun invoke(params: Params): Flow<List<MessageSearchResult>> = flow {
        val query = params.query.trim()

        if (query.isBlank() || query.length < 2) {
            emit(emptyList())
            return@flow
        }

        val results = try {
            search(query, params.conversationType)
        } catch (e: CancellationException) {
            // Closing the screen cancels this search; that is not a failed search, so it propagates
            // untouched instead of turning into an empty result.
            throw e
        } catch (e: Exception) {
            // Not an empty list: "no results" is an answer, and a failed search has none. The
            // collector tells the person. The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Error searching messages: ${e.javaClass.simpleName}")
            throw e
        }

        // One emission, outside the try: an exception thrown by the collector then reaches the
        // collector's caller instead of being caught above and answered with a second emission,
        // which would break flow exception transparency.
        emit(results)
    }

    /** Whether a conversation of [type] answers a search scoped to [filter]: the note to self rides with DIRECT. */
    private fun matchesFilter(type: ConversationType, filter: ConversationType): Boolean = type == filter || (filter == ConversationType.DIRECT && type == ConversationType.NOTE_TO_SELF)

    private suspend fun search(query: String, conversationType: ConversationType?): List<MessageSearchResult> {
        // Search all messages matching the query
        val matchingMessages = messageRepository.searchMessages(query)

        if (matchingMessages.isEmpty()) {
            return emptyList()
        }

        val conversationIds = matchingMessages.map { it.conversationId }.distinct()

        // Fetch conversation details for context
        val conversationsMap = mutableMapOf<String, Conversation>()
        for (conversationId in conversationIds) {
            val conversation = messageRepository.getConversationById(conversationId)
            if (conversation != null) {
                conversationsMap[conversationId] = conversation
            }
        }

        // Names of the members who left each group and what the user calls the members, read only when a group is among the matches
        val hasGroup = conversationsMap.values.any { it.type == ConversationType.GROUP }
        val leftMemberNames = if (hasGroup) groupRepository.getLeftMemberNames().first() else emptyMap()
        val memberNicknames = if (hasGroup) groupRepository.getMemberNicknames() else emptyMap()

        // Build rich search results
        return matchingMessages.mapNotNull { message ->
            val conversation = conversationsMap[message.conversationId] ?: return@mapNotNull null

            // A hidden conversation's messages never surface: the conversation is resolved by id,
            // which finds hidden rows too, so the flag is checked here for every filter
            if (conversation.isHidden) return@mapNotNull null

            // Apply conversation type filter if specified
            if (conversationType != null && !matchesFilter(conversation.type, conversationType)) {
                return@mapNotNull null
            }

            // Whistles never surface in an unscoped search. This search is reached from the
            // Chats tab, and its results carry the message text and the organisation's name -
            // so an untargeted query typed anywhere in the app would otherwise put the
            // contents of a report on screen next to ordinary chat results. A caller that
            // explicitly asks for WHISTLE still gets them.
            if (conversationType == null && conversation.type == ConversationType.WHISTLE) {
                return@mapNotNull null
            }

            // Find sender name from the nicknames, then from participants, then from the members who left a group
            val sender = conversation.participants.find { it.userId == message.senderId }
            val senderName = memberNicknames[message.senderId]
                ?: conversation.nicknameOf(message.senderId)
                ?: sender?.displayName
                ?: leftMemberNames[conversation.id]?.get(message.senderId)?.ifBlank { null }
                ?: "Unknown"

            MessageSearchResult(
                messageId = message.id,
                conversationId = message.conversationId,
                conversationName = conversation.displayName,
                conversationAvatarUrl = conversation.avatarUrl,
                conversationAvatar = conversation.avatarRef,
                conversationType = conversation.type,
                senderName = senderName,
                senderId = message.senderId,
                messageContent = message.content,
                timestamp = message.timestamp,
                // Our own participant carries the DID we use in this conversation, which is
                // what senderId holds for messages we sent.
                isFromCurrentUser = sender?.isCurrentUser == true,
            )
        }.sortedByDescending { it.timestamp }
    }
}
