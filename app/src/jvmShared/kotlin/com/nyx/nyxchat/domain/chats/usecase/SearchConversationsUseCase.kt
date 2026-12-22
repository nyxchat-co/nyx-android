package com.nyx.nyxchat.domain.chats.usecase

import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Result
import javax.inject.Inject

/**
 * Use case for searching conversations with enhanced search capabilities.
 *
 * Business Logic:
 * 1. Validates search query (minimum length, sanitization)
 * 2. Performs search across conversation names, messages, and participants
 * 3. Applies filtering in combination with search
 * 4. Returns structured search results with metadata
 */
class SearchConversationsUseCase @Inject constructor(
    private val filterConversationsUseCase: FilterConversationsUseCase,
) {

    companion object {
        private const val MIN_SEARCH_LENGTH = 1
        private const val MAX_SEARCH_LENGTH = 100
    }

    /**
     * Search result containing filtered conversations and search metadata
     */
    data class SearchResult(
        val conversations: List<Conversation>,
        val query: String,
        val totalFound: Int,
        val hasResults: Boolean,
    ) {
        val isEmpty: Boolean get() = conversations.isEmpty()
        val isValidQuery: Boolean get() = query.isNotBlank() && query.length >= MIN_SEARCH_LENGTH
    }

    /**
     * Sealed class for search operation results
     */
    sealed class Result {
        data class Success(val searchResult: SearchResult) : Result()
        data class InvalidQuery(val reason: String) : Result()
        data class Error(val throwable: Throwable) : Result()
    }

    /**
     * Performs search operation with validation and error handling
     */
    suspend operator fun invoke(
        conversations: List<Conversation>,
        query: String,
        filter: ChatFilter = ChatFilter.ALL,
    ): Result = try {
        // Validate search query
        val sanitizedQuery = query.trim()
        when {
            sanitizedQuery.length < MIN_SEARCH_LENGTH -> {
                Result.InvalidQuery("Search query too short (minimum $MIN_SEARCH_LENGTH characters)")
            }
            sanitizedQuery.length > MAX_SEARCH_LENGTH -> {
                Result.InvalidQuery("Search query too long (maximum $MAX_SEARCH_LENGTH characters)")
            }
            else -> {
                // Perform search using existing filter use case
                val filteredConversations = filterConversationsUseCase(
                    conversations = conversations,
                    filter = filter,
                    searchQuery = sanitizedQuery,
                )

                val searchResult = SearchResult(
                    conversations = filteredConversations,
                    query = sanitizedQuery,
                    totalFound = filteredConversations.size,
                    hasResults = filteredConversations.isNotEmpty(),
                )

                Result.Success(searchResult)
            }
        }
    } catch (e: Exception) {
        Result.Error(e)
    }

    /**
     * Quick search validation without performing the actual search
     */
    fun validateQuery(query: String): Boolean {
        val sanitizedQuery = query.trim()
        return sanitizedQuery.length in MIN_SEARCH_LENGTH..MAX_SEARCH_LENGTH
    }

    /**
     * Check if query should trigger search (debouncing helper)
     */
    fun shouldTriggerSearch(query: String): Boolean {
        return validateQuery(query) || query.isBlank() // Allow empty to clear search
    }
}
