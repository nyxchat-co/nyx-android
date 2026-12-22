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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for FilterConversationsUseCase - focuses on business logic
 *
 * Tests verify:
 * 1. Proper filtering by ChatFilter types (ALL, MESSAGES, GROUPS)
 * 2. Search functionality across conversation names and message content
 * 3. Correct sorting by pinned status and update time
 * 4. Edge cases with empty lists and null values
 */
class FilterConversationsUseCaseTest {

    private lateinit var useCase: FilterConversationsUseCase
    private lateinit var testConversations: List<Conversation>

    @Before
    fun setup() {
        useCase = FilterConversationsUseCase()
        testConversations = createTestConversations()
    }

    @Test
    fun `filter ALL returns all conversations sorted by pinned and updated time`() {
        // When - Filter by ALL
        val result = useCase(testConversations, ChatFilter.ALL)

        // Then - All conversations returned, properly sorted
        assertEquals("Should return all conversations", 4, result.size)
        assertTrue("First should be pinned", result[0].isPinned)
        assertTrue("Pinned conversations should come first", result[0].updatedAt >= result[1].updatedAt)
    }

    @Test
    fun `a hidden chat is neither listed nor found by a search`() {
        val hidden = testConversations.first { it.type == ConversationType.GROUP }.copy(name = "Needle", isHidden = true)

        val listed = useCase(testConversations + hidden, ChatFilter.ALL)
        val found = useCase(testConversations + hidden, ChatFilter.ALL, "needle")

        assertTrue(listed.none { it.isHidden })
        assertTrue(found.isEmpty())
    }

    @Test
    fun `an archived chat is left out of the list and found by a search`() {
        val archived = testConversations.first { it.type == ConversationType.GROUP }.copy(name = "Needle", isArchived = true)

        ChatFilter.entries.forEach { filter ->
            assertTrue(filter.name, useCase(testConversations + archived, filter).none { it.isArchived })
        }
        assertEquals(listOf("Needle"), useCase(testConversations + archived, ChatFilter.ALL, "needle").map { it.displayName })
    }

    @Test
    fun `the unread filter keeps chats with an unread message or a by-hand mark, and no whistle`() {
        val read = testConversations.first { it.type == ConversationType.DIRECT }.copy(id = "read", unreadCount = 0, markedUnread = false)
        val counted = read.copy(id = "counted", unreadCount = 2)
        val marked = read.copy(id = "marked", markedUnread = true)
        val whistle = read.copy(id = "whistle", type = ConversationType.WHISTLE, unreadCount = 4)

        val result = useCase(listOf(read, counted, marked, whistle), ChatFilter.UNREAD)

        assertEquals(setOf("counted", "marked"), result.map { it.id }.toSet())
    }

    @Test
    fun `a chat read since the unread filter was chosen stays while its id is kept`() {
        val read = testConversations.first { it.type == ConversationType.DIRECT }.copy(id = "read", unreadCount = 0, markedUnread = false)

        assertTrue(useCase(listOf(read), ChatFilter.UNREAD).isEmpty())
        assertEquals(listOf("read"), useCase(listOf(read), ChatFilter.UNREAD, unreadStayIds = setOf("read")).map { it.id })
    }

    @Test
    fun `a search ignores case and accents of the name`() {
        val sasa = testConversations.first { it.type == ConversationType.GROUP }.copy(name = "Saša", participants = emptyList())

        assertEquals(listOf("Saša"), useCase(listOf(sasa), ChatFilter.ALL, "  SASA ").map { it.displayName })
    }

    @Test
    fun `filter MESSAGES returns only direct conversations`() {
        // When - Filter by MESSAGES
        val result = useCase(testConversations, ChatFilter.MESSAGES)

        // Then - Only direct conversations returned
        assertEquals("Should return only direct messages", 2, result.size)
        assertTrue("All should be DIRECT type", result.all { it.type == ConversationType.DIRECT })
    }

