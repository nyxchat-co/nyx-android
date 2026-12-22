package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Unit tests for [CreateConversationUseCase]: a failure to write the conversation is reported as a
 * failed [Result], and the caller's cancellation propagates instead.
 */
class CreateConversationUseCaseTest {

    private val messageRepository: MessageRepository = mock()
    private val useCase = CreateConversationUseCase(messageRepository)

    private val conversation = Conversation(
        id = "conversation-1",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = ConversationStatus.PENDING,
        avatarUrl = null,
    )

    @Test
    fun `should rethrow the caller's cancellation instead of reporting a failure`() = runTest {
        // Given - the scan screen closes while the PENDING conversation is being written
        whenever(messageRepository.createConversation(any())).thenThrow(CancellationException("scan screen closed"))

        // When
        val outcome = runCatching { useCase(conversation) }

        // Then - the caller stops rather than carrying on with a failed result
        val thrown = outcome.exceptionOrNull()
        assertTrue("Expected CancellationException but was $outcome", thrown is CancellationException)
    }

    @Test
    fun `should report a failed write as a failed result`() = runTest {
        // Given
        whenever(messageRepository.createConversation(any())).thenThrow(RuntimeException("db unavailable"))

        // When
        val result = useCase(conversation)

        // Then
        assertTrue(result.isFailure)
        assertEquals("db unavailable", result.exceptionOrNull()?.message)
    }

    @Test
    fun `should return the created conversation`() = runTest {
        // Given
        whenever(messageRepository.createConversation(any())).thenReturn(conversation)

        // When
        val result = useCase(conversation)

        // Then
        assertEquals(conversation, result.getOrNull())
    }
}
