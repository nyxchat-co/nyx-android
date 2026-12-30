package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.ChatMenuUiState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.model.SearchFilter

/**
 * UI State for ChatsScreen following MVVM pattern
 */
data class ChatsUiState(
    val displayName: String = "",
    val filteredConversations: List<Conversation> = emptyList(),
    // Names of the members who left, by group ID and then by group DID, for the group previews
    val leftGroupMemberNames: Map<String, Map<String, String>> = emptyMap(),
    // The groups whose creator removed us, which the list marks "Removed" rather than "Left"
    val removedGroupIds: Set<String> = emptySet(),
    val directMessageCount: Int = 0, // Count of direct message conversations that are not archived
    val groupCount: Int = 0, // Count of group conversations that are not archived
    // Count of archived direct and group conversations, which the "Archived" row opens
    val archivedCount: Int = 0,
    // A direct or group conversation that is not archived has an unread message, or was marked unread
    val hasUnread: Boolean = false,
    val noteToSelfCount: Int = 0, // 1 once the note to self has been opened, else 0
    // The conversation stream failed: the list is the last one it delivered, or empty if none came
    val conversationsLoadFailed: Boolean = false,
    // The search of the current query failed, so "no results" would be a wrong answer
    val searchFailed: Boolean = false,
    // The note to self as the list pins it above the conversations: the stored conversation, or an
    // empty stand-in before its first open ([Conversation.noteToSelf]); null while a filter or a
    // search narrows the list
    val noteToSelf: Conversation? = null,
    val currentFilter: ChatFilter = ChatFilter.ALL,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isLoadingUser: Boolean = true,
    val isLoadingConversations: Boolean = false,
    // Search-specific state
    val searchFilter: SearchFilter = SearchFilter.PEOPLE,
    val recentContacts: List<RecentContact> = emptyList(),
    val searchResults: List<RecentContact> = emptyList(), // People search results
    val messageSearchResults: List<MessageSearchResult> = emptyList(), // Message search results
    // The sheet of a recent contact's conversation
    val chatMenuState: ChatMenuUiState = ChatMenuUiState(),
    // A right secret code was typed: the "Hidden chats" row shows above the results
    val showHiddenChatsRow: Boolean = false,
    // Bottom sheet offering "New chat" / "New group" / "New whistle" / "Note to self", opened by the FAB
    val showNewChatChooser: Boolean = false,
) {
    /**
     * Total conversation count (messages + groups + archived + the note to self once it exists)
     */
    val totalConversationCount: Int
        get() = directMessageCount + groupCount + archivedCount + noteToSelfCount

    /** Whether the pinned note row stands for a stored conversation, which a long press can act on. */
    val noteToSelfExists: Boolean
        get() = noteToSelfCount > 0

    /**
     * True when user has no conversations at all
     */
    val hasNoConversationsAtAll: Boolean
        get() = !isLoadingConversations && !conversationsLoadFailed && totalConversationCount == 0

    /** The stream failed before any conversation arrived: the list says so and offers a retry, not "no chats". */
    val showLoadFailedState: Boolean
        get() = !isSearchActive && conversationsLoadFailed && !isLoadingConversations && totalConversationCount == 0

    /**
     * True when user has both direct messages AND groups (filtering makes sense)
     */
    val hasBothMessageTypes: Boolean
        get() = directMessageCount > 0 && groupCount > 0

    val isLoading: Boolean
        get() = isLoadingUser || isLoadingConversations

    val hasSearchQuery: Boolean
        get() = searchQuery.isNotBlank()

    val showSearchResults: Boolean
        get() = isSearchActive && hasSearchQuery

    val showSearchFailedState: Boolean
        get() = isSearchActive && hasSearchQuery && searchFailed

    val showSearchEmptyState: Boolean
        get() = isSearchActive &&
            hasSearchQuery &&
            !searchFailed &&
            when (searchFilter) {
                SearchFilter.PEOPLE -> searchResults.isEmpty()
                SearchFilter.MESSAGES, SearchFilter.GROUPS -> messageSearchResults.isEmpty()
                SearchFilter.EVERYTHING -> filteredConversations.isEmpty() && messageSearchResults.isEmpty()
            }

    /**
     * Check if we should show message search results (MESSAGES or GROUPS filter with query)
     */
    val shouldShowMessageSearchResults: Boolean
        get() = isSearchActive &&
            hasSearchQuery &&
            (searchFilter == SearchFilter.MESSAGES || searchFilter == SearchFilter.GROUPS) &&
            messageSearchResults.isNotEmpty()

    /**
     * Check if we should show the compact header (when conversations exist)
     * The header text is smaller and positioned higher when showing conversation list
     */
    val shouldShowCompactHeader: Boolean
        get() = (!hasNoConversationsAtAll && !isLoadingConversations && !showLoadFailedState) && !isSearchActive

    /**
     * Check if we should show filters: when the user has BOTH messages AND groups, or something
     * is unread. A chosen filter keeps the row up, so the way back to All never disappears.
     */
    val shouldShowFilters: Boolean
        get() = !isSearchActive && (hasBothMessageTypes || hasUnread || currentFilter != ChatFilter.ALL) && !isLoadingConversations

    /**
     * Check if we should show conversations list (has conversations, filters optional)
     */
    val shouldShowConversations: Boolean
        get() = !isSearchActive && !hasNoConversationsAtAll && !isLoadingConversations

    /**
     * Search filters (Messages/Groups/People) show only when there is something to search:
     * hidden conversations are not in the counts, so they leave a fresh-install screen.
     */
    val shouldShowSearchFilters: Boolean
        get() = isSearchActive && availableSearchFilters.isNotEmpty()

    /**
     * Get available search filters based on what conversation types exist.
     * - Show PEOPLE (for contact search) whenever there is any conversation
     * - Nothing without conversations
     * - Show MESSAGES only if user has direct messages, archived chats or the note to self
     * - Show GROUPS only if user has group conversations or archived chats
     */
    val availableSearchFilters: List<SearchFilter>
        get() = if (totalConversationCount == 0) {
            emptyList()
        } else {
            buildList {
                // The note to self is searched with the messages
                if (directMessageCount > 0 || archivedCount > 0 || noteToSelfCount > 0) add(SearchFilter.MESSAGES)
                if (groupCount > 0 || archivedCount > 0) add(SearchFilter.GROUPS)
                add(SearchFilter.PEOPLE)
            }
        }

    /**
     * Check if we should show recent contacts section
     */
    val shouldShowRecentContacts: Boolean
        get() = isSearchActive && searchFilter == SearchFilter.PEOPLE && !hasSearchQuery

    /**
     * Check if we should show people search results
     */
    val shouldShowPeopleResults: Boolean
        get() = isSearchActive && searchFilter == SearchFilter.PEOPLE && hasSearchQuery

    /**
     * Check if we should show the full empty state (no conversations at all)
     */
    val shouldShowFullEmptyState: Boolean
        get() = !isSearchActive && hasNoConversationsAtAll && !isLoadingConversations
}