    @Test
    fun `filter GROUPS returns only group conversations`() {
        // When - Filter by GROUPS
        val result = useCase(testConversations, ChatFilter.GROUPS)

        // Then - Only group conversations returned
        assertEquals("Should return only groups", 2, result.size)
        assertTrue("All should be GROUP type", result.all { it.type == ConversationType.GROUP })
    }

    @Test
    fun `search filters by conversation display name`() {
        // When - Search for "Alice"
        val result = useCase(testConversations, ChatFilter.ALL, "Alice")

        // Then - Only conversations with Alice returned
        assertEquals("Should find Alice conversation", 1, result.size)
        assertTrue("Should contain Alice", result[0].displayName.contains("Alice"))
    }

    @Test
    fun `search filters by message content`() {
        // When - Search for message content
        val result = useCase(testConversations, ChatFilter.ALL, "Hello")

        // Then - Conversations with "Hello" in messages returned
        assertTrue("Should find conversations with Hello", result.isNotEmpty())
        assertTrue(
            "Should match message content",
            result.any { it.lastMessage?.content?.contains("Hello") == true },
        )
    }

    @Test
    fun `search filters by participant names in group chats`() {
        // When - Search for participant name
        val result = useCase(testConversations, ChatFilter.ALL, "Bob")

        // Then - Group with Bob as participant returned
        assertTrue("Should find group with Bob", result.isNotEmpty())
        assertTrue(
            "Should match participant name",
            result.any { conversation ->
                conversation.participants.any { it.displayName.contains("Bob") }
            },
        )
    }

    @Test
    fun `search is case insensitive`() {
        // When - Search with different cases
        val lowerResult = useCase(testConversations, ChatFilter.ALL, "alice")
        val upperResult = useCase(testConversations, ChatFilter.ALL, "ALICE")

        // Then - Both should return same results
        assertEquals("Case insensitive search should work", lowerResult.size, upperResult.size)
    }

    @Test
    fun `empty search query returns all filtered conversations`() {
        // When - Empty search query
        val result = useCase(testConversations, ChatFilter.MESSAGES, "")

        // Then - Same as filtering without search
        val expectedResult = useCase(testConversations, ChatFilter.MESSAGES)
        assertEquals("Empty search should return all filtered", expectedResult.size, result.size)
    }

    @Test
    fun `null search query returns all filtered conversations`() {
        // When - Null search query
        val result = useCase(testConversations, ChatFilter.MESSAGES, null)

        // Then - Same as filtering without search
        val expectedResult = useCase(testConversations, ChatFilter.MESSAGES)
        assertEquals("Null search should return all filtered", expectedResult.size, result.size)
    }

    @Test
    fun `sorting prioritizes pinned conversations`() {
        // When - Filter all conversations
        val result = useCase(testConversations, ChatFilter.ALL)

        // Then - Pinned conversations come first
        val pinnedConversations = result.takeWhile { it.isPinned }
        val unpinnedConversations = result.dropWhile { it.isPinned }

        assertTrue("Should have pinned conversations first", pinnedConversations.isNotEmpty())
        assertTrue(
            "Pinned should come before unpinned",
            pinnedConversations.all { it.isPinned } && unpinnedConversations.all { !it.isPinned },
        )
    }

    @Test
    fun `empty conversation list returns empty result`() {
        // When - Filter empty list
        val result = useCase(emptyList(), ChatFilter.ALL)

        // Then - Empty result returned
        assertTrue("Empty list should return empty result", result.isEmpty())
    }

    @Test
    fun `filtering and searching combined work correctly`() {
        // When - Filter MESSAGES and search for "Alice"
        val result = useCase(testConversations, ChatFilter.MESSAGES, "Alice")

        // Then - Only direct conversations with Alice
        assertEquals("Should find Alice direct message", 1, result.size)
        assertEquals("Should be DIRECT type", ConversationType.DIRECT, result[0].type)
        assertTrue("Should contain Alice", result[0].displayName.contains("Alice"))
    }

