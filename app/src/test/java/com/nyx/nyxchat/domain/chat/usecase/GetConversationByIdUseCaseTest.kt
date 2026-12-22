package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for GetConversationByIdUseCase
 * Tests business logic for retrieving a specific conversation by ID
 */
class GetConversationByIdUseCaseTest {

    @Mock
    private lateinit var messageRepository: MessageRepository

    private lateinit var useCase: GetConversationByIdUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        useCase = GetConversationByIdUseCase(messageRepository)
    }

    @Test
    fun `successful conversation retrieval returns correct conversation`() = runTest {
        // Given - Mock conversations with target conversation
        val targetId = "conv_123"
        val mockConversations = createTestConversations()
        whenever(messageRepository.getConversationsIncludingHidden()).thenReturn(flowOf(mockConversations))

        // When - Get conversation by ID
        val result = useCase(targetId).first()

        // Then - Correct conversation returned
        assertNotNull("Should find conversation", result)
        assertEquals("Should return correct conversation", targetId, result?.id)
        verify(messageRepository).getConversationsIncludingHidden()
    }

    @Test
    fun `non-existent conversation ID returns null`() = runTest {
        // Given - Mock conversations without target ID
        val targetId = "non_existent_conv"
        val mockConversations = createTestConversations()
        whenever(messageRepository.getConversationsIncludingHidden()).thenReturn(flowOf(mockConversations))

        // When - Get non-existent conversation
        val result = useCase(targetId).first()

        // Then - Null returned
        assertNull("Should return null for non-existent conversation", result)
        verify(messageRepository).getConversationsIncludingHidden()
    }

    @Test
    fun `conversation ID matching is exact-case`() = runTest {
        whenever(messageRepository.getConversationsIncludingHidden())
            .thenReturn(flowOf(listOf(createDirectConversation("conv_x"))))

        assertNull(useCase("Conv_X").first())
        assertEquals("conv_x", useCase("conv_x").first()?.id)
    }

    @Test
    fun `empty conversation list returns null`() = runTest {
        // Given - Empty conversation list
        val targetId = "any_conv"
        whenever(messageRepository.getConversationsIncludingHidden()).thenReturn(flowOf(emptyList()))

        // When - Get conversation from empty list
        val result = useCase(targetId).first()

        // Then - Null returned
        assertNull("Should return null from empty list", result)
        verify(messageRepository).getConversationsIncludingHidden()
    }

    @Test
    fun `use case returns Flow for real-time updates`() = runTest {
        // Given - Conversations that may update
        val targetId = "conv_456"
        val mockConversations = createTestConversations()
        whenever(messageRepository.getConversationsIncludingHidden()).thenReturn(flowOf(mockConversations))

        // When - Get conversation as Flow
        val conversationFlow = useCase(targetId)
        val result = conversationFlow.first()

        // Then - Flow emits current state
        assertNotNull("Flow should emit conversation", result)
        assertEquals("Should emit correct conversation", targetId, result?.id)
    }

    private fun createTestConversations(): List<Conversation> = listOf(
        createDirectConversation("conv_123"),
        createGroupConversation("conv_456"),
        createDirectConversation("conv_789"),
    )

    private fun createDirectConversation(id: String): Conversation = Conversation(
        id = id,
        name = null,
        participants = listOf(
            createParticipant("current", "Current User", true),
            createParticipant("other", "Other User", false),
        ),
        lastMessage = createMessage(id, "Hello!", System.currentTimeMillis()),
        unreadCount = 0,
        isPinned = false,
        createdAt = System.currentTimeMillis() - 86400000,
        updatedAt = System.currentTimeMillis(),
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun createGroupConversation(id: String): Conversation = Conversation(
        id = id,
        name = "Test Group",
        participants = listOf(
            createParticipant("current", "Current User", true),
            createParticipant("user1", "User 1", false),
            createParticipant("user2", "User 2", false),
        ),
        lastMessage = createMessage(id, "Group message", System.currentTimeMillis()),
        unreadCount = 1,
        isPinned = false,
        createdAt = System.currentTimeMillis() - 86400000,
        updatedAt = System.currentTimeMillis(),
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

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
