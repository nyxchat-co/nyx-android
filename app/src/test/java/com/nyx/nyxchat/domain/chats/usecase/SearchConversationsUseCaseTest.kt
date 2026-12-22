package com.nyx.nyxchat.domain.chats.usecase

import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for SearchConversationsUseCase - focuses on business logic
 *
 * Tests verify:
 * 1. Search query validation (minimum/maximum length)
 * 2. Successful search operations with proper filtering
 * 3. Search result metadata (query, totalFound, hasResults)
 * 4. Error handling for invalid queries and exceptions
 * 5. Integration with FilterConversationsUseCase
 */
class SearchConversationsUseCaseTest {

    @Mock
    private lateinit var filterConversationsUseCase: FilterConversationsUseCase

    private lateinit var searchUseCase: SearchConversationsUseCase
    private lateinit var testConversations: List<Conversation>

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        searchUseCase = SearchConversationsUseCase(filterConversationsUseCase)
        testConversations = createTestConversations()
    }

    @Test
    fun `successful search returns proper search result`() = runTest {
        // Given - Filter use case returns filtered conversations
        val query = "Alice"
        val expectedConversations = listOf(testConversations[0]) // Alice conversation
        whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, query))
            .thenReturn(expectedConversations)

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Success result with proper metadata
        assertTrue("Should succeed", result is SearchConversationsUseCase.Result.Success)
        val successResult = result as SearchConversationsUseCase.Result.Success

        assertEquals("Should return Alice conversation", 1, successResult.searchResult.conversations.size)
        assertEquals("Should preserve query", "Alice", successResult.searchResult.query)
        assertEquals("Should count total found", 1, successResult.searchResult.totalFound)
        assertTrue("Should indicate has results", successResult.searchResult.hasResults)
        assertFalse("Should not be empty", successResult.searchResult.isEmpty)
        assertTrue("Should be valid query", successResult.searchResult.isValidQuery)
    }

    @Test
    fun `empty search results return proper metadata`() = runTest {
        // Given - Filter use case returns empty list
        val query = "NonExistent"
        whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, query))
            .thenReturn(emptyList())

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Success result with empty metadata
        assertTrue("Should succeed", result is SearchConversationsUseCase.Result.Success)
        val successResult = result as SearchConversationsUseCase.Result.Success

        assertTrue("Should be empty", successResult.searchResult.conversations.isEmpty())
        assertEquals("Should preserve query", "NonExistent", successResult.searchResult.query)
        assertEquals("Should count zero", 0, successResult.searchResult.totalFound)
        assertFalse("Should indicate no results", successResult.searchResult.hasResults)
        assertTrue("Should be empty", successResult.searchResult.isEmpty)
        assertTrue("Should be valid query", successResult.searchResult.isValidQuery)
    }

    @Test
    fun `search with filter integration works correctly`() = runTest {
        // Given - Filter use case with MESSAGES filter
        val query = "Hello"
        val expectedConversations = listOf(testConversations[0]) // Alice direct conversation
        whenever(filterConversationsUseCase(testConversations, ChatFilter.MESSAGES, query))
            .thenReturn(expectedConversations)

        // When - Execute search with MESSAGES filter
        val result = searchUseCase(testConversations, query, ChatFilter.MESSAGES)

        // Then - Success result with filtered conversations
        assertTrue("Should succeed", result is SearchConversationsUseCase.Result.Success)
        val successResult = result as SearchConversationsUseCase.Result.Success

        assertEquals("Should return filtered conversation", 1, successResult.searchResult.conversations.size)
        assertEquals("Should preserve query", "Hello", successResult.searchResult.query)
        assertTrue("Should have results", successResult.searchResult.hasResults)
    }

    @Test
    fun `query too short returns invalid query error`() = runTest {
        // Given - Empty query (too short)
        val query = ""

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Invalid query error
        assertTrue("Should return invalid query", result is SearchConversationsUseCase.Result.InvalidQuery)
        val invalidResult = result as SearchConversationsUseCase.Result.InvalidQuery
        assertTrue("Should mention minimum length", invalidResult.reason.contains("minimum"))
    }

    @Test
    fun `query too long returns invalid query error`() = runTest {
        // Given - Very long query (over 100 characters)
        val query = "a".repeat(101)

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Invalid query error
        assertTrue("Should return invalid query", result is SearchConversationsUseCase.Result.InvalidQuery)
        val invalidResult = result as SearchConversationsUseCase.Result.InvalidQuery
        assertTrue("Should mention maximum length", invalidResult.reason.contains("maximum"))
    }

    @Test
    fun `query with whitespace is trimmed and validated`() = runTest {
        // Given - Query with leading/trailing whitespace
        val query = "  Alice  "
        val expectedConversations = listOf(testConversations[0])
        whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, "Alice"))
            .thenReturn(expectedConversations)

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Success with trimmed query
        assertTrue("Should succeed", result is SearchConversationsUseCase.Result.Success)
        val successResult = result as SearchConversationsUseCase.Result.Success
        assertEquals("Should trim query", "Alice", successResult.searchResult.query)
    }

    @Test
    fun `filter use case exception returns error result`() = runTest {
        // Given - Filter use case throws exception
        val query = "Alice"
        val exception = RuntimeException("Database error")
        whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, query))
            .thenThrow(exception)

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Error result
        assertTrue("Should return error", result is SearchConversationsUseCase.Result.Error)
        val errorResult = result as SearchConversationsUseCase.Result.Error
        assertEquals("Should preserve exception", exception, errorResult.throwable)
    }

    @Test
    fun `validate query helper works correctly`() {
        // Valid queries
        assertTrue("Single char should be valid", searchUseCase.validateQuery("a"))
        assertTrue("Normal query should be valid", searchUseCase.validateQuery("Alice"))
        assertTrue("Max length should be valid", searchUseCase.validateQuery("a".repeat(100)))

        // Invalid queries
        assertFalse("Empty should be invalid", searchUseCase.validateQuery(""))
        assertFalse("Whitespace only should be invalid", searchUseCase.validateQuery("   "))
        assertFalse("Too long should be invalid", searchUseCase.validateQuery("a".repeat(101)))
    }

    @Test
    fun `should trigger search helper works correctly`() {
        // Should trigger search
        assertTrue("Valid query should trigger", searchUseCase.shouldTriggerSearch("Alice"))
        assertTrue("Blank should trigger (clears search)", searchUseCase.shouldTriggerSearch(""))
        assertTrue("Whitespace should trigger", searchUseCase.shouldTriggerSearch("   "))

        // Should not trigger search
        assertFalse("Too long should not trigger", searchUseCase.shouldTriggerSearch("a".repeat(101)))
    }

    @Test
    fun `search result metadata properties work correctly`() = runTest {
        // Given - Search with results
        val query = "Alice"
        val expectedConversations = listOf(testConversations[0])
        whenever(filterConversationsUseCase(testConversations, ChatFilter.ALL, query))
            .thenReturn(expectedConversations)

        // When - Execute search
        val result = searchUseCase(testConversations, query)

        // Then - Verify all metadata properties
        assertTrue("Should succeed", result is SearchConversationsUseCase.Result.Success)
        val searchResult = (result as SearchConversationsUseCase.Result.Success).searchResult

        // Test SearchResult properties
        assertFalse("Should not be empty", searchResult.isEmpty)
        assertTrue("Should be valid query", searchResult.isValidQuery)
        assertTrue("Should have results", searchResult.hasResults)
        assertEquals("Should match conversation count", 1, searchResult.totalFound)
        assertEquals("Should match list size", searchResult.conversations.size, searchResult.totalFound)
    }

    private fun createTestConversations(): List<Conversation> {
        val currentTime = System.currentTimeMillis()

        return listOf(
            // Direct conversation - Alice
            Conversation(
                id = "1",
                name = null,
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("alice", "Alice Johnson", false),
                ),
                lastMessage = createMessage("1", "Hello there!", currentTime - 1000),
                unreadCount = 2,
                isPinned = true,
                createdAt = currentTime - 86400000,
                updatedAt = currentTime - 1000,
                type = ConversationType.DIRECT,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),

            // Group conversation - Team
            Conversation(
                id = "2",
                name = "Team Chat",
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("bob", "Bob Smith", false),
                    createParticipant("charlie", "Charlie Brown", false),
                ),
                lastMessage = createMessage("2", "Meeting at 3pm", currentTime - 3600000),
                unreadCount = 0,
                isPinned = false,
                createdAt = currentTime - 172800000,
                updatedAt = currentTime - 3600000,
                type = ConversationType.GROUP,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),
        )
    }

    private fun createParticipant(id: String, name: String, isCurrentUser: Boolean): Participant = Participant(
        userId = id,
        displayName = name,
        avatarUrl = null,
        role = if (isCurrentUser) ParticipantRole.OWNER else ParticipantRole.MEMBER,
        joinedAt = System.currentTimeMillis() - 86400000,
        isCurrentUser = isCurrentUser,
    )

    private fun createMessage(conversationId: String, content: String, timestamp: Long): Message = Message(
        id = "msg_${System.nanoTime()}",
        conversationId = conversationId,
        senderId = "current",
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = MessageType.TEXT,
    )
}
