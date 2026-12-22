package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for GetChatMessagesUseCase
 * Tests business logic for retrieving messages for a specific conversation
 */
class GetChatMessagesUseCaseTest {

    @Mock
    private lateinit var messageRepository: MessageRepository

    private lateinit var useCase: GetChatMessagesUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        useCase = GetChatMessagesUseCase(messageRepository)
    }

    @Test
    fun `successful message retrieval returns messages for conversation`() = runTest {
        // Given - Mock messages for conversation
        val conversationId = "conv_123"
        val mockMessages = createTestMessages(conversationId)
        whenever(messageRepository.getMessageWindow(eq(conversationId), any())).thenReturn(flowOf(MessageWindow(mockMessages, hasOlder = false)))

        // When - Get chat messages
        val result = useCase(conversationId, flowOf(200)).first().messages

        // Then - Correct messages returned
        assertEquals("Should return correct number of messages", 3, result.size)
        assertTrue(
            "All messages should belong to conversation",
            result.all { it.conversationId == conversationId },
        )
        verify(messageRepository).getMessageWindow(eq(conversationId), any())
    }

    @Test
    fun `empty conversation returns empty message list`() = runTest {
        // Given - Empty conversation
        val conversationId = "empty_conv"
        whenever(messageRepository.getMessageWindow(eq(conversationId), any())).thenReturn(flowOf(MessageWindow(emptyList(), hasOlder = false)))

        // When - Get chat messages
        val result = useCase(conversationId, flowOf(200)).first().messages

        // Then - Empty list returned
        assertTrue("Should return empty list", result.isEmpty())
        verify(messageRepository).getMessageWindow(eq(conversationId), any())
    }

    @Test
    fun `messages are returned as Flow for real-time updates`() = runTest {
        // Given - Messages that update over time
        val conversationId = "conv_456"
        val initialMessages = createTestMessages(conversationId)
        whenever(messageRepository.getMessageWindow(eq(conversationId), any())).thenReturn(flowOf(MessageWindow(initialMessages, hasOlder = false)))

        // When - Get chat messages flow
        val messagesFlow = useCase(conversationId, flowOf(200))
        val result = messagesFlow.first().messages

        // Then - Flow returns current messages
        assertEquals("Flow should emit current messages", 3, result.size)
        verify(messageRepository).getMessageWindow(eq(conversationId), any())
    }

    private fun createTestMessages(conversationId: String): List<Message> {
        val currentTime = System.currentTimeMillis()

        return listOf(
            createTestMessage(conversationId, "First message", currentTime - 3000),
            createTestMessage(conversationId, "Second message", currentTime - 2000),
            createTestMessage(conversationId, "Latest message", currentTime - 1000),
        )
    }

    private fun createTestMessage(
        conversationId: String,
        content: String,
        timestamp: Long = System.currentTimeMillis(),
    ): Message = Message(
        id = "msg_${System.nanoTime()}",
        conversationId = conversationId,
        senderId = "user_123",
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = MessageType.TEXT,
    )
}