    // the note to self is pinned by the screen

    @Test
    fun `should leave the note to self out of every branch, which the screen pins itself`() {
        // Given
        val conversations = testConversations + Conversation.noteToSelf(id = "note-1", updatedAt = 99L)

        // When / Then
        listOf(ChatFilter.ALL, ChatFilter.MESSAGES, ChatFilter.GROUPS).forEach { filter ->
            assertTrue(
                "The note to self leaked into the $filter branch",
                useCase(conversations, filter).none { it.type == ConversationType.NOTE_TO_SELF },
            )
        }
        assertEquals(testConversations.size, useCase(conversations, ChatFilter.ALL).size)
    }

    // whistles belong to their own tab

    @Test
    fun `should exclude whistles from every filter branch`() {
        // Given the ordinary chats plus a whistle that has been accepted, so nothing about its
        // status would hide it
        val whistle = createWhistle()
        val conversations = testConversations + whistle

        // When / Then the Chats tab is DIRECT and GROUP only. A report to a newspaper must not sit
        // between a source's ordinary chats, where a glance over a shoulder reads it as one more
        // conversation.
        listOf(ChatFilter.ALL, ChatFilter.MESSAGES, ChatFilter.GROUPS).forEach { filter ->
            val result = useCase(conversations, filter)
            assertTrue(
                "Whistle leaked into the $filter branch",
                result.none { it.type == ConversationType.WHISTLE },
            )
        }
    }

    @Test
    fun `should still return the other conversations when a whistle is present`() {
        // Given
        val conversations = testConversations + createWhistle()

        // When
        val result = useCase(conversations, ChatFilter.ALL)

        // Then excluding whistles must not disturb what the tab already showed
        assertEquals(testConversations.size, result.size)
    }

    @Test
    fun `should not surface a whistle through search`() {
        // Given a whistle whose organisation name matches the query
        val conversations = testConversations + createWhistle(name = "Demo News")

        // When
        val result = useCase(conversations, ChatFilter.ALL, searchQuery = "Demo News")

        // Then search runs after the type filter, so there is no way back in
        assertTrue(result.none { it.type == ConversationType.WHISTLE })
    }

    private fun createWhistle(
        id: String = "whistle_1",
        name: String = "Demo News",
    ): Conversation = Conversation(
        id = id,
        name = name,
        participants = listOf(
            createParticipant("whistle_did", "", true),
            createParticipant("thread_did", name, false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 1_000L,
        type = ConversationType.WHISTLE,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        orgId = "org_demo_news",
    )

    private fun createTestConversations(): List<Conversation> {
        val currentTime = System.currentTimeMillis()

        return listOf(
            // Direct conversation - Alice (pinned, most recent)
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

            // Group conversation - Team (pinned, older)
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
                isPinned = true,
                createdAt = currentTime - 172800000,
                updatedAt = currentTime - 3600000,
                type = ConversationType.GROUP,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),

            // Direct conversation - John (not pinned)
            Conversation(
                id = "3",
                name = null,
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("john", "John Doe", false),
                ),
                lastMessage = createMessage("3", "See you tomorrow", currentTime - 7200000),
                unreadCount = 0,
                isPinned = false,
                createdAt = currentTime - 259200000,
                updatedAt = currentTime - 7200000,
                type = ConversationType.DIRECT,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),

            // Group conversation - Project (not pinned)
            Conversation(
                id = "4",
                name = "Project Alpha",
                participants = listOf(
                    createParticipant("current", "Current User", true),
                    createParticipant("david", "David Wilson", false),
                    createParticipant("eve", "Eve Adams", false),
                ),
                lastMessage = createMessage("4", "Great work everyone!", currentTime - 10800000),
                unreadCount = 1,
                isPinned = false,
                mutedUntil = Long.MAX_VALUE,
                createdAt = currentTime - 345600000,
                updatedAt = currentTime - 10800000,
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
