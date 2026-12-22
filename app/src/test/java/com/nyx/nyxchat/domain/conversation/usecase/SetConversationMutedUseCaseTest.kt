package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class SetConversationMutedUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageRepository: MessageRepository = mock()
    private val useCase = SetConversationMutedUseCase(messageRepository)

    @Test
    fun `should mute the conversation until the given time`() = runTest {
        // When
        val result = useCase("conversation-1", mutedUntil = 9_000L)

        // Then
        assertEquals(SetConversationMutedUseCase.Result.Success(9_000L), result)
        verify(messageRepository).setConversationMuted("conversation-1", 9_000L)
    }

    @Test
    fun `should unmute the conversation when there is no end time`() = runTest {
        // When
        val result = useCase("conversation-1", mutedUntil = null)

        // Then
        assertEquals(SetConversationMutedUseCase.Result.Success(null), result)
        verify(messageRepository).setConversationMuted("conversation-1", null)
    }

    @Test
    fun `should return Error without touching repository when id is blank`() = runTest {
        // When
        val result = useCase("", mutedUntil = Long.MAX_VALUE)

        // Then
        assertEquals(SetConversationMutedUseCase.Result.Error(errorType = "BlankConversationId"), result)
        verifyNoInteractions(messageRepository)
    }

    @Test
    fun `should return Error naming only the failure's type when repository throws`() = runTest {
        // Given - The failure's text names a DID
        whenever(messageRepository.setConversationMuted("conversation-1", Long.MAX_VALUE))
            .thenThrow(IllegalStateException("no conversation for did:peer:2.Ez6LSbob"))

        // When
        val result = useCase("conversation-1", mutedUntil = Long.MAX_VALUE)

        // Then - The error carries the type, never the text
        assertEquals(SetConversationMutedUseCase.Result.Error(errorType = "IllegalStateException"), result)
        assertFalse(result.toString().contains("did:"))
        assertFalse(result.toString().contains("no conversation"))
    }
}
