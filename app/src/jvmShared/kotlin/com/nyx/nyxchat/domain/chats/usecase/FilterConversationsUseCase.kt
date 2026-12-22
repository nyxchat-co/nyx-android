package com.nyx.nyxchat.domain.chats.usecase

import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.search.SearchText
import javax.inject.Inject

/**
 * Use case to filter conversations based on the selected filter type.
 * Business logic for filtering conversations by All, Messages (DIRECT), Groups (GROUP) or Unread.
 *
 * Whistles are excluded from every branch, "All" included. The Chats tab is DIRECT and GROUP only;
 * a whistle is reachable exclusively from the Whistles tab, and that separation is the feature -
 * a source should not find a report to a newspaper sitting between their ordinary chats, where a
 * glance over a shoulder reads it as one more conversation.
 *
 * An archived conversation is left out of every branch too, until a search query is given: a search
 * finds archived chats, the list does not show them.
 *
 * The note to self is left out of every branch too: the screen pins its row above the list on its
 * own (`ChatsUiState.noteToSelf`), whether or not the conversation exists yet.
 */
class FilterConversationsUseCase @Inject constructor() {

    /**
     * Filters conversations based on the provided filter type.
     *
     * @param conversations List of conversations to filter
     * @param filter The filter type to apply
     * @param searchQuery Optional search query to filter by conversation names and last message content
     * @param unreadStayIds Conversations the [ChatFilter.UNREAD] filter keeps although they were read since it was chosen
     * @return Filtered list of conversations
     */
    operator fun invoke(
        conversations: List<Conversation>,
        filter: ChatFilter,
        searchQuery: String? = null,
        unreadStayIds: Set<String> = emptySet(),
    ): List<Conversation> {
        // A hidden chat is never listed or found here, whatever the caller handed in
        val listed = conversations.filter { !it.isHidden && (!it.isArchived || !searchQuery.isNullOrBlank()) }
        var filteredConversations = when (filter) {
            // Not `listed` as-is: the repository stream now also carries whistles, which
            // belong to their own tab.
            ChatFilter.ALL -> listed.filter { it.type != ConversationType.WHISTLE && it.type != ConversationType.NOTE_TO_SELF }
            ChatFilter.MESSAGES -> listed.filter { it.type == ConversationType.DIRECT }
            ChatFilter.GROUPS -> listed.filter { it.type == ConversationType.GROUP }
            ChatFilter.UNREAD -> listed.filter {
                (it.type == ConversationType.DIRECT || it.type == ConversationType.GROUP) && (it.hasUnreadMessages || it.id in unreadStayIds)
            }
        }

        // Apply search filter if query is provided
        if (!searchQuery.isNullOrBlank()) {
            val matches = SearchText.matcherFor(searchQuery)
            filteredConversations = filteredConversations.filter { conversation ->
                matches(conversation.displayName) ||
                    conversation.lastMessage?.content?.let(matches) == true ||
                    conversation.participants.any { matches(it.displayName) }
            }
        }

        // Sort by updated timestamp (most recent first), then by pinned status
        return filteredConversations.sortedWith(
            compareByDescending<Conversation> { it.isPinned }
                .thenByDescending { it.lastActivityAt },
        )
    }
}
